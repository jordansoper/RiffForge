package com.riffforge.share

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** What went wrong, in words for the user. */
class ShareException(message: String) : IOException(message)

internal fun sha256(vararg parts: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").run { parts.forEach(::update); digest() }

/**
 * An encrypted connection between two devices that do not know each other yet. Both show [code]: if it is the same on
 * both, nobody is in between. The side that calls commits to its key before it sees the other's, so a third party cannot
 * search for keys that give the same code, and has one chance in a million.
 */
internal class Channel private constructor(private val socket: Socket, private val raw: BufferedInputStream, private val sealed: Sealed, val output: DataOutputStream, val code: String) : AutoCloseable {
    val input = DataInputStream(sealed)

    /** Waits up to [ms] for the other side to say something. Throws if it has gone. */
    fun hasNews(ms: Int): Boolean {
        if (sealed.available() > 0) return true
        val patience = socket.soTimeout
        socket.soTimeout = ms
        try {
            raw.mark(1)
            if (raw.read() < 0) throw EOFException()
            raw.reset()
            return true
        } catch (_: SocketTimeoutException) { return false } finally { socket.soTimeout = patience }
    }

    fun patience(ms: Int) { socket.soTimeout = ms }
    /**
     * Closes once the other side has read everything. Closed with something of its own still unread, the connection would
     * be reset, and what was said last lost.
     */
    fun leave() {
        runCatching { output.flush(); socket.shutdownOutput(); socket.soTimeout = 1000; val rest = ByteArray(4096); val end = System.nanoTime() + 2_000_000_000; while (raw.read(rest) >= 0 && System.nanoTime() < end) Unit }
        close()
    }
    override fun close() { runCatching { socket.close() } }

    companion object {
        private val Magic = "RiffForge share 1".encodeToByteArray()
        private const val Free = 1; private const val Busy = 2

        /** Shakes hands. Closes the socket if that fails. */
        fun open(socket: Socket, calling: Boolean): Channel = try {
            socket.soTimeout = 10_000; socket.tcpNoDelay = true
            val raw = BufferedInputStream(socket.getInputStream(), 1 shl 17)
            val from = DataInputStream(raw); val to = DataOutputStream(socket.getOutputStream())
            val pair = KeyPairGenerator.getInstance("EC").run { initialize(ECGenParameterSpec("secp256r1")); generateKeyPair() }
            val mine = pair.public.encoded; val salt = ByteArray(32).also(SecureRandom()::nextBytes)
            val theirs: ByteArray; val theirSalt: ByteArray
            fun key() = ByteArray(from.readUnsignedByte()).also(from::readFully)
            fun salt() = ByteArray(32).also(from::readFully)
            if (calling) {
                to.write(Magic + sha256(mine, salt)); to.flush()
                when (from.readUnsignedByte()) { Free -> {}; Busy -> throw ShareException("The other device is busy with another project."); else -> throw strange() }
                theirs = key(); theirSalt = salt()
                to.write(byteArrayOf(mine.size.toByte()) + mine + salt); to.flush()
            } else {
                if (!ByteArray(Magic.size).also(from::readFully).contentEquals(Magic)) throw strange()
                val promise = salt()
                to.write(byteArrayOf(Free.toByte(), mine.size.toByte()) + mine + salt); to.flush()
                theirs = key(); theirSalt = salt()
                if (!sha256(theirs, theirSalt).contentEquals(promise)) throw strange()
            }
            val secret = KeyAgreement.getInstance("ECDH").run {
                init(pair.private); doPhase(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(theirs)), true); generateSecret()
            }
            val both = if (calling) sha256(mine, salt, theirs, theirSalt) else sha256(theirs, theirSalt, mine, salt)
            fun derived(use: String) = SecretKeySpec(sha256(secret, both, use.encodeToByteArray()), "AES")
            val caller = derived("caller"); val called = derived("called")
            val number = (ByteBuffer.wrap(sha256(both, "code".encodeToByteArray())).long and Long.MAX_VALUE) % 1_000_000
            Channel(
                socket, raw, Sealed(from, if (calling) called else caller), DataOutputStream(Sealing(to, if (calling) caller else called)),
                "%06d".format(java.util.Locale.ROOT, number).chunked(3).joinToString(" "),
            )
        } catch (e: java.security.GeneralSecurityException) { socket.close(); throw strange() } catch (e: Exception) { runCatching { socket.close() }; throw e }

        /** Tells a caller that there is no time for it now. */
        fun turnAway(socket: Socket) { runCatching { socket.use { it.soTimeout = 2000; it.getInputStream().readNBytesOf(Magic.size + 32); it.getOutputStream().run { write(Busy); flush() } } } }
        private fun InputStream.readNBytesOf(n: Int) = DataInputStream(this).readFully(ByteArray(n))
        private fun strange() = ShareException("The other device gave an answer that makes no sense. Is RiffForge up to date on both?")
    }
}

private const val Block = 1 shl 16
private fun nonce(count: Long): GCMParameterSpec = GCMParameterSpec(128, ByteBuffer.allocate(12).putInt(0).putLong(count).array())

/** Encrypts what is written, a block at a time. */
private class Sealing(private val to: DataOutputStream, private val key: SecretKeySpec) : OutputStream() {
    private val block = ByteArray(Block); private var filled = 0; private var count = 0L
    private val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    override fun write(b: Int) { if (filled == Block) emit(); block[filled++] = b.toByte() }
    override fun write(b: ByteArray, off: Int, len: Int) {
        var at = off; val end = off + len
        while (at < end) {
            if (filled == Block) emit()
            val n = minOf(Block - filled, end - at)
            b.copyInto(block, filled, at, at + n); filled += n; at += n
        }
    }
    private fun emit() {
        cipher.init(Cipher.ENCRYPT_MODE, key, nonce(count++))
        val out = cipher.doFinal(block, 0, filled)
        to.writeInt(out.size); to.write(out); filled = 0
    }
    override fun flush() { if (filled > 0) emit(); to.flush() }
}

/** Reads what [Sealing] wrote. Blocks that were changed, left out or put in another order are refused. */
private class Sealed(private val from: DataInputStream, private val key: SecretKeySpec) : InputStream() {
    private var block = ByteArray(0); private var at = 0; private var count = 0L
    private val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    override fun available() = block.size - at
    override fun read(): Int { if (at == block.size) next(); return block[at++].toInt() and 0xFF }
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (at == block.size) next()
        val n = minOf(len, block.size - at)
        block.copyInto(b, off, at, at + n); at += n
        return n
    }
    private fun next() {
        val size = from.readInt()
        if (size !in 17..Block + 16) throw ShareException("What arrived was damaged.")
        val bytes = ByteArray(size).also(from::readFully)
        block = try { cipher.init(Cipher.DECRYPT_MODE, key, nonce(count++)); cipher.doFinal(bytes) } catch (_: java.security.GeneralSecurityException) { throw ShareException("What arrived was damaged.") }
        at = 0
    }
}
