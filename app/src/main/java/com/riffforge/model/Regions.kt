package com.riffforge.model

import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/*
 * What can be done to whole regions, one or several at once. Those of generated regions that cannot be
 * put in terms of what made them turn them into MIDI regions.
 */

private const val Eps = 1e-6

/** The regions that are played. */
val Track.sounding get() = if (regions.none { it.muted }) regions else regions.filter { !it.muted }
/** Notes cannot go on an audio track, nor audio on another. */
fun Track.fits(r: Region) = if (r.isAudio) instrument == Instrument.Audio else instrument.hasNotes

/** The regions of the song in [ids], each with its track, from top to bottom and then in time. */
fun Project.placed(ids: Collection<Long>): List<Pair<Track, Region>> = tracks.flatMap { t -> t.regions.filter { it.id in ids }.sortedBy { it.start }.map { t to it } }
/** From the start of the first to the end of the last. Null if there are none. */
fun Project.spanOf(ids: Collection<Long>): ClosedFloatingPointRange<Double>? = placed(ids).map { it.second }.let { l -> if (l.isEmpty()) null else l.minOf { it.start }..l.maxOf { it.end } }
private val ClosedFloatingPointRange<Double>.length get() = endInclusive - start

fun Project.deleteRegions(ids: Collection<Long>) = ids.fold(this) { p, id -> p.deleteRegion(id) }
fun Project.shiftRegions(ids: Collection<Long>, by: Double): Project = max(by, -(spanOf(ids)?.start ?: 0.0)).let { b -> ids.fold(this) { p, id -> p.updateRegion(id) { it.copy(start = max(0.0, it.start + b)) } } }

/** Adds copies of regions, given with their tracks. */
private fun Project.adding(new: List<Pair<Long, Region>>): Project {
    var next = nextId
    val made = new.groupBy({ it.first }, { it.second.reissued { next++ } })
    return copy(tracks = tracks.map { t -> made[t.id]?.let { t.copy(regions = t.regions + it) } ?: t }, nextId = next)
}

/** Puts [times] copies after the regions, all of them together each time. */
fun Project.repeatRegions(ids: Collection<Long>, times: Int): Project {
    val span = spanOf(ids)?.length ?: return this
    return adding((1..times).flatMap { k -> placed(ids).map { (t, r) -> t.id to r.copy(start = r.start + k * span) } })
}

/** Repeats the regions for as long as the song lasts, or until something else on the same track. The last copy may be shorter. */
fun Project.repeatToEnd(ids: Collection<Long>): Project {
    val span = spanOf(ids) ?: return this
    return adding(placed(ids).groupBy({ it.first }, { it.second }).flatMap { (t, regions) ->
        val limit = t.regions.filter { it.id !in ids && it.end > span.endInclusive + Eps }.minOfOrNull { it.start }?.let { min(it, end) } ?: end
        regions.flatMap { r -> generateSequence(1) { it + 1 }.map { r.start + it * span.length }.takeWhile { it < limit - MinNoteLength }.map { t.id to r.copy(start = it, length = min(r.length, limit - it)) } }
    })
}

/** A region that was copied, and how many tracks below the topmost one it was. */
class CopiedRegion(val below: Int, val region: Region)
fun Project.copied(ids: Collection<Long>): List<CopiedRegion> = placed(ids).let { l -> val top = l.minOfOrNull { tracks.indexOf(it.first) } ?: 0; l.map { (t, r) -> CopiedRegion(tracks.indexOf(t) - top, r) } }

/** Puts copies on a track and those below it, the earliest on beat [at]. Those with no track that could play them are left out. */
fun Project.pasteRegions(trackId: Long, clip: List<CopiedRegion>, at: Double): Project {
    val top = tracks.indexOfFirst { it.id == trackId }
    if (top < 0 || clip.isEmpty()) return this
    val first = clip.minOf { it.region.start }
    return adding(clip.mapNotNull { c -> tracks.getOrNull(top + c.below)?.takeIf { it.fits(c.region) }?.let { it.id to c.region.copy(start = max(0.0, at) + c.region.start - first) } })
}

// --- Notes -------------------------------------------------------------------------------------------

/** Turns a player's or chord region into a MIDI region, since it would otherwise play the old notes again. */
private fun Region.freed() = if (session == null && motion == null) this else copy(session = null, motion = null)
private fun Region.mapAllNotes(f: (List<Note>, Double) -> List<Note>) = if (isFolder) copy(takes = takes.map { it.copy(notes = f(it.notes, it.length)) }).settled() else copy(notes = f(notes, length))

