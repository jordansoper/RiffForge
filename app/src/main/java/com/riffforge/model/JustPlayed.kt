package com.riffforge.model

import java.util.TreeMap
import kotlin.math.max
import kotlin.math.min

/**
 * What was played by hand lately, whether or not it was recorded, so that it can still be kept. While the song plays, notes
 * have a place in it, by pass of the cycle. While it stands still they only have a time.
 */
class JustPlayed {
    /** [run] tells one time of playing from another, and is null while the song stands still. Times are in seconds. */
    class Key(val track: Long, val note: Note, val run: Int?, val lap: Int, val beat: Double, val down: Double) { var end = 0.0; var up = Double.NaN }
    class Turn(val track: Long, val number: Int, val value: Float, val run: Int?, val lap: Int, val beat: Double, val at: Double)
    class Kept(val track: Long, val takes: List<Performance>)

    private val keys = ArrayDeque<Key>()
    private val turns = ArrayDeque<Turn>()
    val isEmpty get() = keys.isEmpty()
    fun clear() { keys.clear(); turns.clear() }

    fun down(k: Key) { keys += k; if (keys.size > Most) keys.removeFirst() }
    fun up(track: Long, pitch: Int, beat: Double, at: Double) { keys.lastOrNull { it.track == track && it.note.pitch == pitch && it.up.isNaN() }?.let { it.end = beat; it.up = at } }
    fun turn(t: Turn) { turns += t; if (turns.size > Most * 4) turns.removeFirst() }

    /**
     * The last of it, on the track played last: everything since playback started, with a take for each pass of the cycle, or
     * what was played without a long pause, from the bar [head] is in at the tempo of the song. Keys still down end [now].
     */
    fun last(p: Project, head: Double, beat: Double, now: Double): Kept? {
        val final = keys.lastOrNull() ?: return null
        val mine = keys.filter { it.track == final.track && it.run == final.run }
        keys.filter { it.up.isNaN() }.forEach { it.end = beat; it.up = now }
        fun note(k: Key, start: Double, end: Double) = k.note.copy(id = 0, start = start, length = max(MinNoteLength, end - start))
        if (final.run == null) {
            val from = p.bars.down(max(0.0, head))
            val phrase = mine.reversed().let { l -> l.take(1 + l.zipWithNext().takeWhile { (b, a) -> b.down - a.up < Pause }.size) }.reversed()
            val first = phrase.first().down; val began = p.tempo.seconds(from)
            fun place(at: Double) = p.tempo.beat(began + max(0.0, at - first)) - from
            val notes = phrase.map { note(it, place(it.down), place(it.up)) }
            val length = p.bars.up(from + notes.maxOf { it.end } - 1e-6) - from
            val moves = turns.filter { it.track == final.track && it.run == null && it.at >= first - 0.5 }.groupBy({ it.number }) { place(it.at) to it.value }
            return Kept(final.track, listOf(Performance(from, length, notes, wheels = lines(moves, length))))
        }
        val passes = TreeMap(mine.groupBy { it.lap }).entries.toList().takeLast(MostTakes)
        val looped = p.loopOn && (passes.size > 1 || passes[0].key > 0) && mine.all { it.beat < p.loopEnd }
        val start = passes.flatMap { it.value }.minOf { it.beat }
        val from = if (looped) min(p.loopStart, p.bars.down(max(0.0, start))) else p.bars.down(max(0.0, start))
        return Kept(final.track, passes.map { (lap, l) ->
            // A key held as the cycle came round ends there. Playback may also have gone elsewhere meanwhile.
            fun end(k: Key) = if (k.end >= k.beat) k.end else if (p.loopOn && k.beat < p.loopEnd) p.loopEnd else p.tempo.beat(p.tempo.seconds(k.beat) + k.up - k.down)
            val notes = l.map { k -> note(k, max(from, k.beat) - from, end(k) - from) }
            // Unlike the others, the last pass may have been left half way.
            val length = p.bars.up(from + notes.maxOf { it.end } - 1e-6).let { if (!looped) it else if (lap == final.lap) min(it, p.loopEnd) else p.loopEnd } - from
            val moves = turns.filter { it.track == final.track && it.run == final.run && it.lap == lap && it.beat >= from }.groupBy({ it.number }) { it.beat - from to it.value }
            Performance(from, length, notes.map { it.copy(length = min(it.length, max(MinNoteLength, length - it.start))) }, wheels = lines(moves, length))
        })
    }

    private fun lines(moves: Map<Int, List<Pair<Double, Float>>>, length: Double) = moves.mapNotNull { (number, l) ->
        val rest = wheelRest(number)
        val points = mutableListOf<AutomationPoint>()
        l.filter { it.first < length }.forEach { (at, v) -> points.move(at, v) }
        val all = (if (rest != null && points.isNotEmpty() && points[0].beat > 0) listOf(AutomationPoint(0.0, rest), points[0].copy(value = rest)) else emptyList()) + points
        all.thinned().takeIf { x -> x.any { it.value != rest } }?.let { Wheel(number, it) }
    }

    companion object {
        const val Most = 4000
        const val MostTakes = 8
        /** Seconds of rest between what was played just now and what was played before that. */
        const val Pause = 5.0
    }
}
