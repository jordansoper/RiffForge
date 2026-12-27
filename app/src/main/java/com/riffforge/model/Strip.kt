package com.riffforge.model

import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/* Cutting recordings where they are quiet, and where something is struck. */

private const val Eps = 1e-6
/** The most regions one can be cut into this way. */
const val MostParts = 500
/** A cut this long before a hit, in seconds, leaves its attack whole. */
private const val Ahead = 0.005

/** Parts softer than [below] dB for at least [quiet] seconds are silence. What is left keeps [before] and [after], in seconds. */
data class Stripping(val below: Float = -40f, val quiet: Double = 0.3, val before: Double = 0.02, val after: Double = 0.1)

/** What is left of a recording between two moments of its file. [wave] is its length and then its peaks, as in AudioController.waveforms. */
fun Stripping.keep(wave: FloatArray, clip: AudioClip, from: Double, to: Double): List<ClosedFloatingPointRange<Double>> {
    val limit = 10f.pow(below / 20); val out = ArrayList<ClosedFloatingPointRange<Double>>()
    fun add(a: Double, b: Double) {
        val low = max(from, a - before); val high = min(to, b + after); val last = out.lastOrNull()
        if (high - low < Eps) return
        if (last != null && low <= last.endInclusive + Eps) out[out.lastIndex] = last.start..max(last.endInclusive, high) else out += low..high
    }
    var begin = -1; var end = -1
    for (i in floor(max(0.0, from) * 100).toInt()..min(floor(to * 100).toInt(), wave.size - 2)) {
        if (wave[i + 1] * clip.gainAt((i + 0.5) / 100) < limit) continue
        if (begin >= 0 && (i - end) / 100.0 >= quiet) { add(begin / 100.0, end / 100.0); begin = -1 }
        if (begin < 0) begin = i
        end = i + 1
    }
    if (begin >= 0) add(begin / 100.0, end / 100.0)
    return out
}

/** Leaves only these [parts] of a region, in seconds of its file, each a region where it was. Without any the region goes. */
fun Project.keepParts(id: Long, parts: List<ClosedFloatingPointRange<Double>>): Project {
    val r = regionOf(id) ?: return this; val whole = r.piece() ?: return this
    if (cellOf(id) != null) return this
    var next = nextId
    val left = parts.sortedBy { it.start }.mapIndexedNotNull { i, p ->
        r.within(tempo, whole.beat(tempo, p.start), whole.beat(tempo, p.endInclusive)) { if (i == 0) id else next++ }?.takeIf { it.length > MinNoteLength / 4 }
    }
    return copy(tracks = tracks.map { t -> if (t.regions.none { it.id == id }) t else t.copy(regions = t.regions.flatMap { if (it.id == id) left else listOf(it) }) }, nextId = next)
}

/** The hits between two moments of a file that are no more than [range] dB softer than the loudest, and at least [apart] seconds from the one before. */
fun Heard.hits(from: Double, to: Double, range: Float, apart: Double): List<Double> {
    val loud = transients.filter { it > from + 0.01 && it < to - 0.01 }.map { t -> val k = floor(t / PitchHop).toInt(); t to (0..6).maxOf { level(k + it) } }
    val top = loud.maxOfOrNull { it.second } ?: return emptyList()
    val out = ArrayList<Double>()
    loud.sortedBy { it.first }.forEach { (t, l) -> if (20 * log10(max(1e-6f, l) / max(1e-6f, top)) >= -range && t - (out.lastOrNull() ?: from) >= apart) out += t }
    return out
}

/** Cuts a region just before each of these moments of its file. */
fun Project.splitAt(id: Long, hits: List<Double>): Project {
    val whole = regionOf(id)?.piece() ?: return this
    if (cellOf(id) != null) return this
    // From the last to the first, as what is left of a cut keeps its id.
    return hits.sortedDescending().fold(this) { p, s -> p.splitRegion(id, whole.beat(tempo, s - Ahead)) }
}