/** Makes a region's notes louder or softer. */
fun Project.scaleVelocity(id: Long, by: Float) = updateRegion(id) { r ->
    if (r.pattern != null) r.copy(pattern = r.pattern.copy(rows = r.pattern.rows.map { row -> row.copy(steps = row.steps.mapValues { (_, s) -> s.copy(velocity = (s.velocity * by).coerceIn(0.05f, 1f)) }) }))
    else if (r.motion != null) r.copy(motion = r.motion.copy(level = (r.motion.level * by).coerceIn(0.1f, 2f)))
    else r.freed().mapAllNotes { l, _ -> l.map { it.copy(velocity = (it.velocity * by).coerceIn(0.05f, 1f)) } }
}

// --- Time --------------------------------------------------------------------------------------------

private const val Slowest = 4.0
private val Rates = 1.0 / 32..4.0

/** How many times slower than it was recorded a clip that begins on [start] is played. */
private fun AudioClip.slowed(tempo: TempoMap, start: Double, length: Double) = flex?.let { (tempo.seconds(start + length) - tempo.seconds(start)) / max(1e-6, it.source(length) - it.source(0.0)) } ?: 1.0

private fun AudioClip.stretched(tempo: TempoMap, start: Double, length: Double, by: Double) = flexed(tempo, start, length, FlexMode.Polyphonic).let { c -> c.copy(flex = c.flex!!.copy(markers = c.flex.markers.map { it.copy(beat = it.beat * by) })) }

/** Makes a region last [by] times as long, with everything in it. Audio keeps its pitch. The project is unchanged if that would go too far. */
fun Project.stretchRegion(id: Long, by: Double): Project {
    val r = regionOf(id) ?: return this
    val clips = listOfNotNull(r.clip?.slowed(tempo, r.start, r.length)) + r.takes.mapNotNull { t -> t.clip?.slowed(tempo, r.start + t.start, t.length) }
    if (r.length * by < MinNoteLength * 4 || clips.any { it * by !in 1 / Slowest - 0.01..Slowest + 0.01 } || r.pattern?.let { it.rate * by !in Rates } == true) return this
    fun List<Note>.scaled() = map { it.copy(start = it.start * by, length = max(MinNoteLength, it.length * by)) }
    fun List<Wheel>.scaled() = map { w -> w.copy(points = w.points.map { it.copy(beat = it.beat * by) }) }
    return updateRegion(id) { x ->
        x.freed().copy(
            length = x.length * by, /* A pattern writes them again. */ notes = if (x.pattern != null) x.notes else x.notes.scaled(), wheels = x.wheels.scaled(), pattern = x.pattern?.let { it.copy(rate = it.rate * by) },
            clip = x.clip?.stretched(tempo, x.start, x.length, by), comp = x.comp.map { it.copy(from = it.from * by) },
            takes = x.takes.map { t -> t.copy(start = t.start * by, length = t.length * by, notes = t.notes.scaled(), wheels = t.wheels.scaled(), clip = t.clip?.stretched(tempo, x.start + t.start, t.length, by)) },
            fadeIn = x.fadeIn?.let { it.copy(length = it.length * by) }, fadeOut = x.fadeOut?.let { it.copy(length = it.length * by) },
        )
    }
}

/** The moment of its file, in seconds, by which a clip has ended. */
private fun AudioClip.last(tempo: TempoMap, start: Double, length: Double) = flex?.source(length) ?: (offset + tempo.seconds(start + length) - tempo.seconds(start))

/** The files a region plays, each with the last moment of it that is used: what has to be turned around for [reverseRegion]. */
fun Project.filesOf(id: Long): Map<String, Double> = regionOf(id)?.let { r ->
    (listOfNotNull(r.clip?.let { it.file to it.last(tempo, r.start, r.length) }) + r.takes.mapNotNull { t -> t.clip?.let { it.file to it.last(tempo, r.start + t.start, t.length) } }).groupBy({ it.first }, { it.second }).mapValues { it.value.max() }
}.orEmpty()

// --- Cutting and merging ----------------------------------------------------------------------------------

/** How many regions one can be cut into at once. */
const val MaxPieces = 128

/** Where a region is cut into equal parts, each as long as the first. None if there would be too many. */
fun Region.cuts(first: Double): List<Double> =
    if (first < MinNoteLength || length / first > MaxPieces) emptyList() else generateSequence(1) { it + 1 }.map { start + it * first }.takeWhile { it < end - MinNoteLength }.toList()

/** From the last cut to the first, as what is left of a cut keeps its id. */
fun Project.divideRegion(id: Long, first: Double): Project = regionOf(id)?.cuts(first).orEmpty().reversed().fold(this) { p, at -> p.splitRegion(id, at) }

/**
 * Makes one region out of several with notes on one track, named and coloured like the first. What is muted among
 * others that are not becomes muted notes, so it sounds as it did.
 */
