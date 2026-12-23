package com.riffforge.model

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A file on some of a sampler's keys. Times are seconds into the file, and an end of 0 is the file's own. */
@Serializable
data class SampleZone(
    val file: String,
    /** The key it plays at its own pitch on. */
    val root: Int = 60,
    /** Null for both: up to half way to the next zone. */
    val low: Int? = null, val high: Int? = null,
    val softest: Float = 0f, val hardest: Float = 1f,
    val gain: Float = 1f, val pan: Float = 0f,
    /** In cents. */
    val tune: Float = 0f,
    val start: Double = 0.0, val end: Double = 0.0,
    val reverse: Boolean = false,
    val loop: Boolean = false, val loopStart: Double = 0.0, val loopEnd: Double = 0.0,
    /** How long the end of the loop fades into its beginning. */
    val fade: Double = 0.02,
) {
    val automatic get() = low == null || high == null
}

const val MaxZones = 128

/** A sampler's zones. Older projects have a file for each key instead. */
val Track.sampleZones: List<SampleZone> get() = if (instrument != Instrument.Sampler) emptyList() else samples.toSortedMap().map { (key, file) -> SampleZone(file, key) } + zones
fun Track.withZones(all: List<SampleZone>) = copy(samples = emptyMap(), zones = all.take(MaxZones))

/** The keys a zone plays on, as Arrangement::tidy in cpp/core works them out. */
fun List<SampleZone>.keysOf(z: SampleZone): IntRange =
    if (!z.automatic) z.low!!..z.high!!
    else (filter { it.root < z.root }.maxOfOrNull { (it.root + z.root) / 2 + 1 } ?: 0)..(filter { it.root > z.root }.minOfOrNull { (it.root + z.root) / 2 } ?: 127)

internal fun SampleZone.encode(slot: Int, file: Int): DoubleArray = doubleArrayOf(
    slot.toDouble(), root.toDouble(), file.toDouble(), if (automatic) -1.0 else low!!.toDouble(), if (automatic) -1.0 else high!!.toDouble(), softest.toDouble(), hardest.toDouble(),
    gain.toDouble(), pan.toDouble(), tune / 100.0, start, end, if (loop) 1.0 else 0.0, if (reverse) 1.0 else 0.0, loopStart, loopEnd, fade,
)

private val KeyInName = Regex("(?<![A-Za-z])([A-Ga-g])([#sb♯♭]?)(-?\\d)(?!\\d)")

/** The key in a name such as "Cello F#3". */
internal fun keyInName(name: String): Int? = KeyInName.findAll(name).lastOrNull()?.destructured?.let { (letter, sign, octave) ->
    val at = "C D EF G A B".indexOf(letter.uppercase()) + when (sign) { "" -> 0; "b", "♭" -> -1; else -> 1 }
    (at + 12 * (octave.toInt() + 1)).takeIf { it in 0..127 }
}

/** The pitch most of a recording is at, as a key with a fraction. Null if it has none to speak of. */
internal fun Heard.mainPitch(): Float? {
    val loudest = (0 until frames).maxOfOrNull { level(it) } ?: return null
    val pitches = (0 until frames).filter { level(it) > loudest * 0.1f }.mapNotNull { midi(it) }.sorted()
    return if (pitches.size < 10) null else pitches[pitches.size / 2]
}

/** The key a file was recorded on, and how far it needs retuning. A name can be an octave out, as makers number them differently. */
fun rootOf(name: String, heard: Heard?): Pair<Int, Float>? {
    val named = keyInName(name)
    val pitch = heard?.mainPitch() ?: return named?.let { it to 0f }
    if (named != null) {
        val near = named + 12 * ((pitch - named) / 12).roundToInt()
        if (abs(pitch - near) < 1.2f && near in 0..127) return near to 0f
    }
    val key = pitch.roundToInt().coerceIn(0, 127)
    return key to ((key - pitch) * 100).roundToInt().toFloat()
}

/** New zones for files whose keys are known or not: spread by pitch, or on a key each from the first free one. */
fun List<SampleZone>.adding(files: List<Pair<String, Pair<Int, Float>?>>, oneKeyEach: Boolean): List<SampleZone> {
    if (!oneKeyEach) return this + files.map { (file, root) -> SampleZone(file, root?.first ?: 60, tune = root?.second ?: 0f) }
    val from = (filter { !it.automatic }.maxOfOrNull { it.high!! + 1 } ?: 36).coerceAtLeast(36)
    return this + files.take(max(0, 128 - from)).mapIndexed { i, (file, _) -> SampleZone(file, from + i, from + i, from + i) }
}

/** Cuts a zone at the hits in its file, and puts the pieces on neighbouring keys from C2 up. */
fun SampleZone.slices(hits: List<Double>, seconds: Double, first: Int = 36, most: Int = 64): List<SampleZone> {
    val stop = if (end > 0) min(end, seconds) else seconds
    val cuts = (listOf(start) + hits.filter { it > start + 0.03 && it < stop - 0.03 }).take(most)
    return cuts.mapIndexed { i, at -> copy(root = first + i, low = first + i, high = first + i, start = at, end = cuts.getOrNull(i + 1) ?: end, loop = false, reverse = false) }
}
