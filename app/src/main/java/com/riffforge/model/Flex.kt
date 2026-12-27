package com.riffforge.model

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/*
 * Flex changes when parts of a recording are heard, and at what pitch. The file is never touched: a clip keeps a
 * list of which moment of the file belongs on which beat, and the engine is given audio worked out from that.
 */

/** How time is stretched. The order is shared with FlexPlan::Mode in cpp/core/Flex.h. */
enum class FlexMode(val label: String, val about: String) {
    Slicing("Slicing", "Drums and percussion. Hits move, but keep their own speed"),
    Monophonic("Monophonic", "One note at a time, such as a voice or a bass line"),
    Polyphonic("Polyphonic", "Chords and mixes"),
    Speed("Speed", "Like a tape: slower is also lower"),
    Pitch("Flex Pitch", "Correct the tuning of a voice or single notes"),
}

/** The moment [at] seconds into the file is heard on [beat], counted from the start of the region. */
@Serializable data class FlexMarker(val at: Double, val beat: Double)

/**
 * A note found in a recording, from [start] to [end] in seconds of the file. [centre] is the pitch that was performed, as
 * a MIDI note with a fraction, and [to] the pitch wanted. [vibrato] and [drift] scale the quick and slow movement around it.
 */
@Serializable data class PitchNote(
    val start: Double, val end: Double, val centre: Float, val to: Float = centre, val vibrato: Float = 1f, val drift: Float = 1f,
    val gain: Float = 1f, /** Moves the resonances, in semitones. */ val formant: Float = 0f, /** How loud it was performed, 0 to 1. */ val level: Float = 0.7f,
) {
    val edited get() = this != original
    val original get() = PitchNote(start, end, centre, level = level)
}

@Serializable data class Flex(val mode: FlexMode, /** At least two, in order. */ val markers: List<FlexMarker>, val notes: List<PitchNote> = emptyList(), /** Of all of it, in semitones. */ val transpose: Int = 0) {
    // Between two markers, and past the outer ones, time runs evenly.
    private inline fun line(v: Double, key: (FlexMarker) -> Double): Pair<FlexMarker, FlexMarker> {
        val i = markers.indexOfFirst { key(it) > v }.let { if (it < 0) markers.lastIndex else it }.coerceIn(1, markers.lastIndex)
        return markers[i - 1] to markers[i]
    }
    fun source(beat: Double) = line(beat) { it.beat }.let { (a, b) -> a.at + (beat - a.beat) * (b.at - a.at) / (b.beat - a.beat) }
    fun beat(source: Double) = line(source) { it.at }.let { (a, b) -> a.beat + (source - a.at) * (b.beat - a.beat) / (b.at - a.at) }
}

/** Markers closer than this, in beats and in seconds, would leave nothing between them. */
const val FlexGap = 0.02
private const val Same = 1e-6

/** Audio to work out before it is played. Times are in seconds, [points] from the start of the clip and of the file. */
class FlexPlan(val file: String, val mode: FlexMode, val length: Double, private val points: List<Pair<Double, Double>>, private val notes: List<PitchNote>, private val transpose: Int = 0) {
    /** As FlexPlan::decode in cpp/core/Flex.cpp reads it. */
    fun encode(): DoubleArray {
        val out = ArrayList<Double>()
        // Moving a region must not change its audio by a rounding error, and with that its name.
        fun add(vararg v: Number) { v.forEach { out += round(it.toDouble() * 1e6) / 1e6 } }
        add(mode.ordinal, length, points.size, transpose); points.forEach { (o, i) -> add(o, i) }
        notes.forEach { add(it.start, it.end, it.centre, it.to, it.vibrato, it.drift, it.gain, it.formant) }
        return out.toDoubleArray()
    }
    /** What the engine calls the result. The same audio always has the same name. */
    val name: String by lazy {
        var a = 1125899906842597L; var b = 7L
        val mix = { v: Long -> a = 31 * a + v; b = (b xor v) * 1099511628211L + (b ushr 29) }
        file.forEach { mix(it.code.toLong()) }; encode().forEach { mix(it.toBits()) }
        "flex:%016x%016x".format(a, b)
    }
    fun source(seconds: Double): Double {
        val i = points.indexOfFirst { it.first > seconds }.let { if (it < 0) points.lastIndex else it }.coerceIn(1, points.lastIndex)
        val (a, b) = points[i - 1] to points[i]
        return a.second + (seconds - a.first) * (b.second - a.second) / (b.first - a.first)
    }
}

