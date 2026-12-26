package com.riffforge.model

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/*
 * A take folder is a region that holds several performances of the same passage, and a comp: which of them
 * is heard when. For MIDI, the region's own notes are the comp, worked out by [settled]. Audio takes play
 * as [pieces]. Nothing is cut from a take, so the choice can always be changed.
 */

/** One performance. [start] is relative to the folder, and notes are relative to that. */
@Serializable
data class Take(val id: Long, val name: String, val start: Double, val length: Double, val notes: List<Note> = emptyList(), val clip: AudioClip? = null, val wheels: List<Wheel> = emptyList()) {
    val end get() = start + length
}

/** From [from], relative to the folder, until the next part, this [take] is heard. Null is silence. */
@Serializable
data class CompPart(val from: Double, val take: Long?)

/** A performance that has just been recorded, in song time. Its notes are relative to its start. */
data class Performance(val start: Double, val length: Double, val notes: List<Note> = emptyList(), val clip: AudioClip? = null, val wheels: List<Wheel> = emptyList()) { val end get() = start + length }

/** Part of an audio file as the engine plays it, in song time. Its [clip] begins on [origin], and is played as [plan] if there is one. */
class Piece(val id: Long, val start: Double, val end: Double, val clip: AudioClip, val origin: Double = start, val plan: FlexPlan? = null) {
    /** Which moment of the file is heard on [beat], in seconds. */
    fun source(tempo: TempoMap, beat: Double) = clip.flex?.source(beat - origin) ?: (clip.offset + tempo.seconds(beat) - tempo.seconds(origin))
}

private const val Eps = 1e-6

val Region.isFolder get() = takes.isNotEmpty()
val Region.isAudio get() = clip != null || takes.any { it.clip != null }

/** Where each part of the comp starts and ends within the folder. */
fun Region.compParts(): List<Triple<Double, Double, Take?>> = comp.mapIndexedNotNull { i, c ->
    val from = max(0.0, c.from); val to = min(length, comp.getOrNull(i + 1)?.from ?: length)
    if (to - from < Eps) null else Triple(from, to, takes.find { it.id == c.take })
}

private fun List<CompPart>.at(beat: Double) = lastOrNull { it.from <= beat + Eps }?.take

/** Without parts that are empty or carry on with the same take. */
private fun List<CompPart>.tidy() = filterIndexed { i, c -> i == lastIndex || this[i + 1].from - c.from > Eps }
    .fold(emptyList<CompPart>()) { l, c -> if (l.isNotEmpty() && l.last().take == c.take) l else l + c }

/** Uses a take from [a] to [b], or as much of that as it lasts. */
fun Region.swipe(take: Long, a: Double, b: Double): Region {
    val t = takes.find { it.id == take } ?: return this
    val from = maxOf(0.0, min(a, b), t.start); val to = minOf(length, max(a, b), t.end)
    if (to - from < Eps) return this
    val after = if (to > length - Eps) emptyList() else listOf(CompPart(to, comp.at(to)))
    return copy(comp = (comp.filter { it.from < from - Eps } + CompPart(from, take) + after + comp.filter { it.from > to + Eps && it.from < length - Eps }).tidy()).settled()
}

/** Uses only this take. */
fun Region.solo(take: Long) = copy(comp = listOf(CompPart(0.0, null))).swipe(take, 0.0, length)

/** Uses this take for the part of the comp around [beat]. */
fun Region.choose(take: Long, beat: Double) = compParts().find { beat >= it.first - Eps && beat < it.second }?.let { swipe(take, it.first, it.second) } ?: this

/** Moves the join between part [index] and the one before it, no further than its neighbours. */
fun Region.moveJoin(index: Int, to: Double): Region {
    if (index !in 1..comp.lastIndex) return this
    val low = max(0.0, comp[index - 1].from) + MinNoteLength; val high = min(length, comp.getOrNull(index + 1)?.from ?: length) - MinNoteLength
    return if (high < low) this else copy(comp = comp.mapIndexed { i, c -> if (i == index) c.copy(from = to.coerceIn(low, high)) else c }).settled()
}

/** Brings the notes of a MIDI folder up to date with its comp. */
fun Region.settled(): Region {
    if (!isFolder || isAudio) return this
    val heard = compParts().flatMap { (from, to, t) ->
        t?.notes.orEmpty().filter { t!!.start + it.start >= from - Eps && t.start + it.start < to - Eps }
            .map { it.copy(start = max(0.0, t!!.start + it.start), length = max(MinNoteLength, min(it.length, to - t.start - it.start))) }
    }
    val moved = if (takes.all { it.wheels.isEmpty() }) emptyList() else strung(compParts().map { (from, to, t) -> Triple(from, to, t?.wheels.orEmpty().cut(from - (t?.start ?: 0.0), to - (t?.start ?: 0.0))) })
    return if (heard == notes && moved == wheels) this else copy(notes = heard, wheels = moved)
}

