package com.riffforge.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// Turns written notes into what a player's hands do. The engine and MIDI export both use the result.

/** Seconds from the start of the note, and semitones from its pitch. */
data class CurvePoint(val time: Float, val pitch: Float)

/** Mirrors riff::Technique in cpp/core/Types.h. */
data class Technique(
    val muteDepth: Float = 0.5f, val stroke: Stroke = Stroke.Auto,
    /** -1 if unknown. A string sounds one note at a time. */
    val string: Int = -1,
    val vibratoDepth: Float = 0f, val vibratoHz: Float = 0f,
    val curve: List<CurvePoint> = emptyList(),
) {
    val moves get() = curve.isNotEmpty() || vibratoDepth > 0

    /** Semitones from the written pitch after [t] seconds, vibrato included, as the engine plays it. */
    fun pitchAt(t: Float): Float {
        if (vibratoDepth <= 0) return curve.at(t)
        val fadeIn = ((t - 0.08f) / 0.2f).coerceIn(0f, 1f)
        return curve.at(t) + fadeIn * vibratoDepth * (0.5 - 0.5 * cos(2 * PI * vibratoHz * t)).toFloat()
    }

    fun encodeTo(out: MutableList<Float>) {
        out += muteDepth; out += stroke.ordinal.toFloat(); out += string.toFloat(); out += vibratoDepth; out += vibratoHz
        out += curve.size.toFloat()
        curve.forEach { out += it.time; out += it.pitch }
    }
    fun encode() = ArrayList<Float>().also { encodeTo(it) }.toFloatArray()
}

/** Times are quarter notes on the song timeline. */
data class PlayNote(
    val slot: Int, val start: Double, val end: Double, val pitch: Int, val velocity: Float, val articulation: Articulation,
    val technique: Technique = Technique(),
)

private const val MaxCurvePoints = 12  // Technique::kMaxPoints
private const val SlurReach = 0.5      // beats a string may have been silent and still be slurred from
private const val TrillStep = 0.085f   // seconds: about twelve notes a second
private const val RakeStep = 0.028f

fun List<CurvePoint>.at(t: Float): Float {
    if (isEmpty()) return 0f
    val i = indexOfFirst { it.time > t }
    if (i < 0) return last().pitch
    if (i == 0) return first().pitch
    val a = this[i - 1]; val b = this[i]
    return a.pitch + (b.pitch - a.pitch) * (t - a.time) / (b.time - a.time)
}

private fun line(vararg p: Pair<Float, Float>) = p.map { CurvePoint(it.first, it.second) }
private fun List<List<CurvePoint>>.sum(): List<CurvePoint> =
    flatMap { c -> c.map { it.time } }.distinct().sorted().map { t -> CurvePoint(t, sumOf { it.at(t).toDouble() }.toFloat()) }
        .takeIf { c -> c.any { it.pitch != 0f } }.orEmpty().take(MaxCurvePoints)

/** The part of a curve from [t] on, for the later notes of a trill or tremolo. */
private fun List<CurvePoint>.from(t: Float) =
    if (isEmpty() || t <= 0f) this else (listOf(CurvePoint(0f, at(t))) + filter { it.time > t }.map { CurvePoint(it.time - t, it.pitch) }).takeIf { c -> c.any { it.pitch != 0f } }.orEmpty()

