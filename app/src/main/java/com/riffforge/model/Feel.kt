package com.riffforge.model

import kotlinx.serialization.Serializable
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.round
import kotlin.math.roundToInt

/*
 * The feel of a performance: how early or late, and how hard, each step of a bar or more was played. Taken from one
 * region it can be given to others.
 */

/** Played [late] beats after the grid, or before it if negative. */
@Serializable data class FeelStep(val late: Double, val velocity: Float)
/** One for every [grid] beats, over and over from the first bar of a region. Null where nothing was played. */
@Serializable data class Feel(val name: String, val grid: Double, val steps: List<FeelStep?>)

/** Something played, on a beat of the song. */
data class Onset(val beat: Double, val velocity: Float)

const val MostFeelBars = 8

/** All that is worth moving, with one on the very start. */
fun Heard.struck(from: Double, to: Double) = hits(from - 0.035, to, 30f, 0.03)

fun Region.played(): List<Onset> = notes.filter { !it.muted && it.start < length }.map { Onset(start + it.start, it.velocity) }
/** For a recording, the hits that were heard in it. */
fun Region.played(tempo: TempoMap, heard: Heard): List<Onset> {
    val p = piece() ?: return emptyList(); val from = p.source(tempo, start); val to = p.source(tempo, end)
    val hits = heard.struck(from, to); val loud = hits.associateWith { s -> (0..6).maxOf { heard.level((s / PitchHop).toInt() + it) } }; val top = loud.values.maxOrNull() ?: return emptyList()
    return hits.map { Onset(p.beat(tempo, it), (1 + log10(max(1e-3f, loud.getValue(it) / top)) / 2f).coerceIn(0.1f, 1f)) }
}

/** The feel of what was played in a region. Null if that was too little. */
fun Project.feelOf(name: String, region: Region, played: List<Onset>, grid: Double): Feel? {
    val from = bars.down(region.start); val bar = bars.barLength(region.start)
    val whole = ((bars.up(region.end) - from) / bar).roundToInt().coerceIn(1, MostFeelBars)
    val count = (whole * bar / grid).roundToInt()
    val steps = played.groupBy { round((it.beat - from) / grid).toInt().mod(count) }.mapValues { (_, l) ->
        // Of a chord or a flam, what was loudest says the most.
        val weight = l.sumOf { it.velocity.toDouble() }
        FeelStep(l.sumOf { p -> p.velocity * (p.beat - from).let { it - round(it / grid) * grid } } / weight, l.maxOf { it.velocity })
    }
    return if (steps.isEmpty()) null else Feel(name, grid, List(count) { steps[it] })
}

/** Where the feel has something played on [beat], counted from the region's first bar, and how hard. Null leaves it alone. */
private fun Feel.at(beat: Double): Pair<Double, Float>? = round(beat / grid).let { k -> steps[k.toInt().mod(steps.size)]?.let { k * grid + it.late to it.velocity } }

/** Moves the notes of a region towards a feel by [timing], and their velocities by [force], both 0 to 1. */
fun Project.giveFeel(id: Long, feel: Feel, timing: Double, force: Float): Project {
    val r = regionOf(id) ?: return this; val lead = r.start - bars.down(r.start)
    return mapNotes(id, r.notes.map { it.id }.toSet()) { n ->
        feel.at(lead + n.start)?.let { (to, v) -> n.copy(start = n.start + timing * (to - lead - n.start), velocity = n.velocity + force * (v - n.velocity)) } ?: n
    }
}
/** Moves the hits of a recording towards a feel. Turns Flex on if it is off. */
fun Project.giveFeel(id: Long, feel: Feel, hits: List<Double>, timing: Double): Project {
    val r = regionOf(id)?.takeIf { it.clip != null } ?: return this; val lead = r.start - bars.down(r.start)
    return (if (r.clip!!.flex == null) setFlex(id, FlexMode.Slicing) else this).placeAudio(id, hits) { b -> feel.at(lead + b)?.let { (to) -> b + timing * (to - lead - b) } ?: b }
}

/** Swing, for those who have no performance to take it from. */
val PlainFeels = listOf(0.5 to "1/8", 0.25 to "1/16").flatMap { (grid, name) -> listOf(54, 58, 62, 66).map { p -> Feel("Swing $name, $p%", grid, List(2) { FeelStep(if (it == 1) (p / 50.0 - 1) * grid else 0.0, if (it == 1) 0.7f else 0.85f) }) } }