/** Carries edits of the notes that were heard in [old] back to the takes they came from. */
internal fun Region.writtenBack(old: Region): Region {
    val before = old.notes.associateBy { it.id }; val now = notes.associateBy { it.id }
    var changed = takes.map { t ->
        t.copy(notes = t.notes.mapNotNull { n ->
            val was = before[n.id] ?: return@mapNotNull n
            val new = now[n.id] ?: return@mapNotNull null
            // The comp may have cut the note short, which is not an edit.
            if (new == was) n else new.copy(start = new.start - t.start, length = if (new.length == was.length) n.length else new.length)
        })
    }
    var comp = comp
    notes.filter { n -> n.id !in before || comp.at(n.start) != old.comp.at(before.getValue(n.id).start) }.forEach { n ->
        val home = changed.find { t -> t.notes.any { it.id == n.id } }
        val id = home?.id ?: comp.at(n.start) ?: comp.lastOrNull { it.take != null }?.take ?: changed.last().id
        changed = changed.map { t ->
            if (t.id != id) return@map t
            val start = min(t.start, n.start)
            val kept = if (home != null) t.notes else t.notes + n.copy(start = n.start - t.start)
            t.copy(start = start, length = max(t.end, n.end) - start, notes = if (start == t.start) kept else kept.map { it.copy(start = it.start + t.start - start) })
        }
        // A new or moved note has to be heard where it was put.
        if (comp.at(n.start) != id) comp = copy(takes = changed, comp = comp).swipe(id, n.start, n.end).comp
    }
    if (wheels != old.wheels) copy(takes = changed, comp = comp).compParts().forEach { (from, to, t) ->
        if (t != null) changed = changed.map { x ->
            if (x.id != t.id) x else (wheels + old.wheels).map { it.number }.distinct().fold(x) { y, n ->
                val new = wheels.of(n).ifEmpty { listOf(AutomationPoint(0.0, wheelRest(n) ?: return@fold y.copy(wheels = y.wheels.with(n, emptyList())))) }
                y.copy(wheels = y.wheels.written(n, from - x.start, to - x.start, new.cut(from, to)))
            }
        }
    }
    return copy(takes = changed, comp = comp)
}

/** What an audio region plays: its clip, or the parts of its takes that are in the comp. */
fun Region.pieces(tempo: TempoMap): List<Piece> {
    if (clip != null) return listOf(Piece(id, start, end, clip, plan = clip.plan(tempo, start, length)))
    if (!isAudio) return emptyList()
    return compParts().mapIndexedNotNull { i, (a, b, t) ->
        val from = max(a, t?.start ?: 0.0); val to = min(b, t?.end ?: 0.0)
        if (t?.clip == null || to - from < Eps) null
        // Apart from every region's id, and the same for as long as the folder is not edited.
        else Piece((1L shl 40) + id * 1024 + i % 1024, start + from, start + to, t.clip, start + t.start, t.clip.plan(tempo, start + t.start, t.length))
    }
}

/** A copy with ids of its own. */
internal fun Region.reissued(next: () -> Long): Region {
    val ids = takes.associate { it.id to next() }
    return copy(
        id = next(), notes = notes.map { it.copy(id = next()) }, comp = comp.map { it.copy(take = ids[it.take]) },
        takes = takes.map { t -> t.copy(id = ids.getValue(t.id), notes = t.notes.map { it.copy(id = next()) }) },
    ).settled()
}

/** Cuts a folder in two. Both parts keep every take, and audio takes their whole length. */
internal fun Region.splitFolder(cut: Double, second: () -> Long): Pair<Region, Region> {
    val ids = takes.associate { it.id to second() }
    val before = copy(length = cut, fadeOut = null, takes = takes.map { t -> t.copy(notes = t.notes.filter { t.start + it.start < cut - Eps }) })
    val after = copy(
        id = second(), start = start + cut, length = length - cut, fadeIn = null,
        takes = takes.map { t -> t.copy(id = ids.getValue(t.id), start = t.start - cut, notes = t.notes.filter { t.start + it.start >= cut - Eps }) },
        comp = (listOf(CompPart(0.0, comp.at(cut)?.let(ids::get))) + comp.filter { it.from > cut + Eps }.map { CompPart(it.from - cut, ids[it.take]) }).tidy(),
    )
    return before.settled() to after.settled()
}

