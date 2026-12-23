package com.riffforge.model

import kotlin.math.max
import kotlin.math.min

/*
 * Punch recording. Playback starts ahead of a passage and runs past it, but only what is played between its two
 * points is kept, and only there is what the track already had silent.
 */

private const val Eps = 1e-6

/** Where playback starts, and what is recorded, all in beats. */
data class Punch(val from: Double, val start: Double, val end: Double)

/** How to record the punch range from a playhead on [beat]. Null if the cycle never gets there. */
fun Project.punch(beat: Double): Punch? {
    if (loopOn) {
        val start = max(loopStart, punchStart); val end = min(loopEnd, punchEnd)
        return if (end - start < MinNoteLength) null else Punch(loopStart, start, end)
    }
    // From before the passage, or else there is no telling when to come in.
    val from = if (beat < punchStart - Eps) bars.down(max(0.0, beat)) else bars.barStart(max(0, bars.bar(punchStart - 0.01)))
    return Punch(min(max(0.0, from), punchStart), punchStart, punchEnd)
}

/** Takes from an audio recording that starts at [from] and runs through the punch range once, or on every pass of the cycle. [late] is as for [passesOf]. */
fun Project.punchesOf(file: String, late: Double, seconds: Double, from: Double, punch: Punch): List<Performance> {
    val at = tempo.seconds(punch.start)
    val lead = at - tempo.seconds(from); val whole = tempo.seconds(punch.end) - at
    val cycle = tempo.seconds(loopEnd) - tempo.seconds(loopStart)
    val passes = if (loopOn) max(0, ((seconds - lead) / cycle).toInt()) else 0
    return (0..passes).mapNotNull { i ->
        val begin = lead + i * cycle; val length = min(whole, seconds - begin)
        // As with a cycle, a sliver of one more pass is not a take.
        if (length < if (i == 0) min(0.1, whole / 2) else min(1.0, whole / 4)) null
        else Performance(punch.start, max(MinNoteLength, tempo.beat(at + length) - punch.start), clip = AudioClip(file, late + begin))
    }
}

/** What a track plays while it is recorded over from [from] to [to]: nothing there, and everything else as it was. */
internal fun Project.silenced(slot: Int, from: Double, to: Double): Project = copy(tracks = tracks.map { t ->
    if (t.slot != slot) t else t.copy(regions = t.regions.map { it.whole() }.flatMap { r ->
        listOfNotNull(r.within(tempo, Double.NEGATIVE_INFINITY, from) { r.id }, r.within(tempo, to, Double.POSITIVE_INFINITY) { (1L shl 36) + r.id })
    })
})