/** What to play for [length] beats of a clip starting on [start], or null if that is the file as it is. */
fun AudioClip.plan(tempo: TempoMap, start: Double, length: Double): FlexPlan? {
    val f = flex ?: return null
    val zero = tempo.seconds(start)
    val beats = (f.markers.map { it.beat } + tempo.changesBetween(start, start + length).map { it - start }).filter { it > Same && it < length - Same }.sorted()
        .fold(listOf(0.0)) { l, b -> if (b - l.last() < Same) l else l + b } + length
    val points = beats.map { tempo.seconds(start + it) - zero to f.source(it) }
    val from = points.first().second; val to = points.last().second
    val notes = if (f.mode == FlexMode.Pitch) f.notes.filter { it.edited && it.end > from && it.start < to } else emptyList()
    if (notes.isEmpty() && f.transpose == 0 && abs(from - offset) < 1e-4 && points.all { (o, i) -> abs(i - from - o) < 1e-4 }) return null
    return FlexPlan(file, f.mode, points.last().first, points, notes, f.transpose)
}

/** The same audio, joined part-way: a clip that began on beat [start] now begins on [at]. */
fun AudioClip.from(tempo: TempoMap, start: Double, at: Double): AudioClip = when {
    at == start -> this
    flex == null -> copy(offset = offset + tempo.seconds(at) - tempo.seconds(start))
    else -> copy(offset = flex.source(at - start), flex = flex.copy(markers = flex.markers.map { it.copy(beat = it.beat - (at - start)) }))
}

/** Whether [next] carries on where this clip has got to [beats] after it began on [start]. */
internal fun AudioClip.leadsTo(next: AudioClip, tempo: TempoMap, start: Double, beats: Double): Boolean {
    val on = from(tempo, start, start + beats)
    val a = on.flex; val b = next.flex
    return on.copy(offset = 0.0, flex = null) == next.copy(offset = 0.0, flex = null) && abs(on.offset - next.offset) < 1e-3 && a?.mode == b?.mode && a?.transpose == b?.transpose && a?.notes == b?.notes &&
        a?.markers?.size == b?.markers?.size && a?.markers.orEmpty().zip(b?.markers.orEmpty()).all { (x, y) -> abs(x.at - y.at) < 1e-3 && abs(x.beat - y.beat) < 1e-3 }
}

private fun Project.flexed(id: Long, f: (Region, Flex) -> Flex): Project = updateRegion(id) { r -> r.clip?.flex?.let { r.copy(clip = r.clip.copy(flex = f(r, it))) } ?: r }

/** With Flex, if it had none, and sounding as it did. */
internal fun AudioClip.flexed(tempo: TempoMap, start: Double, length: Double, mode: FlexMode): AudioClip {
    if (flex != null) return this
    val beats = tempo.changesBetween(start, start + length).map { it - start }.filter { it > FlexGap && it < length - FlexGap }
    return copy(flex = Flex(mode, (listOf(0.0) + beats + length).map { FlexMarker(offset + tempo.seconds(start + it) - tempo.seconds(start), it) }))
}

/** Turns Flex on, or changes how it works. From then on the region follows the tempo. Null turns it off, and the recording is as it was. */
fun Project.setFlex(id: Long, mode: FlexMode?): Project = updateRegion(id) { r ->
    val clip = r.clip ?: return@updateRegion r
    val f = clip.flex
    if (mode == null) {
        if (f == null) return@updateRegion r
        val from = clip.offset
        r.copy(length = max(MinNoteLength, tempo.beat(tempo.seconds(r.start) + f.source(r.length) - from) - r.start), clip = clip.copy(offset = from, flex = null))
    } else if (f != null) r.copy(clip = clip.copy(flex = f.copy(mode = mode)))
    else {
        r.copy(clip = clip.flexed(tempo, r.start, r.length, mode))
    }
}

