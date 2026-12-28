package com.riffforge.storage

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** How the samples of a sound file are written. */
private class Shape(val rate: Int, val channels: Int, val bits: Int, val float: Boolean, val little: Boolean)

private fun DataInputStream.tag() = ByteArray(4).also(::readFully).toString(Charsets.ISO_8859_1)
private fun InputStream.skipAll(n: Long) { var left = n; while (left > 0) { val k = skip(left); if (k > 0) left -= k else if (read() < 0) throw EOFException() else left-- } }
private fun DataInputStream.leInt() = Integer.reverseBytes(readInt())

/** An 80-bit number, as AIFF keeps its rate. */
private fun extended(b: ByteArray): Double { val exponent = (b[0].toInt() and 0x7F shl 8) or (b[1].toInt() and 0xFF); return ByteBuffer.wrap(b, 2, 8).long.toULong().toDouble() * Math.pow(2.0, exponent - 16446.0) }

/** Goes to where the samples begin, and gives their shape and how many bytes there are. Null if it is not AIFF or CAF, or is compressed. */
private fun DataInputStream.toSamples(): Pair<Shape, Long>? {
    var shape: Shape? = null
    when (tag()) {
        "FORM" -> {
            skipAll(4); val packed = when (tag()) { "AIFF" -> false; "AIFC" -> true; else -> return null }
            while (true) {
                val tag = tag(); val size = readInt().toLong() and 0xFFFFFFFFL
                if (tag == "SSND") { val gap = readInt().toLong() and 0xFFFFFFFFL; skipAll(4 + gap); return shape?.let { it to size - 8 - gap } }
                if (tag == "COMM") {
                    val b = ByteArray(size.coerceAtMost(4096).toInt()).also(::readFully); skipAll(size - b.size); if (b.size < 18) return null
                    val h = ByteBuffer.wrap(b); val rate = extended(b.copyOfRange(8, 18)).toInt()
                    val coding = if (packed && b.size >= 22) String(b, 18, 4, Charsets.ISO_8859_1) else "NONE"
                    val bits = when (coding.lowercase()) { "none", "twos", "sowt" -> (h.getShort(6) + 7) / 8 * 8; "in24" -> 24; "in32", "fl32" -> 32; "fl64" -> 64; else -> return null }
                    shape = Shape(rate, h.getShort(0).toInt(), bits, coding.lowercase().startsWith("fl"), coding == "sowt")
                } else skipAll(size)
                // An odd chunk has a byte after it, which Logic at times leaves out.
                if (size % 2 == 1L) { mark(1); if (read() > 0) reset() }
            }
        }
        "caff" -> {
            skipAll(4)
            while (true) {
                val tag = tag(); val size = readLong()
                if (tag == "data") { skipAll(4); return shape?.let { it to if (size < 0) Long.MAX_VALUE else size - 4 } }
                if (size < 0) return null
                if (tag == "desc" && size >= 32) {
                    val rate = readDouble(); val coding = tag(); val flags = readInt(); val packet = readInt(); readInt(); val channels = readInt(); val bits = readInt(); skipAll(size - 32)
                    if (coding != "lpcm" || channels !in 1..64 || packet != channels * bits / 8) return null
                    shape = Shape(rate.toInt(), channels, bits, flags and 1 != 0, flags and 2 != 0)
                } else skipAll(size)
            }
        }
        else -> return null
    }
}

private fun <T> InputStream.asSamples(f: DataInputStream.(Shape, Long) -> T): T? = DataInputStream(BufferedInputStream(this, 1 shl 16)).use { s ->
    val (shape, bytes) = try { s.toSamples() } catch (_: EOFException) { null } ?: return null
    if (shape.rate !in 1000..768_000 || shape.channels !in 1..64 || if (shape.float) shape.bits != 32 && shape.bits != 64 else shape.bits !in listOf(8, 16, 24, 32)) null else s.f(shape, bytes)
}

/** The rate of a WAV, AIFF or CAF file, or null if it does not say. Closes [from]. */
fun soundRate(from: InputStream): Int? {
    val s = BufferedInputStream(from, 1 shl 16); s.mark(16)
    val start = s.readUpTo(12).toString(Charsets.ISO_8859_1); s.reset()
    if (!start.endsWith("WAVE")) return s.asSamples { shape, _ -> shape.rate }
    return DataInputStream(s).use { d ->
        try {
            d.skipAll(12)
            while (true) {
                val tag = d.tag(); val size = d.leInt().toLong() and 0xFFFFFFFFL
                if (tag == "fmt ") { d.skipAll(4); return d.leInt().takeIf { it in 1000..768_000 } }
                d.skipAll(size + size % 2)
            }
            @Suppress("UNREACHABLE_CODE") null
        } catch (_: EOFException) { null }
    }
}

/**
 * Decodes the formats Logic records in that Android does not know, and Java only in part: AIFF and CAF without
 * compression. False if it is none of them; nothing is written then. Closes [from].
 */
fun decodeApple(from: InputStream, out: WavFile): Boolean = from.asSamples { shape, bytes ->
    val width = shape.bits / 8; val step = width * shape.channels; val kept = shape.channels.coerceAtMost(2)
    val resamplers = if (shape.rate == LibraryRate) null else List(kept) { Resampler(shape.rate, LibraryRate) }
    var left = bytes; var written = 0L
    fun emit(parts: List<FloatArray>) {
        out.write(parts); written += parts[0].size
        if (written > MaxSeconds.toLong() * LibraryRate) throw IOException("The file is longer than ${MaxSeconds / 60} minutes.")
    }
    while (left >= step) {
        val b = ByteBuffer.wrap(readUpTo(minOf(left, 16384L * step).toInt())).order(if (shape.little) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN)
        val n = b.limit() / step; if (n == 0) break
        left -= b.limit()
        val parts = List(kept) { c -> FloatArray(n) { i ->
            val at = i * step + c * width
            when {
                shape.float -> if (width == 8) b.getDouble(at).toFloat() else b.getFloat(at)
                width == 1 -> b.get(at) / 128f
                width == 2 -> b.getShort(at) / 32768f
                width == 3 -> { val hi = b.get(if (shape.little) at + 2 else at).toInt(); val lo = b.get(if (shape.little) at else at + 2).toInt() and 0xFF; ((hi shl 16) or (b.get(at + 1).toInt() and 0xFF shl 8) or lo) / 8388608f }
                else -> b.getInt(at) / 2147483648f
            }
        } }
        emit(resamplers?.mapIndexed { c, r -> r.process(parts[c], n) } ?: parts)
    }
    if (written == 0L) throw IOException("There is no audio in this file.")
    resamplers?.let { r -> emit(r.map { it.finish() }) }
    true
} ?: false
