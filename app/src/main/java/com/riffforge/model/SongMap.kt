package com.riffforge.model

import kotlinx.serialization.Serializable
import kotlin.math.floor
import kotlin.math.max

/** From [beat] on. The project's own tempo applies before the first one. */
@Serializable data class TempoChange(val beat: Double, val bpm: Int)
/** Kept by bar number, counted from 0, so changing an earlier bar's length cannot leave it off the grid. */
@Serializable data class MeterChange(val bar: Int, val signature: TimeSignature)
/** The name of a section, such as "Chorus". */
@Serializable data class Marker(val beat: Double, val name: String)

/** Converts between beats (quarter notes) and seconds. */
class TempoMap(start: Int, changes: List<TempoChange>) {
    private class Part(val beat: Double, val seconds: Double, val bpm: Int)
    private val parts = buildList {
        add(Part(0.0, 0.0, start))
        changes.sortedBy { it.beat }.forEach { c -> add(Part(c.beat, last().let { it.seconds + (c.beat - it.beat) * 60 / it.bpm }, c.bpm)) }
    }
    fun changesBetween(from: Double, to: Double) = parts.map { it.beat }.filter { it > from && it < to }
    fun bpm(beat: Double) = (parts.findLast { it.beat <= beat + 1e-9 } ?: parts[0]).bpm
    fun seconds(beat: Double) = (parts.findLast { it.beat <= beat } ?: parts[0]).let { it.seconds + (beat - it.beat) * 60 / it.bpm }
    fun beat(seconds: Double) = (parts.findLast { it.seconds <= seconds } ?: parts[0]).let { it.beat + (seconds - it.seconds) * it.bpm / 60 }
}

data class BarBeat(val bar: Int, val beat: Int, val rest: Double)

/** Where the bars fall. Bars count from 0. */
class BarMap(start: TimeSignature, changes: List<MeterChange>) {
    class Part(val bar: Int, val beat: Double, val signature: TimeSignature)
    val parts = buildList {
        add(Part(0, 0.0, start))
        changes.sortedBy { it.bar }.forEach { c -> add(Part(c.bar, last().let { it.beat + (c.bar - it.bar) * it.signature.barLength }, c.signature)) }
    }

    private fun at(beat: Double) = parts.findLast { it.beat <= beat + Eps } ?: parts[0]
    fun signature(beat: Double) = at(beat).signature
    fun barStart(bar: Int): Double = (parts.findLast { it.bar <= bar } ?: parts[0]).let { it.beat + (bar - it.bar) * it.signature.barLength }
    fun bar(beat: Double) = at(beat).let { it.bar + floor((beat - it.beat) / it.signature.barLength + Eps).toInt() }
    fun barLength(beat: Double) = signature(beat).barLength

    /** The bar line at or before [beat]. */
    fun down(beat: Double) = barStart(bar(beat))
    /** The bar line at or after [beat]. */
    fun up(beat: Double) = down(beat).let { if (beat - it < Eps) it else barStart(bar(beat) + 1) }

    fun position(beat: Double): BarBeat {
        val bar = bar(beat); val rest = max(0.0, beat - barStart(bar)); val length = signature(beat).beatLength
        val n = floor(rest / length + Eps).toInt()
        return BarBeat(bar, n, rest - n * length)
    }

    private companion object { const val Eps = 1e-6 }
}