/** The part of a region between two moments of the song. If its start is cut off it is another region, with an id from [new]. */
internal fun Region.within(tempo: TempoMap, from: Double, to: Double, new: () -> Long): Region? {
    if (end <= from + Eps || start >= to - Eps) return null
    var r = this
    if (start < from - Eps) {
        val cut = from - start
        val audio = isFolder && isAudio
        r = Region(
            new(), from, length - cut, notes.filter { it.start >= cut - Eps }.map { it.copy(start = max(0.0, it.start - cut)) }, clip?.from(tempo, start, from),
            takes = if (audio) takes.map { it.copy(start = it.start - cut) } else emptyList(),
            comp = if (audio) (listOf(CompPart(0.0, comp.at(cut))) + comp.filter { it.from > cut + Eps }.map { it.copy(from = it.from - cut) }).tidy() else emptyList(),
            fadeOut = fadeOut, wheels = wheels.cut(cut, length), muted = muted, name = name, color = color,
        )
    }
    if (r.end > to + Eps) r = (to - r.start).let { l -> r.copy(length = l, notes = r.notes.filter { it.start < l - Eps }, wheels = r.wheels.cut(0.0, l), session = null, pattern = null, motion = null, takes = if (r.isAudio) r.takes else emptyList(), comp = if (r.isAudio) r.comp else emptyList(), fadeOut = null) }
    return r
}

// --- Recording and unpacking ------------------------------------------------------------------------

private val Take.number get() = name.removePrefix("Take ").toIntOrNull() ?: 0
private fun Region.overlaps(from: Double, to: Double) = start < to - Eps && end > from + Eps

/** Regions of a track that [packRegions] would put in one folder with this one. */
fun Project.overlapping(id: Long): List<Region> {
    val r = regionOf(id) ?: return emptyList()
    return tracks.find { t -> t.regions.any { it.id == id } }?.regions.orEmpty().filter { it.id != id && it.overlaps(r.start, r.end) }
}

/** Puts a region and those it overlaps into a take folder. The last of them is heard where they compete. */
fun Project.packRegions(id: Long): Project = if (overlapping(id).isEmpty()) this else regionOf(id)!!.let { r -> addPerformances(tracks.first { t -> t.regions.any { it.id == id } }.id, emptyList(), r.start, r.end) }

/**
 * Adds what was recorded. A single performance on an empty stretch becomes an ordinary region. Otherwise it
 * joins the regions already there in a take folder, where the newest complete performance is heard.
 */
fun Project.addPerformances(trackId: Long, recorded: List<Performance>, from: Double = recorded.minOf { it.start }, to: Double = recorded.maxOf { it.end }): Project {
    val track = track(trackId) ?: return this
    var next = nextId
    val issue = { next++ }
    val under = track.regions.filter { it.overlaps(from, to) }
    if (under.isEmpty() && recorded.size == 1) {
        val p = recorded[0]
        val region = Region(issue(), p.start, p.length, p.notes.map { it.copy(id = issue()) }, p.clip, wheels = p.wheels)
        return updateTrack(trackId) { it.copy(regions = it.regions + region) }.copy(nextId = next)
    }
    val start = min(from, under.minOfOrNull { it.start } ?: from); val end = max(to, under.maxOfOrNull { it.end } ?: to)
    // Something recorded over muted regions is heard.
    val silent = recorded.isEmpty() && under.all { it.muted }
    val first = under.minByOrNull { it.start }
    var folder = Region(under.find { it.isFolder }?.id ?: under.firstOrNull()?.id ?: issue(), start, end - start, comp = listOf(CompPart(0.0, null)),
        fadeIn = under.find { it.start < start + Eps }?.fadeIn, fadeOut = under.find { it.end > end - Eps }?.fadeOut, muted = silent, name = first?.name, color = first?.color)
    var number = under.flatMap { it.takes }.maxOfOrNull { it.number } ?: 0
    under.forEach { r ->
        val shift = r.start - start
        val added = if (r.isFolder) r.takes.map { it.copy(start = it.start + shift) } else listOf(Take(issue(), "Take ${++number}", shift, r.length, r.notes, r.clip, r.wheels))
        folder = folder.copy(takes = folder.takes + added)
        folder = if (r.muted && !silent) folder else if (r.isFolder) r.compParts().fold(folder) { f, (a, b, t) -> if (t == null) f else f.swipe(t.id, a + shift, b + shift) } else folder.swipe(added[0].id, shift, shift + r.length)
    }
    val new = recorded.map { p -> Take(issue(), "Take ${++number}", p.start - start, p.length, p.notes.map { it.copy(id = issue()) }, p.clip, p.wheels) }
    folder = folder.copy(takes = folder.takes + new)
    // Stopping early in the last pass should not put half a take in front of a whole one.
    new.lastOrNull { t -> t.length > 0.9 * new.maxOf { it.length } }?.let { folder = folder.swipe(it.id, it.start, it.end) }
    val gone = under.map { it.id }.toSet()
    return updateTrack(trackId) { it.copy(regions = it.regions.filter { r -> r.id !in gone } + folder.settled()) }.copy(nextId = next)
}