/** Pins the moment [at] seconds into the file to where it is now, so it can be moved. */
fun Flex.pin(at: Double): Flex = if (markers.any { abs(it.at - at) < FlexGap / 2 }) this else copy(markers = (markers + FlexMarker(at, beat(at))).sortedBy { it.at })

/** The outer two hold the recording in place and cannot go. */
fun Flex.unpin(index: Int): Flex = if (index in 1 until markers.lastIndex) copy(markers = markers - markers[index]) else this

/** Moves a marker, no further than its neighbours. */
fun Flex.move(index: Int, beat: Double): Flex {
    val low = markers.getOrNull(index - 1)?.beat?.plus(FlexGap) ?: -1e9; val high = markers.getOrNull(index + 1)?.beat?.minus(FlexGap) ?: 1e9
    if (index !in markers.indices || high < low) return this
    return copy(markers = markers.mapIndexed { i, m -> if (i == index) m.copy(beat = beat.coerceIn(low, high)) else m })
}

/** Moves a marker of a region. The one at the very end takes the end of the region with it. */
fun Region.moveMarker(index: Int, beat: Double): Region {
    val f = clip?.flex ?: return this
    val old = f.markers.getOrNull(index) ?: return this
    val moved = f.move(index, beat)
    return copy(clip = clip.copy(flex = moved), length = if (index == f.markers.lastIndex && abs(old.beat - length) < Same) moved.markers[index].beat else length)
}

/** Moves note [index] by [beats]. The notes either side stretch to make room, and what lies beyond them stays. */
fun Flex.moveNote(index: Int, beats: Double): Flex {
    val n = notes.getOrNull(index) ?: return this
    val before = notes.getOrNull(index - 1)?.start ?: markers.first().at; val after = notes.getOrNull(index + 1)?.end ?: markers.last().at
    var f = this
    if (before < n.start - FlexGap) f = f.pin(before)
    if (after > n.end + FlexGap) f = f.pin(after)
    f = f.pin(n.start).pin(n.end)
    val inside = f.markers.filter { it.at > n.start - FlexGap / 2 && it.at < n.end + FlexGap / 2 }
    // The ends of the recording stay where they are.
    if (inside.isEmpty() || inside.first() == f.markers.first() || inside.last() == f.markers.last()) return this
    val low = f.markers[f.markers.indexOf(inside.first()) - 1].beat + FlexGap - inside.first().beat; val high = f.markers[f.markers.indexOf(inside.last()) + 1].beat - FlexGap - inside.last().beat
    if (low > high) return this
    val by = beats.coerceIn(min(low, 0.0), max(high, 0.0))
    return f.copy(markers = f.markers.map { if (it in inside) it.copy(beat = it.beat + by) else it })
}

/** Puts the moments [at], in seconds of the file, on the grid, or part of the way there. */
fun Project.quantizeAudio(id: Long, at: List<Double>, grid: Double, strength: Double = 1.0): Project {
    val start = regionOf(id)?.start ?: return this
    return placeAudio(id, at) { it + strength * (snap(start + it, grid) - start - it) }
}

/** Puts the moments [at], in seconds of the file, where [to] says, in beats of the region. Markers there were are replaced. */
internal fun Project.placeAudio(id: Long, at: List<Double>, to: (Double) -> Double): Project = flexed(id) { r, f ->
    val from = f.source(0.0); val end = FlexMarker(f.source(r.length), r.length)
    val placed = ArrayList<FlexMarker>()
    at.filter { it >= from && it < end.at - FlexGap }.sorted().forEach { s ->
        val beat = to(f.beat(s))
        val last = placed.lastOrNull()
        if (beat < end.beat - FlexGap && beat > -Same && (last == null || (beat > last.beat + FlexGap && s > last.at + FlexGap))) placed += FlexMarker(s, max(0.0, beat))
    }
    // The first hit may belong on the very start. If not, what comes before it stays put.
    val start = if (placed.isEmpty() || (placed[0].beat > FlexGap && placed[0].at > from + FlexGap)) listOf(FlexMarker(from, 0.0)) else emptyList()
    f.copy(markers = start + placed + end)
}