/** The pitch movement of a note lasting [seconds]. */
fun Expression.curve(seconds: Float): List<CurvePoint> {
    val parts = mutableListOf<List<CurvePoint>>()
    val rise = min(0.18f, seconds * 0.35f)
    when (bend) {
        Bend.None -> {}
        Bend.Up -> parts += line(0f to 0f, rise to bendBy)
        Bend.UpDown -> parts += line(0f to 0f, rise to bendBy, seconds * 0.55f to bendBy, seconds * 0.55f + rise to 0f)
        Bend.Pre -> parts += line(0f to bendBy)
        Bend.PreDown -> parts += line(0f to bendBy, seconds * 0.4f to bendBy, seconds * 0.4f + rise to 0f)
    }
    val short = min(0.09f, seconds * 0.4f)
    when (slideIn) {
        SlideIn.None -> {}
        SlideIn.Below -> parts += line(0f to -4f, short to 0f)
        SlideIn.Above -> parts += line(0f to 4f, short to 0f)
    }
    val tail = min(0.18f, seconds * 0.4f)
    when (slideOut) {
        SlideOut.None -> {}
        SlideOut.Down -> parts += line(seconds - tail to 0f, seconds to -9f)
        SlideOut.Up -> parts += line(seconds - tail to 0f, seconds to 7f)
    }
    when (whammy) {
        Whammy.None -> {}
        Whammy.Dip -> min(0.07f, seconds * 0.25f).let { parts += line(0f to 0f, it to -2f, it * 2.5f to 0f) }
        Whammy.Dive -> parts += line(seconds * 0.1f to 0f, seconds to -12f)
        Whammy.DiveReturn -> parts += line(0f to 0f, seconds * 0.45f to -7f, seconds * 0.85f to 0f)
    }
    return parts.sum()
}

private fun Note.technique(string: Int, curve: List<CurvePoint>) = expression.vibrato.let { v ->
    Technique(
        expression.muteDepth, expression.stroke, string,
        vibratoDepth = when (v) { Vibrato.None -> 0f; Vibrato.Slight -> 0.3f; Vibrato.Wide -> 0.9f },
        vibratoHz = when (v) { Vibrato.None -> 0f; Vibrato.Slight -> 5.8f; Vibrato.Wide -> 5.2f }, curve = curve,
    )
}

/** For playing a note by hand, when its length is not known yet: everything but its ending. */
fun Note.liveTechnique(string: Int = this.string ?: -1) =
    technique(string, if (articulation == Articulation.Scrape) line(0f to 0f, 1f to -24f) else expression.copy(slideOut = SlideOut.None).curve(1f))

/** The arrangement as it is played: song time, trimmed to regions, with arpeggios and playing techniques carried out. */
fun Project.flatten(): List<PlayNote> = tracks.map { it.arpeggiated() }.flatMap { t -> if (t.instrument.isStringed) performStrings(t) else t.play() }

private const val Eps = 1e-6

private fun Track.play() = sounding.flatMap { r ->
    r.notes.filter { !it.muted && it.start < r.length - Eps }.map {
        PlayNote(slot, r.start + it.start, r.start + min(it.end, r.length), it.pitch, it.velocity, it.articulation)
    }
}

private class Struck(val note: Note, val string: Int?, var start: Double, var end: Double, val limit: Double) { var slideTo: Int? = null }

private fun Project.performStrings(t: Track): List<PlayNote> {
    val open = t.strings
    val beat = { at: Double -> 60f / tempo.bpm(at) }  // seconds: bends are timed by the tempo they start in
    val takes = t.sounding.flatMap { r ->
        val at = fingering(r.notes, open)
        r.notes.filter { !it.muted && it.start < r.length - Eps }.map { Struck(it, at[it.id]?.string, r.start + it.start, r.start + min(it.end, r.length), r.end) }
    }.sortedBy { it.start }

    // Strummed chords: spread across the strings, in the direction of the stroke.
    takes.strums { it.start }.forEach { chord ->
        val ms = chord.maxOf { it.note.expression.strum }
        if (ms == 0 || chord.size < 2) return@forEach
        val order = chord.sortedBy { it.string ?: -1 }.let { c -> if (c.any { it.note.expression.stroke == Stroke.Up }) c.reversed() else c }
        val first = chord.minOf { it.start }
        order.forEachIndexed { i, k -> k.start = min(first + i * ms / 1000.0 / beat(first), k.end - MinNoteLength / 2) }
    }

    // Each string plays one note at a time, and slurred notes grow out of the one before.
    takes.filter { it.string != null }.groupBy { it.string }.values.forEach { string ->
        val line = string.sortedBy { it.start }
        line.forEachIndexed { i, k ->
            val next = line.getOrNull(i + 1)
            if (k.note.expression.letRing) k.end = k.limit
            if (next == null) return@forEachIndexed
            val slurred = next.note.articulation.isSlur && next.start - k.end <= SlurReach
            if (slurred || k.end > next.start) k.end = next.start
            if (slurred && next.note.articulation == Articulation.Slide) k.slideTo = next.note.pitch
        }
    }
    return takes.filter { it.end > it.start + Eps }.flatMap { it.perform(t.slot, open, beat(it.start)) }
}