fun Project.mergeNotes(ids: Collection<Long>): Project {
    val all = placed(ids).takeIf { l -> l.size > 1 && l.none { it.second.isAudio } && l.all { it.first.id == l[0].first.id } }?.map { it.second } ?: return this
    val first = all[0]; val end = all.maxOf { it.end }; val silent = all.all { it.muted }
    val rest = deleteRegions(all.drop(1).map { it.id })
    // The same player or chords all the way are still that.
    if ((first.session != null || first.motion != null) && all.all { it.session == first.session && it.motion == first.motion && it.muted == first.muted && it.wheels.isEmpty() && !it.isFolder } && all.zipWithNext().all { (a, b) -> kotlin.math.abs(b.start - a.end) < Eps })
        return rest.updateRegion(first.id) { it.copy(length = end - first.start) }
    var next = nextId
    val notes = all.flatMap { r -> r.notes.filter { it.start < r.length - Eps }.map { n ->
        n.copy(id = next++, start = r.start - first.start + n.start, length = max(MinNoteLength, min(n.length, r.length - n.start)), muted = n.muted || r.muted && !silent)
    } }.sortedBy { it.start }
    val moving = all.filter { silent || !it.muted }
    // Where regions overlap, the later one has the wheels.
    val wheels = strung(moving.mapIndexed { i, r -> Triple(r.start - first.start, min(r.end, moving.getOrNull(i + 1)?.start ?: r.end) - first.start, r.wheels) }.filter { (a, b) -> b - a > Eps })
    return rest.updateRegion(first.id) { Region(first.id, first.start, end - first.start, notes, wheels = wheels, muted = silent, name = first.name, color = first.color) }.copy(nextId = next)
}

/** Audio that carries straight on in one file all the way, as after a cut, is one region again. Null if it is not. */
fun Project.mergeCuts(ids: Collection<Long>): Project? {
    val all = placed(ids).map { it.second }
    return all.drop(1).fold(this) { p, r -> if (p.regionOf(all[0].id)?.let { it.fadeOut == null && r.fadeIn == null } != true || p.joinable(all[0].id)?.id != r.id) return null else p.joinRegion(all[0].id) }
}

/** Puts [file], which is what these regions sound like together, in their place. */
fun Project.mergedAudio(ids: Collection<Long>, file: String): Project {
    val all = placed(ids).map { it.second }; val first = all.firstOrNull() ?: return this
    return deleteRegions(all.drop(1).map { it.id }).updateRegion(first.id) { Region(first.id, first.start, all.maxOf { it.end } - first.start, clip = AudioClip(file), muted = all.all { it.muted }, name = first.name, color = first.color) }
}

/** A file that is another one backwards, and its length in seconds. */
class Backwards(val file: String, val seconds: Double)

private fun AudioClip.reversed(tempo: TempoMap, start: Double, length: Double, files: Map<String, Backwards>): AudioClip {
    val b = files.getValue(file)
    return copy(file = b.file, offset = max(0.0, b.seconds - last(tempo, start, length)), levels = levels.reversed().map { LevelPoint(max(0.0, b.seconds - it.at), it.db) }, flex = flex?.let { f ->
        f.copy(markers = f.markers.reversed().map { FlexMarker(b.seconds - it.at, length - it.beat) }, notes = f.notes.reversed().map { it.copy(start = b.seconds - it.end, end = b.seconds - it.start) })
    })
}

/** Turns a region around. For audio, [files] has each of [filesOf] backwards. */
fun Project.reverseRegion(id: Long, files: Map<String, Backwards> = emptyMap()): Project = updateRegion(id) { r ->
    fun List<Note>.turned(length: Double) = filter { it.start < length - Eps }.map { n -> min(n.end, length).let { n.copy(start = length - it, length = it - n.start) } }.sortedBy { it.start }
    fun List<Wheel>.turned(length: Double) = map { w -> w.copy(points = w.points.filter { it.beat <= length + Eps }.reversed().map { it.copy(beat = max(0.0, length - it.beat)) }) }.filter { it.points.isNotEmpty() }
    if (r.pattern != null) return@updateRegion r.copy(wheels = r.wheels.turned(r.length), pattern = r.pattern.let { p -> p.copy(rows = p.rows.map { row -> row.copy(steps = row.steps.filterKeys { it < p.length }.mapKeys { p.length - 1 - it.key }) }) })
    r.freed().copy(
        notes = r.notes.turned(r.length), wheels = r.wheels.turned(r.length), clip = r.clip?.reversed(tempo, r.start, r.length, files), fadeIn = r.fadeOut, fadeOut = r.fadeIn,
        takes = r.takes.map { t -> t.copy(start = r.length - t.end, notes = t.notes.turned(t.length), wheels = t.wheels.turned(t.length), clip = t.clip?.reversed(tempo, r.start + t.start, t.length, files)) },
        comp = r.comp.filter { it.from < r.length - Eps }.let { c -> c.mapIndexed { i, x -> CompPart(max(0.0, r.length - (c.getOrNull(i + 1)?.from ?: r.length)), x.take) }.reversed() },
    )
}

