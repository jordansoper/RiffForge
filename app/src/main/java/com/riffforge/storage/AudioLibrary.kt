package com.riffforge.storage

import com.riffforge.platform.FileRef
import com.riffforge.platform.Host
import com.riffforge.model.FrozenEnding
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The rate every library file is stored at, which is the engine's. */
const val LibraryRate = 48000

/** A name that is safe as a file name, whatever the user or another app called it. */
fun safeName(name: String?, fallback: String) = name.orEmpty().replace(Regex("[^\\w .()+&'-]"), "_").trim(' ', '.').take(80).ifEmpty { fallback }

/** At most [limit] bytes, fewer only at the end. InputStream.readNBytes needs Android 13. */
fun InputStream.readUpTo(limit: Int): ByteArray {
    val out = ByteArrayOutputStream(); val buffer = ByteArray(minOf(limit, 1 shl 16))
    while (out.size() < limit) { val n = read(buffer, 0, minOf(buffer.size, limit - out.size())); if (n < 0) break; out.write(buffer, 0, n) }
    return out.toByteArray()
}

/** Recordings, imported audio and samples: WAV files that any project may use. */
class AudioLibrary(val dir: File) {
    init {
        dir.mkdirs()
        // Left over from a transfer that was cut short.
        dir.listFiles().orEmpty().filter { it.name.startsWith("arriving") && it.name.endsWith(".part") }.forEach { it.delete() }
    }

    fun list(): List<String> = dir.list().orEmpty().filter { it.endsWith(".wav") && !it.endsWith(FrozenEnding) }.sortedBy { it.lowercase() }

    fun newRecording(): File = free("Recording ${SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.US).format(Date())}")

    fun newFile(name: String): File = free(safeName(name, "Audio"))

    /** What there is so far of a WAV file that is being written, as a file of its own that is not in the [list]. Null if that is nothing. */
    fun soFar(file: File): File? {
        val header = 44L
        val to = newFrozen()
        try {
            file.inputStream().use { i -> to.outputStream().use { o -> i.copyTo(o) } }
            RandomAccessFile(to, "rw").use { f ->
                if (f.length() <= header) return null.also { to.delete() }
                fun size(at: Long, v: Long) { f.seek(at); for (k in 0..3) f.write((v shr (8 * k)).toInt() and 0xFF) }
                size(4, f.length() - 8); size(40, f.length() - header)
            }
            return to
        } catch (_: IOException) { to.delete(); return null }
    }

    /** For a frozen track. These are not in the [list]. */
    fun newFrozen(): File = generateSequence(System.currentTimeMillis()) { it + 1 }.map { File(dir, "$it$FrozenEnding") }.first { !it.exists() }
    fun frozen(): Set<String> = dir.list().orEmpty().filter { it.endsWith(FrozenEnding) }.toSet()

    /** Writes a library file backwards, after [pad] seconds of silence. Slow. If there already is such a file, that is used. Returns its name. */
    fun reversed(name: String, pad: Double = 0.0): String {
        val source = File(dir, name); val base = name.removeSuffix(".wav").removeSuffix(" reversed") + " reversed"
        val part = File(dir, "$base.part")
        try {
            RandomAccessFile(source, "r").use { from ->
                val channels = from.run { seek(22); read() }.coerceIn(1, 2); val step = channels * 4
                WavFile(part).use { out ->
                    val silence = (pad * LibraryRate).toInt()
                    if (silence > 0) out.write(List(channels) { FloatArray(silence) })
                    var left = (from.length() - 44) / step
                    while (left > 0) {
                        val n = minOf(left, 1L shl 16).toInt(); val bytes = ByteArray(n * step)
                        left -= n
                        from.seek(44 + left * step); from.readFully(bytes)
                        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                        out.write(List(channels) { c -> FloatArray(n) { i -> b.getFloat((n - 1 - i) * step + c * 4) } })
                    }
                }
            }
            list().find { it != name && sameContents(File(dir, it), part) }?.let { return it }
            val file = free(base)
            if (!part.renameTo(file)) throw IOException("The file could not be saved.")
            return file.name
        } finally { part.delete() }
    }

    private fun free(base: String) = generateSequence(1) { it + 1 }.map { File(dir, if (it == 1) "$base.wav" else "$base ($it).wav") }.first { !it.exists() }

    /** Decodes any audio format the device can play. Slow. Returns the library name; throws with a readable message. */
    fun import(host: Host, ref: FileRef, name: String? = host.name(ref)): String {
        val base = safeName(name?.substringBeforeLast('.'), "Imported")
        val part = File(dir, "$base.part")
        try {
            WavFile(part).use { out -> if (!decodeApple(host.read(ref), out)) host.decode(ref, out) }
            val existing = list().find { sameContents(File(dir, it), part) }
            if (existing != null) return existing
            val file = free(base)
            if (!part.renameTo(file)) throw IOException("The file could not be saved.")
            return file.name
        } finally { part.delete() }
    }

    /** How long a library file is. */
    fun seconds(name: String): Double = File(dir, name).let { f -> (f.length() - 44) / 4.0 / LibraryRate / (f.inputStream().use { it.readUpTo(24) }.getOrNull(22)?.toInt() ?: 1).coerceIn(1, 2) }

    private fun sameContents(a: File, b: File): Boolean {
        if (a.length() != b.length()) return false
        a.inputStream().use { x -> b.inputStream().use { y ->
            while (true) {
                val p = x.readUpTo(1 shl 16)
                if (!p.contentEquals(y.readUpTo(1 shl 16))) return false
                if (p.isEmpty()) return true
            }
        } }
    }
}

/** The longest file that can be imported. */
const val MaxSeconds = 2 * 60 * 60

/** Writes 32-bit float WAV. The channel count is that of the first block. */
class WavFile(file: File) : AutoCloseable {
    private val out = RandomAccessFile(file, "rw").apply { setLength(0); write(ByteArray(44)) }
    private var channels = 1
    private var bytes = 0L

    fun write(blocks: List<FloatArray>) {
        channels = blocks.size
        val b = ByteBuffer.allocate(blocks[0].size * channels * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in blocks[0].indices) for (c in blocks) b.putFloat(c[i])
        out.write(b.array())
        bytes += b.capacity()
    }

    override fun close() {
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()).putInt((36 + bytes).toInt()).put("WAVEfmt ".toByteArray()).putInt(16).putShort(3).putShort(channels.toShort())
            .putInt(LibraryRate).putInt(LibraryRate * channels * 4).putShort((channels * 4).toShort()).putShort(32).put("data".toByteArray()).putInt(bytes.toInt())
        out.use { it.seek(0); it.write(h.array()) }
    }
}