private fun Struck.perform(slot: Int, open: List<Int>, beat: Float): List<PlayNote> {
    val e = note.expression
    val length = end - start
    val seconds = (length * beat).toFloat()
    val s = string ?: -1
    if (note.articulation == Articulation.Scrape) {
        return listOf(PlayNote(slot, start, end, note.pitch, note.velocity, note.articulation, note.technique(s, line(0f to 0f, seconds to -24f))))
    }
    var curve = e.curve(seconds)
    slideTo?.let { to ->
        val by = to - note.pitch - curve.at(seconds)
        val time = min((abs(by) * 0.03f).coerceIn(0.06f, 0.2f), seconds * 0.5f)
        if (by != 0f) curve = listOf(curve, line(seconds - time to 0f, seconds to by)).sum()
    }
    val whole = PlayNote(slot, start, end, note.pitch, note.velocity, note.articulation, note.technique(s, curve))
    val out = mutableListOf<PlayNote>()

    if (e.rake && s > 0) {
        val muted = max(0, s - 3) until s
        muted.forEach { m ->
            val at = start - (s - m) * RakeStep / beat
            if (at >= 0) out += PlayNote(slot, at, at + RakeStep / beat, open[m], note.velocity * 0.6f, Articulation.Dead, Technique(stroke = Stroke.Down, string = m))
        }
    }
    val pieces = when {
        e.trill > 0 -> max(1, floor(seconds / TrillStep).toInt())
        e.tremolo > 0 -> max(1, (length * e.tremolo - Eps).let { floor(it).toInt() + 1 })
        else -> 1
    }
    if (pieces == 1) return out + whole
    val step = if (e.trill > 0) length / pieces else 1.0 / e.tremolo
    for (i in 0 until pieces) {
        val from = start + i * step
        val to = if (i == pieces - 1) end else start + (i + 1) * step
        val bent = curve.from((i * step * beat).toFloat())
        val tech = whole.technique.copy(curve = bent)
        out += if (e.trill > 0) whole.copy(
            start = from, end = to, pitch = min(127, note.pitch + if (i % 2 == 1) e.trill else 0), technique = tech,
            articulation = if (i == 0) note.articulation else Articulation.Legato,
        ) else {
            val up = (i % 2 == 1) != (e.stroke == Stroke.Up)
            whole.copy(
                start = from, end = to, velocity = note.velocity * if (up) 0.94f else 1f,
                technique = tech.copy(stroke = if (up) Stroke.Up else Stroke.Down),
                articulation = if (i > 0 && note.articulation.isSlur) Articulation.Open else note.articulation,
            )
        }
    }
    return out
}

/** 14-bit MIDI pitch bend for an offset in semitones, given a range of plus or minus [range]. */
/** The MIDI message that moves a wheel to [value], which has 14 bits for pitch bend and 7 for the rest. */
fun wheelMessage(number: Int, value: Int, channel: Int): IntArray = when (number) {
    BendWheel -> intArrayOf(0xE0 or channel, value and 0x7F, value shr 7)
    PressureWheel -> intArrayOf(0xD0 or channel, value)
    else -> intArrayOf(0xB0 or channel, number, value)
}

/** From the two halves of a pitch bend message, -1 to 1. */
fun bendOf(low: Int, high: Int) = ((high shl 7 or low) - 8192).let { if (it < 0) it / 8192f else it / 8191f }

fun bendValue(semitones: Float, range: Int) = (8192 + semitones / range * 8191).roundToInt().coerceIn(0, 16383)