/** Divides an audio recording that starts at [from] into the passes of the cycle it went round. [late] is how far into the file the music starts. */
fun Project.passesOf(file: String, late: Double, seconds: Double, from: Double): List<Performance> {
    fun beats(s: Double) = max(MinNoteLength, tempo.beat(tempo.seconds(from) + s) - from)
    val cycle = tempo.seconds(loopEnd) - tempo.seconds(loopStart)
    if (!loopOn || abs(from - loopStart) > Eps || seconds <= cycle) return listOf(Performance(from, beats(seconds), clip = AudioClip(file, late)))
    // Nobody stops exactly on the line: a sliver of one more pass is not a take.
    return (0..(seconds / cycle).toInt()).mapNotNull { i ->
        val length = min(cycle, seconds - i * cycle)
        if (length < min(1.0, cycle / 4)) null else Performance(from, beats(length), clip = AudioClip(file, late + i * cycle))
    }
}

/** Removes a take. What was heard of it is taken over by the newest other one. Two takes leave an ordinary region. */
fun Project.deleteTake(regionId: Long, takeId: Long): Project {
    val r = regionOf(regionId)?.takeIf { it.isFolder } ?: return this
    val left = r.takes.filter { it.id != takeId }
    if (left.isEmpty()) return deleteRegion(regionId)
    val gaps = r.compParts().filter { it.third?.id == takeId }
    val without = r.copy(takes = left, comp = r.comp.map { if (it.take == takeId) CompPart(it.from, null) else it }.tidy())
    val filled = gaps.fold(without) { f, (a, b, _) -> f.swipe(left.last().id, a, b) }.settled()
    val p = updateRegion(regionId) { filled }
    return if (left.size == 1) p.flattenTakes(regionId) else p
}

fun Project.updateTake(regionId: Long, takeId: Long, f: (Take) -> Take) = updateRegion(regionId) { r -> r.copy(takes = r.takes.map { if (it.id == takeId) f(it) else it }).settled() }

/** Replaces a folder with regions for its comp: one for MIDI, one for each part for audio. The takes are gone. */
fun Project.flattenTakes(id: Long): Project {
    val r = regionOf(id)?.takeIf { it.isFolder } ?: return this
    if (!r.isAudio) return updateRegion(id) { it.settled().copy(takes = emptyList(), comp = emptyList()) }
    if (cellOf(id) != null) return this  // there is room for one region only
    var next = nextId
    val regions = r.pieces(tempo).mapIndexed { i, p -> Region(if (i == 0) id else next++, p.start, p.end - p.start, clip = p.clip.from(tempo, p.origin, p.start)) }
        .let { l -> l.mapIndexed { i, x -> x.copy(fadeIn = r.fadeIn.takeIf { i == 0 }, fadeOut = r.fadeOut.takeIf { i == l.lastIndex }) } }
    return copy(tracks = tracks.map { t -> if (t.regions.none { it.id == id }) t else t.copy(regions = t.regions.flatMap { if (it.id == id) regions else listOf(it) }) }, nextId = next)
}

/** Puts every take on a new, muted track below, with the same sound, and flattens the folder. Null if there is no room. */
fun Project.unpackTakes(id: Long): Project? {
    val r = regionOf(id)?.takeIf { it.isFolder } ?: return this
    val source = tracks.find { t -> t.regions.any { it.id == id } } ?: return this
    val free = (0 until MaxTracks).filter { s -> tracks.none { it.slot == s } }
    if (free.size < r.takes.size) return null
    var next = nextId
    val added = r.takes.mapIndexed { i, t ->
        val region = Region(next++, max(0.0, r.start + t.start), t.length, t.notes.map { it.copy(id = next++) }, t.clip, wheels = t.wheels).let { x ->
            // After a split, a take can begin before the song does.
            val lost = x.start - (r.start + t.start)
            if (lost < Eps) x else x.copy(length = x.length - lost, clip = x.clip?.from(tempo, r.start + t.start, x.start), notes = x.notes.map { it.copy(start = max(0.0, it.start - lost)) }, wheels = x.wheels.cut(lost, x.length))
        }
        source.copy(id = next++, slot = free[i], name = "${source.name} ${t.name}", muted = true, soloed = false, automation = emptyList(), regions = listOf(region))
    }
    return copy(tracks = tracks.flatMap { if (it.id == source.id) listOf(it) + added else listOf(it) }, nextId = next).flattenTakes(id)
}
