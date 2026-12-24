package com.riffforge.storage

import android.content.ContentResolver
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.OpenableColumns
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

fun displayName(resolver: ContentResolver, uri: Uri): String? =
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }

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
    init { dir.mkdirs() }

    fun list(): List<String> = dir.list().orEmpty().filter { it.endsWith(".wav") }.sortedBy { it.lowercase() }

    fun newRecording(): File = free("Recording ${SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.US).format(Date())}")

    fun newFile(name: String): File = free(safeName(name, "Audio"))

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
    fun import(resolver: ContentResolver, uri: Uri): String {
        val base = safeName(displayName(resolver, uri)?.substringBeforeLast('.'), "Imported")
        val part = File(dir, "$base.part")
        try {
            WavFile(part).use { out -> decode(resolver, uri, out) }
            val existing = list().find { sameContents(File(dir, it), part) }
            if (existing != null) return existing
            val file = free(base)
            if (!part.renameTo(file)) throw IOException("The file could not be saved.")
            return file.name
        } finally { part.delete() }
    }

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

    private fun decode(resolver: ContentResolver, uri: Uri, out: WavFile) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            (resolver.openFileDescriptor(uri, "r") ?: throw IOException("The file could not be opened.")).use { extractor.setDataSource(it.fileDescriptor) }
            val index = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/") }
                ?: throw IOException("There is no audio in this file.")
            extractor.selectTrack(index)
            val format = extractor.getTrackFormat(index)
            val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!).also { codec = it }
            decoder.configure(format, null, null, 0)
            decoder.start()
            val info = MediaCodec.BufferInfo()
            var shape = format
            var fed = false
            var resamplers: List<Resampler>? = null
            var written = 0L
            fun emit(channels: List<FloatArray>) {
                out.write(channels)
                written += channels[0].size
                if (written > MaxSeconds * LibraryRate) throw IOException("The file is longer than ${MaxSeconds / 60} minutes.")
            }
            while (true) {
                if (!fed) decoder.dequeueInputBuffer(10_000).let { i ->
                    if (i >= 0) {
                        val n = extractor.readSampleData(decoder.getInputBuffer(i)!!, 0)
                        if (n < 0) { decoder.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); fed = true }
                        else { decoder.queueInputBuffer(i, 0, n, extractor.sampleTime, 0); extractor.advance() }
                    }
                }
                val o = decoder.dequeueOutputBuffer(info, 10_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) shape = decoder.outputFormat
                if (o < 0) continue
                if (info.size > 0) {
                    val buffer = decoder.getOutputBuffer(o)!!.apply { position(info.offset); limit(info.offset + info.size) }
                    val rate = shape.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    val audio = pcm(buffer, shape.getInteger(MediaFormat.KEY_CHANNEL_COUNT), if (shape.containsKey(MediaFormat.KEY_PCM_ENCODING)) shape.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT)
                    if (rate == LibraryRate) emit(audio)
                    else { val r = resamplers ?: audio.map { Resampler(rate, LibraryRate) }.also { resamplers = it }; emit(audio.mapIndexed { c, x -> r[c].process(x, x.size) }) }
                }
                decoder.releaseOutputBuffer(o, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
            resamplers?.let { r -> emit(r.map { it.finish() }) }
            if (written == 0L) throw IOException("There is no audio in this file.")
        } catch (e: IllegalStateException) { throw IOException("This audio format could not be decoded.", e)
        } catch (e: IllegalArgumentException) { throw IOException("This audio format is not supported.", e)
        } finally {
            codec?.release()
            extractor.release()
        }
    }

    private companion object { const val MaxSeconds = 15 * 60 }
}

/** Interleaved PCM to one array per channel. Beyond stereo, only the first two channels are kept. */
internal fun pcm(buffer: ByteBuffer, channels: Int, encoding: Int): List<FloatArray> {
    val b = buffer.order(ByteOrder.LITTLE_ENDIAN)
    val width = when (encoding) { AudioFormat.ENCODING_PCM_8BIT -> 1; AudioFormat.ENCODING_PCM_16BIT -> 2; AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3; else -> 4 }
    val start = b.position(); val frames = b.remaining() / width / channels
    return List(minOf(channels, 2)) { c ->
        FloatArray(frames) { f ->
            val at = start + (f * channels + c) * width
            when (encoding) {
                AudioFormat.ENCODING_PCM_8BIT -> ((b.get(at).toInt() and 0xFF) - 128) / 128f
                AudioFormat.ENCODING_PCM_16BIT -> b.getShort(at) / 32768f
                AudioFormat.ENCODING_PCM_24BIT_PACKED -> ((b.get(at).toInt() and 0xFF) or ((b.get(at + 1).toInt() and 0xFF) shl 8) or (b.get(at + 2).toInt() shl 16)) / 8388608f
                AudioFormat.ENCODING_PCM_32BIT -> b.getInt(at) / 2147483648f
                else -> b.getFloat(at)
            }
        }
    }
}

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
