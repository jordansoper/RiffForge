package com.riffforge.model

import kotlin.math.max

/*
 * Session player, pattern and chord regions keep what they were made from, and their notes besides, so that
 * the engine, the editors and export need to know nothing about them.
 */

/** What double-tapping an empty lane makes. Names are saved in projects. */
enum class RegionKind(val label: String) { Midi("MIDI"), Pattern("Pattern"), Player("Session Player"), Chords("Chords") }

/** What regions on a track of this instrument can be. */
val Instrument.kinds get() = RegionKind.entries.filter { (it != RegionKind.Player || player != null) && (it != RegionKind.Chords || playsChords) }

val Region.generated get() = session != null || pattern != null || motion != null

/**
 * Brings generated regions up to date after an edit to [old]. One whose notes were edited by hand
 * becomes an ordinary region instead, or the next change would undo that work.
 */
fun Project.refreshed(old: Project? = null): Project {
    if (old != null && old.chords === chords && old.bars.parts.sameAs(bars.parts) && old.markers === markers && old.tracks.size == tracks.size &&
        old.tracks.indices.all { i -> val a = old.tracks[i]; val b = tracks[i]; a.id == b.id && a.regions === b.regions && a.cells === b.cells && a.instrument == b.instrument && (a.strings === b.strings || a.strings == b.strings) }) return this
    if (tracks.none { t -> t.material.any { it.generated || it.isFolder } }) return this
    val before = old?.tracks?.flatMap { it.material }?.filter { it.generated || it.isFolder }?.associateBy { it.id }.orEmpty()
    val settled = if (tracks.none { t -> t.material.any { it.isFolder } }) this else copy(tracks = tracks.map { t ->
        t.mapMaterial { r ->
            val was = before[r.id]
            val byHand = was != null && was.isFolder && was.takes === r.takes && was.comp === r.comp && (was.notes !== r.notes && was.notes != r.notes || was.wheels != r.wheels)
            (if (byHand) r.writtenBack(was) else r).settled()
        }
    })
    var p = settled.copy(tracks = settled.tracks.map { t ->
        t.mapMaterial { r ->
            val was = before[r.id]
            val byHand = was != null && was.notes !== r.notes && was.notes != r.notes
            if (r.generated && (byHand || (r.session != null && t.instrument.player == null) || (r.motion != null && !t.instrument.playsChords))) r.copy(session = null, pattern = null, motion = null) else r
        }
    })

    // Whoever is followed goes first. A circle of followers settles for the notes there are.
    val waiting = p.tracks.filter { t -> t.material.any { it.generated } }.map { it.id }.toMutableList()
    while (waiting.isNotEmpty()) {
        val id = waiting.firstOrNull { w -> p.track(w)!!.material.none { r -> r.session?.follow.let { it != null && it != w && it in waiting } } } ?: waiting.first()
        waiting -= id
        p.track(id)!!.material.forEach { r ->
            val t = p.track(id)!!
            val notes = (r.session?.let { p.perform(t, r, it.copy(follow = it.follow?.takeIf { f -> f != id })) } ?: r.pattern?.perform(r.length) ?: r.motion?.let { p.play(t, r, it) } ?: return@forEach).tidy(r.length)
            if (notes.size == r.notes.size && notes.indices.all { notes[it] == r.notes[it].copy(id = 0) }) return@forEach
            var next = p.nextId
            p = p.updateRegion(r.id) { it.copy(notes = notes.map { n -> n.copy(id = next++) }) }.copy(nextId = next)
        }
    }
    return p
}

private fun List<BarMap.Part>.sameAs(o: List<BarMap.Part>) = size == o.size && indices.all { this[it].bar == o[it].bar && this[it].signature == o[it].signature }

/** In order, inside the region, and no key struck while it is still down. */
private fun List<Note>.tidy(length: Double): List<Note> = filter { it.start < length - 1e-6 }.groupBy { it.pitch }.values.flatMap { same ->
    val l = same.sortedBy { it.start }.fold(mutableListOf<Note>()) { out, n -> out.apply { if (isEmpty() || n.start - last().start > 0.03) add(n) else if (n.velocity > last().velocity) set(lastIndex, n.copy(start = last().start)) } }
    l.mapIndexed { i, n -> n.copy(length = max(MinNoteLength, minOf(n.length, (l.getOrNull(i + 1)?.start ?: length) - n.start))) }
}.sortedWith(compareBy({ it.start }, { it.pitch }))

fun Project.toMidiRegion(id: Long) = updateRegion(id) { it.copy(session = null, pattern = null, motion = null, takes = emptyList(), comp = emptyList()) }

/** Up to eight bars, or as far as the next region. */
fun Project.addRegion(trackId: Long, bar: Int, kind: RegionKind): Project {
    val t = track(trackId) ?: return this
    val start = bars.barStart(bar)
    val next = t.regions.map { it.start }.filter { it > start + 1e-6 }.minOrNull() ?: Double.MAX_VALUE
    val end = minOf(bars.barStart(bar + if (kind == RegionKind.Player) 8 else 4), next)
    val region = Region(
        nextId, start, end - start,
        session = if (kind == RegionKind.Player && t.instrument.player != null) Session() else null,
        pattern = if (kind == RegionKind.Pattern) t.newPattern() else null,
        motion = if (kind == RegionKind.Chords && t.instrument.playsChords) t.newMotion() else null,
    )
    return updateTrack(trackId) { it.copy(regions = it.regions + region) }.copy(nextId = nextId + 1)
}
