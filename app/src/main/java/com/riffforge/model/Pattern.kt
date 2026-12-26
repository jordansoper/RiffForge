package com.riffforge.model

import kotlinx.serialization.Serializable
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random

/** [gate] is how long it sounds, in steps; over 1 it holds into the next ones. [chance] is decided anew on each pass. */
@Serializable data class Step(val velocity: Float = 0.8f, val gate: Float = 0.9f, val repeats: Int = 1, val chance: Float = 1f)
/** [steps] holds only those that play, by position. */
@Serializable data class StepRow(val pitch: Int, val steps: Map<Int, Step> = emptyMap(), val muted: Boolean = false)

/** A step sequencer's grid, repeated to fill its region. [rate] is a step's length in beats; [swing] is as in [swing]. [human] is how loosely it is played, up to 1. [crash] is struck once at the start, in place of the cymbal there. */
@Serializable data class StepPattern(val length: Int = 16, val rate: Double = 0.25, val swing: Double = 0.5, val rows: List<StepRow> = emptyList(), val human: Float = 0f, val crash: Int? = null)

const val MaxSteps = 128
const val MaxGate = 16f

/** Rows to start from: the kit, the sampler's own keys, or an octave of C major. Highest first, as on the page. */
fun Track.newPattern(): StepPattern = StepPattern(rows = when {
    instrument.isKit -> listOf(49, 51, 46, 42, 50, 43, 38, 36)
    sampleZones.isNotEmpty() -> sampleZones.map { it.root }.distinct().sorted().take(16).reversed()
    else -> (if (instrument.isBass) 36 else 60).let { base -> listOf(12, 11, 9, 7, 5, 4, 2, 0).map { base + it } }
}.map { StepRow(it) })

internal fun StepPattern.perform(length: Double): List<Note> = buildList {
    val passes = ceil(length / (this@perform.length * rate) - 1e-6).toInt()
    for (pass in 0 until passes) rows.filter { !it.muted }.forEach { row ->
        row.steps.forEach { (i, s) ->
            if (i >= this@perform.length || Random(((pass * 131 + row.pitch) * 131 + i).toLong()).nextFloat() >= s.chance) return@forEach
            val late = if (i % 2 == 1) (swing * 2 - 1) * rate else 0.0
            val start = (pass * this@perform.length + i) * rate + late
            val each = (rate - late) / s.repeats
            for (k in 0 until s.repeats) {
                val loose = Random(((pass * 131 + row.pitch) * 131 + i) * 8L + k + 7919)
                val off = if (human > 0) (loose.nextDouble() - 0.5) * 0.05 * human else 0.0
                val hard = if (human > 0) 1 + (loose.nextFloat() - 0.5f) * 0.3f * human else 1f
                add(Note(0, max(0.0, start + k * each + off), max(MinNoteLength, if (s.repeats > 1) each * min(1f, s.gate) else rate * s.gate), row.pitch, (s.velocity * hard).coerceIn(0.05f, 1f)))
            }
        }
    }
    if (crash != null) { removeAll { it.start < 0.03 && it.pitch in Cymbals }; add(Note(0, 0.0, max(MinNoteLength, rate), crash, 0.95f)) }
}

private val Cymbals = setOf(42, 46, 49, 51, 52, 53, 55, 57, 59)

/** Reads notes back as sixteenth steps, for editing what a player made. Null if the region is too long. */
fun Region.toPattern(): StepPattern? {
    val steps = ceil(length * 4 - 1e-6).toInt()
    if (steps > MaxSteps) return null
    val rows = notes.filter { !it.muted && it.start < length }.groupBy { it.pitch }.toSortedMap(reverseOrder()).map { (pitch, notes) ->
        StepRow(pitch, notes.associate { n -> min(steps - 1, (n.start * 4).roundToInt()) to Step(n.velocity, (n.length * 4).toFloat().coerceIn(0.1f, MaxGate)) })
    }
    return StepPattern(steps, rows = rows)
}
