package com.riffforge.model

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/* What can be done to chosen notes of one region, besides what Editing.kt has. Times are the region's own. */

private const val Eps = 1e-6

/** From the start of the first to the end of the last. Null if there are none. */
fun Region.spanOf(ids: Set<Long>): ClosedFloatingPointRange<Double>? = notes.filter { it.id in ids }.let { l -> if (l.isEmpty()) null else l.minOf { it.start }..l.maxOf { it.end } }

/** How far apart copies of notes are put. */
enum class NoteSpacing(val label: String) { After("Right after"), Beat("On the next beat"), Bar("On the next bar") }

/** From one copy to the next, in beats. "Right after" rounds up to the [grid], as notes seldom sound for all of their time. */
fun Project.spacing(regionId: Long, ids: Set<Long>, spacing: NoteSpacing, grid: Double): Double {
    val r = regionOf(regionId) ?: return 0.0
    val span = r.spanOf(ids) ?: return 0.0
    val unit = when (spacing) {
        NoteSpacing.After -> grid.takeIf { it > 0 } ?: return max(MinNoteLength, span.endInclusive - span.start)
        NoteSpacing.Beat -> 1.0
        NoteSpacing.Bar -> bars.barLength(r.start + span.start)
    }
    return max(1.0, ceil((span.endInclusive - span.start) / unit - Eps)) * unit
}

/** What suits these notes: a chord or a single note goes on at once, a phrase of more than a beat on the beat. */
fun Region.usualSpacing(ids: Set<Long>): NoteSpacing {
    val span = spanOf(ids) ?: return NoteSpacing.After
    val chord = notes.filter { it.id in ids }.let { l -> l.maxOf { it.start } - l.minOf { it.start } < 0.05 }
    return if (chord || span.endInclusive - span.start <= 1 + Eps) NoteSpacing.After else NoteSpacing.Beat
}

/** Puts [times] copies after the notes, each [every] beats on. The region grows to a whole bar if it has to. Returns the new ids too. */
fun Project.repeatNotes(regionId: Long, ids: Set<Long>, times: Int, every: Double): Pair<Project, Set<Long>> {
    val chosen = regionOf(regionId)?.notes?.filter { it.id in ids }.orEmpty()
    if (chosen.isEmpty()) return this to emptySet()
    return pasteNotes(regionId, (1..times).flatMap { k -> chosen.map { it.copy(start = it.start + k * every) } }, chosen.minOf { it.start } + every)
}

/** Repeats the notes for as long as the region lasts. */
fun Project.fillWithNotes(regionId: Long, ids: Set<Long>, every: Double): Pair<Project, Set<Long>> {
    val r = regionOf(regionId) ?: return this to emptySet()
    if (every <= 0) return this to emptySet()
    var next = nextId
    val new = r.notes.filter { it.id in ids }.flatMap { n ->
        generateSequence(n.start + every) { it + every }.takeWhile { it < r.length - MinNoteLength / 2 }.map { n.copy(id = next++, start = it, length = min(n.length, r.length - it)) }
    }
    return if (new.isEmpty()) this to emptySet() else updateRegion(regionId) { it.copy(notes = it.notes + new) }.copy(nextId = next) to new.map { it.id }.toSet()
}

private fun Project.changing(regionId: Long, ids: Set<Long>, f: (Note, ClosedFloatingPointRange<Double>) -> Note): Project {
    val span = regionOf(regionId)?.spanOf(ids) ?: return this
    return updateRegion(regionId) { r ->
        val notes = r.notes.map { if (it.id in ids) f(it, span) else it }
        val end = notes.filter { it.id in ids }.maxOf { it.end }
        r.copy(notes = notes, length = if (end <= max(r.length, span.endInclusive) + Eps) r.length else bars.up(r.start + end) - r.start)
    }
}

/** Makes the notes last [by] times as long together, from where the first begins. */
fun Project.stretchNotes(regionId: Long, ids: Set<Long>, by: Double): Project = changing(regionId, ids) { n, span -> n.copy(start = span.start + (n.start - span.start) * by, length = max(MinNoteLength, n.length * by)) }

/** Turns the notes around, within the time they take now. */
fun Project.reverseNotes(regionId: Long, ids: Set<Long>): Project = changing(regionId, ids) { n, span -> n.copy(start = span.start + span.endInclusive - n.end) }

fun Project.muteNotes(regionId: Long, ids: Set<Long>, on: Boolean): Project = changing(regionId, ids) { n, _ -> n.copy(muted = on) }

/** Those of the notes that sound at [at], with room on either side of it. */
fun Region.splittable(ids: Set<Long>, at: Double) = notes.filter { it.id in ids && at > it.start + MinNoteLength - Eps && at < it.end - MinNoteLength + Eps }

/** Cuts the notes in two at [at]. */
fun Project.splitNotes(regionId: Long, ids: Set<Long>, at: Double): Project {
    val cut = regionOf(regionId)?.splittable(ids, at).orEmpty()
    if (cut.isEmpty()) return this
    var next = nextId
    return updateRegion(regionId) { r -> r.copy(notes = r.notes.flatMap { n -> if (n !in cut) listOf(n) else listOf(n.copy(length = at - n.start), n.copy(id = next++, start = at, length = n.end - at)) }) }.copy(nextId = next)
}

private fun Region.joinable(ids: Set<Long>) = notes.filter { it.id in ids }.groupBy { it.pitch }.values.filter { it.size > 1 }
fun Region.canJoin(ids: Set<Long>) = joinable(ids).isNotEmpty()

/** Makes one long note out of those on the same pitch. */
fun Project.joinNotes(regionId: Long, ids: Set<Long>): Project = updateRegion(regionId) { r ->
    val whole = r.joinable(ids).associate { l -> l.minBy { it.start }.let { first -> first.id to first.copy(length = l.maxOf { it.end } - first.start) } }
    val gone = r.joinable(ids).flatten().map { it.id }.toSet() - whole.keys
    r.copy(notes = r.notes.filter { it.id !in gone }.map { whole[it.id] ?: it })
}