/** Takes back every change of timing. The region keeps its length. */
fun Project.resetTiming(id: Long): Project = flexed(id) { r, f ->
    // Quantizing may have put the first hit on the start, but the clip remembers where it began.
    val from = r.clip!!.offset
    f.copy(markers = listOf(FlexMarker(from, 0.0), FlexMarker(max(f.source(r.length), from + FlexGap), r.length)))
}

fun Project.changePitch(id: Long, which: Set<Int>, f: (PitchNote) -> PitchNote): Project = flexed(id) { _, x -> x.copy(notes = x.notes.mapIndexed { i, n -> if (i in which) f(n) else n }) }

enum class TuneScale(val label: String, val steps: Set<Int>) {
    Chromatic("Any note", (0..11).toSet()), Major("Major", setOf(0, 2, 4, 5, 7, 9, 11)), Minor("Minor", setOf(0, 2, 3, 5, 7, 8, 10)),
}

/** The pitch nearest to [pitch] in a scale. */
fun TuneScale.nearest(pitch: Float, root: Int): Float = (-1..13).map { round(pitch) - 6 + it }.filter { (it.toInt() - root).mod(12) in steps }.minBy { abs(it - pitch) }

/** Tunes notes to a scale: all the way at a [strength] of 1. Not all of them if [which] is not empty. */
fun Project.tune(id: Long, which: Set<Int>, scale: TuneScale, root: Int, strength: Float): Project {
    val all = regionOf(id)?.clip?.flex?.notes ?: return this
    return changePitch(id, which.ifEmpty { all.indices.toSet() }) { it.copy(to = it.centre + strength * (scale.nearest(it.centre, root) - it.centre)) }
}

/** The notes of a recording as MIDI, in region time. */
fun Region.flexNotes(): List<Note> {
    val f = clip?.flex ?: return emptyList()
    return f.notes.mapNotNull { n ->
        val a = max(0.0, f.beat(n.start)); val b = min(length, f.beat(n.end))
        if (b - a < MinNoteLength) null else Note(0, a, b - a, (round(n.to).toInt() + f.transpose).coerceIn(0, 127), (n.level * n.gain).coerceIn(0.1f, 1f))
    }
}

/** Adds a track below that plays the notes found in a recording. Null if there is no room. */
fun Project.flexToMidi(id: Long, instrument: Instrument): Project? {
    val r = regionOf(id) ?: return null
    val source = tracks.first { t -> t.material.any { it.id == id } }
    val found = r.flexNotes()
    if (found.isEmpty() || tracks.size >= MaxTracks) return null
    val added = addTrack(instrument)
    var next = added.nextId
    val made = listOf(Region(next++, r.start, r.length, found.map { n -> n.copy(id = next++) })); val cell = cellOf(id)
    val new = added.tracks.last().let { it.copy(name = "${source.name} MIDI", regions = if (cell == null) made else emptyList(), cells = if (cell == null) emptyList() else listOf(cell.copy(region = made[0]))) }
    return added.copy(tracks = tracks.flatMap { if (it.id == source.id) listOf(it, new.copy(stack = source.stack)) else listOf(it) }, nextId = next)
}

// --- Finding notes -----------------------------------------------------------------------------------------

