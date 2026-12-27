package com.riffforge.model

import kotlin.math.abs
import kotlin.math.max

const val MaxFret = 24
/** Notes starting this close together, in beats, are one strum. Recorded chords are never exact. */
internal const val Strum = 0.04

/** Groups items sorted by time into chords. */
internal fun <T> List<T>.strums(start: (T) -> Double): List<List<T>> {
    val out = mutableListOf<MutableList<T>>()
    forEach { if (out.isEmpty() || start(it) - start(out.last().first()) >= Strum) out += mutableListOf(it) else out.last() += it }
    return out
}

data class Fret(val string: Int, val fret: Int)

/**
 * Puts notes on strings. A note's own choice wins if it is playable; the rest go to the lowest
 * free position, preferring strings that are not still ringing and frets near the last hand position.
 * Hammer-ons, slides and taps follow the note they come from. Notes that fit nowhere are left out.
 */
fun fingering(notes: List<Note>, strings: List<Int>): Map<Long, Fret> {
    val result = HashMap<Long, Fret>()
    val ringsUntil = DoubleArray(strings.size) { Double.NEGATIVE_INFINITY }
    var hand = 0
    var previous = emptyList<Int>()  // strings of the last chord or note, lowest first
    notes.sortedWith(compareBy({ it.start }, { it.pitch })).strums { it.start }.forEach { strum ->
        val taken = HashSet<Int>()
        fun place(n: Note, s: Int) {
            taken += s
            ringsUntil[s] = if (n.expression.letRing) Double.POSITIVE_INFINITY else n.end
            result[n.id] = Fret(s, n.pitch - strings[s])
        }
        val (chosen, open) = strum.partition { n -> n.string != null && n.string in strings.indices && n.pitch - strings[n.string] in 0..MaxFret }
        val clashes = chosen.filter { n -> if (n.string!! in taken) true else { place(n, n.string); false } }
        val (slurs, picked) = (open + clashes).sortedBy { it.pitch }.partition { it.articulation.isSlur }
        val lost = slurs.filterIndexed { k, n ->
            val s = previous.getOrNull(k)
            if (s == null || s in taken || n.pitch - strings[s] !in 0..MaxFret) true else { place(n, s); false }
        }
        (picked + lost).sortedBy { it.pitch }.forEach { n ->
            strings.indices.filter { it !in taken && n.pitch - strings[it] in 0..MaxFret }.minByOrNull { s ->
                val fret = n.pitch - strings[s]
                fret + (if (ringsUntil[s] > n.start + Strum) 6.0 else 0.0) + (if (fret > 0) 0.5 * abs(fret - hand) else 0.0)
            }?.let { place(n, it) }
        }
        strum.mapNotNull { result[it.id]?.fret }.filter { it > 0 }.minOrNull()?.let { hand = it }
        previous = taken.sorted()
    }
    return result
}

/**
 * Writes one fret, as on paper: it replaces what starts there on that string and cuts off
 * whatever was still ringing on it. [start] is song time.
 */
fun Project.enterFret(
    trackId: Long, preferred: Long?, string: Int, fret: Int, start: Double, length: Double,
    velocity: Float = 0.9f, articulation: Articulation = Articulation.Open, expression: Expression = Expression(),
): Project {
    val strings = track(trackId)?.strings ?: return this
    val pitch = (strings.getOrNull(string) ?: return this) + fret
    if (pitch > 127) return this
    val id = nextId
    val added = addNote(trackId, Note(0, start, length, pitch, velocity, articulation, string, expression), preferred)
    val region = added.track(trackId)?.material?.find { r -> r.notes.any { it.id >= id } } ?: return this
    val new = region.notes.first { it.id >= id }
    val at = fingering(region.notes.filter { it.id != new.id }, strings)
    return added.updateRegion(region.id) { r ->
        r.copy(notes = r.notes.mapNotNull { n ->
            when {
                n.id == new.id || at[n.id]?.string != string -> n
                abs(n.start - new.start) < Strum -> null
                n.start < new.start && n.end > new.start -> n.copy(length = max(MinNoteLength, new.start - n.start))
                else -> n
            }
        })
    }
}

/** Root, fifth and octave on neighbouring strings. Notes that do not fit there find their own place. */
fun Project.enterPowerChord(
    trackId: Long, preferred: Long?, string: Int, fret: Int, start: Double, length: Double,
    articulation: Articulation = Articulation.Open, expression: Expression = Expression(),
): Project {
    val strings = track(trackId)?.strings ?: return this
    val root = (strings.getOrNull(string) ?: return this) + fret
    return listOf(0, 7, 12).foldIndexed(this) { i, p, interval ->
        val s = string + i
        val f = root + interval - (strings.getOrNull(s) ?: return@foldIndexed p)
        if (f in 0..MaxFret) p.enterFret(trackId, preferred, s, f, start, length, articulation = articulation, expression = expression) else p
    }
}

/**
 * How far along string 0 of [old] is found in [new] when strings were added or taken away: wherever the rest
 * are nearest to what they were, and if that is a tie then counted from the thinnest.
 */
internal fun stringShift(old: List<Int>, new: List<Int>): Int = (minOf(0, new.size - old.size)..maxOf(0, new.size - old.size)).sortedDescending().let { all ->
    val ends = if (new.size < old.size) all.reversed() else all
    ends.minBy { by -> old.indices.filter { it + by in new.indices }.map { abs(new[it + by] - old[it]) }.average() }
}

/** How many semitones every string moves by, or null if they do not move together. */
fun tuningShift(old: List<Int>, new: List<Int>): Int? = stringShift(old, new).let { by -> old.indices.filter { it + by in new.indices }.map { new[it + by] - old[it] }.distinct().singleOrNull() }

/** Notes that had a place on the strings and would not in [tuning]. */
fun Project.lostBy(trackId: Long, tuning: Tuning, keepFrets: Boolean): Int {
    fun Project.placed() = track(trackId)?.let { t -> t.material.filter { !it.generated }.sumOf { fingering(it.notes, t.strings).size } } ?: 0
    return maxOf(0, placed() - retune(trackId, tuning, keepFrets).placed())
}

/** Switches tuning. Keeping frets transposes the part; otherwise the pitches stay and are refingered. */
fun Project.retune(trackId: Long, tuning: Tuning, keepFrets: Boolean): Project = updateTrack(trackId) { t ->
    val old = t.strings; val by = stringShift(old, tuning.strings)
    val preset = tuning in t.tunings
    t.copy(tuning = if (preset) tuning.name else null, customTuning = tuning.takeIf { !preset }).mapMaterial { r ->
        if (r.generated) return@mapMaterial r  // whoever plays it will play it in the new tuning
        val at = if (keepFrets) fingering(r.notes, old) else emptyMap()
        r.copy(notes = r.notes.map { n ->
            val string = at[n.id]?.let { it.string + by }
            val open = string?.let { tuning.strings.getOrNull(it) }
            if (open == null) n.copy(string = null) else n.copy(string = string, pitch = (open + at.getValue(n.id).fret).coerceIn(0, 127))
        })
    }
}
