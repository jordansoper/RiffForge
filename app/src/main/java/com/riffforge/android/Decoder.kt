package com.riffforge.storage

import android.content.ContentResolver
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Decodes any audio format the device can play into [out], at the library's rate. Slow. */
fun decode(resolver: ContentResolver, uri: Uri, out: WavFile) {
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