/** What the engine hears in a file: where hits begin, and every hundredth of a second its pitch in Hz, or 0, and its level. */
class Heard(val transients: DoubleArray, val pitch: FloatArray) {
    val frames get() = pitch.size / 2
    /** As a MIDI note with a fraction, or null where nothing has a pitch. */
    fun midi(frame: Int): Float? = if (frame !in 0 until frames || pitch[2 * frame] <= 0) null else 69 + 12 * log2(pitch[2 * frame] / 440)
    fun level(frame: Int) = if (frame in 0 until frames) pitch[2 * frame + 1] else 0f
    /** Worked out once for each file. */
    val notes: List<PitchNote> by lazy { findNotes(this) }
}

const val PitchHop = 0.01
private const val Shortest = 6  // frames

/** Divides sung or played single notes where the pitch settles somewhere new, the sound stops, or a note is struck again. */
private fun findNotes(h: Heard): List<PitchNote> {
    val out = ArrayList<PitchNote>()
    val struck = h.transients.map { round(it / PitchHop).toInt() }.toSet()
    var k = 0
    while (k < h.frames) {
        if (h.midi(k) == null) { k++; continue }
        var e = k
        // A gap of a few hundredths, as at a consonant within a note, does not end it unless the pitch is another afterwards.
        while (e < h.frames && (h.midi(e) != null || (1..3).any { h.midi(e + it) != null })) e++
        val pitch = FloatArray(e - k); var last = h.midi(k)!!
        for (i in pitch.indices) { h.midi(k + i)?.let { last = it }; pitch[i] = last }
        // Vibrato swings around the note five or more times a second. Averaged over a fifth, it is gone.
        val slow = FloatArray(pitch.size) { i -> val a = max(0, i - 9); val b = min(pitch.lastIndex, i + 9); val half = min(i - a, b - i).coerceAtLeast(1); median(pitch, max(0, i - half), min(pitch.lastIndex, i + half)) }
        val cuts = arrayListOf(0)
        var i = 1; var away = 0
        while (i < pitch.size) {
            val from = cuts.last()
            val centre = median(slow, from, max(from, i - 1 - away))
            away = if (abs(slow[i] - centre) > 0.6f && (away == 0 || (slow[i] > centre) == (slow[i - 1] > centre))) away + 1 else 0
            if (away >= Shortest) {
                val new = median(slow, i - away + 1, i)
                // Back to where it crossed the middle between the two.
                var at = i - away + 1
                while (at < i && abs(pitch[at] - centre) < abs(pitch[at] - new)) at++
                while (at > from + 1 && abs(pitch[at - 1] - new) < abs(pitch[at - 1] - centre)) at--
                if (at - from >= Shortest / 2) cuts += at else cuts[cuts.lastIndex] = at.coerceAtLeast(if (cuts.size > 1) cuts[cuts.size - 2] + 1 else 0)
                away = 0
                i = max(i, at + 1)
            } else i++
        }
        struck.filter { it > k + 8 && it < e - 8 }.forEach { s ->
            // Struck again, rather than only a brighter vowel: the level jumps.
            val jump = (0..5).maxOf { h.level(s + it) } / max(1e-4f, (1..4).minOf { h.level(s - it) })
            if (20 * log10(jump) > 5 && cuts.none { abs(it - (s - k)) < 8 }) cuts += s - k
        }
        cuts.sort()
        cuts.forEachIndexed { c, from ->
            val to = cuts.getOrNull(c + 1) ?: pitch.size
            if (to - from < Shortest) return@forEachIndexed
            // Slides in and out say little about which note was meant.
            val trim = (to - from) / 6
            val loud = (from until to).maxOf { h.level(k + it) }
            out += PitchNote((k + from - 0.5).coerceAtLeast(0.0) * PitchHop, (k + to - 0.5) * PitchHop, median(slow, from + trim, to - 1 - trim), level = (1 + log10(max(1e-3f, loud)) / 2.5f).coerceIn(0.1f, 1f))
        }
        k = e
    }
    return out
}

private fun median(v: FloatArray, from: Int, to: Int): Float = v.copyOfRange(from, max(from, to) + 1).let { it.sort(); (it[it.size / 2] + it[(it.size - 1) / 2]) / 2 }