// --- By themselves -------------------------------------------------------------------------------------

/** Only these regions, heard whatever is muted or soloed, through everything the song plays them through. */
fun Project.only(ids: Collection<Long>): Project {
    val heard = tracks.filter { t -> t.regions.any { it.id in ids } }
    val through = heard.flatMap { listOfNotNull(it.output) + it.sends.keys }.toSet()
    return copy(
        loopOn = false, stacks = stacks.map { it.copy(muted = false, soloed = false) }, buses = buses.map { it.copy(muted = it.muted && it.slot !in through, soloed = false) },
        tracks = tracks.map { t -> t.copy(regions = t.regions.filter { it.id in ids }.map { it.copy(muted = false) }, cells = emptyList(), muted = t.muted && t !in heard, soloed = false, frozen = null) },
    )
}

/** Only these regions, in a song that starts with the bar the first of them is in. */
fun Project.excerpt(ids: Collection<Long>): Project {
    val from = bars.down(spanOf(ids)?.start ?: 0.0); val bar = bars.bar(from)
    return only(ids).copy(
        bpm = tempo.bpm(from), timeSignature = bars.signature(from), markers = markers.filter { it.beat >= from - Eps }.map { it.copy(beat = it.beat - from) },
        tempoChanges = tempoChanges.filter { it.beat > from + Eps }.map { it.copy(beat = it.beat - from) }, meterChanges = meterChanges.filter { it.bar > bar }.map { it.copy(bar = it.bar - bar) },
    ).let { p -> p.copy(tracks = p.tracks.map { t -> t.copy(regions = t.regions.map { it.copy(start = it.start - from) }) }) }
}

/** What becomes of regions that have been bounced. */
enum class Bounced(val label: String) { Mute("Mute them"), Delete("Delete them"), Keep("Leave them") }

internal val Automation.isMix get() = effect == null && param in VolumeParam..PanParam

/**
 * What to render for [bounced]: these regions of one track, through its plug-ins if [plugins], but not its fader.
 * A track that one of its plug-ins listens to is there too.
 */
fun Project.toBounce(trackId: Long, ids: Collection<Long>, plugins: Boolean): Project {
    val whole = mixed(); val t = whole.track(trackId)!!
    val listened = if (plugins) t.listened() else emptyList()
    fun Track.alone() = copy(cells = emptyList(), soloed = false, stack = null)
    return whole.copy(
        loopOn = false, masterGain = 1f, master = whole.master.copy(effects = emptyList(), automation = emptyList()), stacks = emptyList(), buses = emptyList(),
        tracks = whole.tracks.filter { it.id == trackId || it.slot in listened }.map { x ->
            if (x.id != trackId) x.alone().copy(output = null, sends = emptyMap())
            else x.alone().copy(
                regions = x.regions.filter { it.id in ids }.map { it.copy(muted = false) }, gain = 1f, pan = 0f, muted = false, frozen = null, output = null, sends = emptyMap(),
                effects = if (plugins) x.effects else emptyList(), automation = x.automation.filter { !it.isMix && (plugins || it.effect == null) },
            )
        },
    )
}

/** Puts the bounce on a track of its own below, set like the old one. Null if there is no room. */
fun Project.bounced(trackId: Long, ids: Collection<Long>, file: String, start: Double, seconds: Double, plugins: Boolean, then: Bounced): Project? {
    val t = track(trackId) ?: return null
    val added = addTrack(Instrument.Audio, "${t.name} bounce")
    if (added === this) return null
    val new = added.tracks.last().let { n -> t.copy(
        id = n.id, slot = n.slot, name = n.name, instrument = Instrument.Audio, tuning = null, arp = null, regions = emptyList(), cells = emptyList(), samples = emptyMap(), zones = emptyList(), synth = emptyMap(), frozen = null,
        effects = if (plugins) emptyList() else t.effects, automation = t.automation.filter { it.isMix || !plugins && it.effect != null },
    ) }
    val p = added.copy(tracks = tracks.flatMap { if (it.id == trackId) listOf(it, new) else listOf(it) }).addClip(new.id, AudioClip(file), start, seconds)
    return when (then) {
        Bounced.Mute -> ids.fold(p) { q, id -> q.updateRegion(id) { it.copy(muted = true) } }
        Bounced.Delete -> p.deleteRegions(ids)
        Bounced.Keep -> p
    }
}
