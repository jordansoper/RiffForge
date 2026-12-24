package com.riffforge.model

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.random.Random

// Pure project transformations. Each returns a new Project, so undo is just keeping the old one.

private const val Eps = 1e-6
const val MinNoteLength = 1.0 / 32

fun Project.updateTrack(id: Long, f: (Track) -> Track) = when {
    id == MasterId -> copy(master = f(master))
    buses.any { it.id == id } -> copy(buses = buses.map { if (it.id == id) f(it) else it })
    else -> copy(tracks = tracks.map { if (it.id == id) f(it) else it })
}

fun Project.updateRegion(id: Long, f: (Region) -> Region) = copy(
    tracks = tracks.map { t -> if (t.material.none { it.id == id }) t else t.mapMaterial { if (it.id == id) f(it) else it } },
)

/** A region of the song, or of a cell. */
fun Project.regionOf(id: Long?): Region? = tracks.firstNotNullOfOrNull { t -> t.material.find { it.id == id } }

/** Starts with nothing on it but what is asked for. [name] is numbered if it is taken; null uses the instrument's. */
fun Project.addTrack(instrument: Instrument, name: String? = null, effects: List<EffectSlot> = emptyList(), tuning: String = StandardTuning, output: Int? = null): Project {
    val slot = (0 until MaxTracks).firstOrNull { s -> tracks.none { it.slot == s } } ?: return this
    val base = name ?: instrument.label
    val free = generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base $it" }.first { n -> tracks.none { it.name == n } }
    return copy(tracks = tracks + Track(nextId, slot, free, instrument, effects = effects, tuning = tuning.takeIf { instrument.isStringed }, output = output), nextId = nextId + 1)
}

fun Project.addBus(name: String? = null): Project {
    val slot = (MaxTracks until MasterSlot).firstOrNull { s -> buses.none { it.slot == s } } ?: return this
    return copy(buses = buses + Track(nextId, slot, name ?: "Bus ${slot - MaxTracks + 1}", Instrument.Bus, gain = 1f), nextId = nextId + 1)
}

/** Deletes a track or bus. Whatever played into a bus goes to the stereo output again. */
fun Project.deleteTrack(id: Long): Project {
    val gone = track(id) ?: return this
    val rest = tracks.filter { it.id != id }.map { t ->
        if (gone.instrument == Instrument.Bus) t.copy(output = t.output.takeIf { it != gone.slot }, sends = t.sends - gone.slot) else t
    }
    // A sidechain listening to a deleted track must not start listening to the next one in its place.
    val quiet = { t: Track -> t.copy(effects = t.effects.map { e ->
        if (e.type == EffectType.Compressor && e.values[SidechainParam]?.toInt() == gone.slot + 1) e.copy(values = e.values - SidechainParam) else e
    }) }
    return copy(tracks = rest.map(quiet), buses = buses.filter { it.id != id }.map(quiet), master = quiet(master)).tidyStacks()
}

fun Project.duplicateTrack(id: Long): Project {
    val source = track(id) ?: return this
    val slot = (0 until MaxTracks).firstOrNull { s -> tracks.none { it.slot == s } } ?: return this
    var next = nextId
    val regions = source.regions.map { r -> r.reissued { next++ } }
    val cells = source.cells.map { c -> c.copy(region = c.region.reissued { next++ }) }
    val copy = source.copy(id = next++, slot = slot, name = "${source.name} copy", regions = regions, cells = cells, soloed = false)
    return copy(tracks = tracks.flatMap { if (it.id == id) listOf(it, copy) else listOf(it) }, nextId = next)
}

fun Project.addRegion(trackId: Long, start: Double, length: Double): Project {
    val region = Region(nextId, max(0.0, start), length)
    return updateTrack(trackId) { it.copy(regions = it.regions + region) }.copy(nextId = nextId + 1)
}

/** Adds [seconds] of audio to a track. Its length in beats follows the tempo there. */
fun Project.addClip(trackId: Long, clip: AudioClip, start: Double, seconds: Double): Project {
    val region = Region(nextId, start, max(MinNoteLength, tempo.beat(tempo.seconds(start) + seconds) - start), clip = clip)
    return updateTrack(trackId) { it.copy(regions = it.regions + region) }.copy(nextId = nextId + 1)
}

fun Project.duplicateRegion(id: Long): Project {
    val t = tracks.find { tr -> tr.regions.any { it.id == id } } ?: return this
    val r = t.regions.first { it.id == id }
    var next = nextId
    val copy = r.reissued { next++ }.copy(start = r.end)
    return updateTrack(t.id) { it.copy(regions = it.regions + copy) }.copy(nextId = next)
}

/** Puts [times] copies after a region, end to end. */
fun Project.repeatRegion(id: Long, times: Int): Project {
    val t = tracks.find { tr -> tr.regions.any { it.id == id } } ?: return this
    val r = t.regions.first { it.id == id }
    var next = nextId
    val copies = (0 until times).map { k -> r.reissued { next++ }.copy(start = r.end + k * r.length) }
    return updateTrack(t.id) { it.copy(regions = it.regions + copies) }.copy(nextId = next)
}

/** Puts a copy of a region on a track. */
fun Project.pasteRegion(trackId: Long, region: Region, start: Double): Project {
    var next = nextId
    val copy = region.reissued { next++ }.copy(start = max(0.0, start))
    return updateTrack(trackId) { it.copy(regions = it.regions + copy) }.copy(nextId = next)
}

private val Region.pitches get() = pattern?.rows?.map { it.pitch } ?: if (isFolder) takes.flatMap { t -> t.notes.map { it.pitch } } else notes.map { it.pitch }

/** How far a region's notes can be moved with all of them still on the keyboard, in semitones. Empty without notes. */
val Region.transposable: IntRange get() = pitches.let { if (it.isEmpty()) IntRange.EMPTY else -it.min()..127 - it.max() }

/** Moves everything in a region, all of its takes too. A pattern stays a pattern. Strings are chosen again. */
fun Project.transposeRegion(id: Long, semitones: Int): Project {
    val r = regionOf(id) ?: return this
    if (semitones == 0 || semitones !in r.transposable) return this
    fun List<Note>.moved() = map { it.copy(pitch = it.pitch + semitones, string = null) }
    return updateRegion(id) { x ->
        if (x.pattern != null) x.copy(pattern = x.pattern.copy(rows = x.pattern.rows.map { it.copy(pitch = it.pitch + semitones) }))
        else if (x.isFolder) x.copy(takes = x.takes.map { t -> t.copy(notes = t.notes.moved()) })
        else x.copy(notes = x.notes.moved())
    }
}

fun Project.deleteRegion(id: Long) = copy(tracks = tracks.map { t -> t.copy(regions = t.regions.filter { it.id != id }, cells = t.cells.filter { it.region.id != id }) })

/**
 * Adds a note given in song time. It goes to the region under it, or to [preferred] if the note is
 * no more than [reach] past its end; that region then grows to a whole bar. Otherwise it starts a new region.
 * If [preferred] is in a cell the time is the cell's own, and nothing else is considered.
 */
fun Project.addNote(trackId: Long, note: Note, preferred: Long? = null, reach: Double = bars.barLength(note.start)): Project {
    val t = track(trackId) ?: return this
    val cell = t.cells.find { it.region.id == preferred }?.region
    if (cell != null && note.start >= cell.end + reach) return this
    val under = (cell?.let(::listOf) ?: t.regions).filter { note.start >= it.start - Eps && note.start < it.end - Eps }
    val target = under.find { it.id == preferred } ?: under.lastOrNull() ?: cell
        ?: t.regions.find { it.id == preferred && note.start >= it.start && note.start < it.end + reach }
    if (target == null) {
        val from = bars.down(note.start)
        val length = bars.up(note.end) - from
        val region = Region(nextId, from, length, listOf(note.copy(id = nextId + 1, start = note.start - from)))
        return updateTrack(trackId) { it.copy(regions = it.regions + region) }.copy(nextId = nextId + 2)
    }
    val local = note.copy(id = nextId, start = max(0.0, note.start - target.start))
    val grown = if (local.end <= target.length + Eps) target.length else bars.up(target.start + local.end) - target.start
    return updateRegion(target.id) { it.copy(length = grown, notes = it.notes + local) }.copy(nextId = nextId + 1)
}

/** Applies [f] to the chosen notes and clamps the results to something playable. */
fun Project.mapNotes(regionId: Long, ids: Set<Long>, f: (Note) -> Note) = updateRegion(regionId) { r ->
    r.copy(notes = r.notes.map { n ->
        if (n.id !in ids) n else f(n).let {
            it.copy(
                start = it.start.coerceIn(0.0, max(0.0, r.length - MinNoteLength)), length = max(MinNoteLength, it.length),
                pitch = it.pitch.coerceIn(0, 127), velocity = it.velocity.coerceIn(0.05f, 1f),
                string = if (it.pitch != n.pitch && it.string == n.string) null else it.string,  // refinger after a pitch change
            )
        }
    })
}

fun Project.deleteNotes(regionId: Long, ids: Set<Long>) = updateRegion(regionId) { r -> r.copy(notes = r.notes.filter { it.id !in ids }) }

/** Pastes copies after shifting them so the earliest lands at [at] (region time). Returns the new ids too. */
fun Project.pasteNotes(regionId: Long, clip: List<Note>, at: Double): Pair<Project, Set<Long>> {
    val r = regionOf(regionId) ?: return this to emptySet()
    if (clip.isEmpty()) return this to emptySet()
    val shift = at - clip.minOf { it.start }
    var next = nextId
    val pasted = clip.map { it.copy(id = next++, start = it.start + shift) }
    val length = max(r.length, bars.up(r.start + pasted.maxOf { it.end }) - r.start)
    return updateRegion(regionId) { it.copy(length = length, notes = it.notes + pasted) }.copy(nextId = next) to pasted.map { it.id }.toSet()
}

fun snap(t: Double, grid: Double) = if (grid <= 0) t else round(t / grid) * grid
fun snapDown(t: Double, grid: Double) = if (grid <= 0) t else floor(t / grid + Eps) * grid

/** Snaps starts to [grid] on the song timeline, keeping lengths. */
fun Project.quantize(regionId: Long, ids: Set<Long>, grid: Double): Project {
    val offset = regionOf(regionId)?.start ?: return this
    return mapNotes(regionId, ids) { it.copy(start = snap(it.start + offset, grid) - offset) }
}

/**
 * Delays every second [grid] step, so that of each pair the first takes [amount] of the time:
 * 0.5 is straight and 0.667 is triplet swing. Notes are put on the grid first, so it can be redone.
 */
fun Project.swing(regionId: Long, ids: Set<Long>, grid: Double, amount: Double): Project {
    val offset = regionOf(regionId)?.start ?: return this
    return mapNotes(regionId, ids) { n ->
        val step = floor((n.start + offset) / grid / 2 + Eps).let { pair ->
            val within = (n.start + offset) / grid - pair * 2  // 0 until 2 grid steps
            // A step that was already swung sits up to three quarters of the way along.
            pair * 2 + if (within < 0.5) 0.0 else if (within < 1.75) 1.0 else 2.0
        }
        val late = if (step.toLong() % 2 != 0L) (amount * 2 - 1) * grid else 0.0
        n.copy(start = step * grid + late - offset)
    }
}

/** Loosens timing by up to [beats] and velocity by up to [velocity]. Chords stay together. */
fun Project.humanize(regionId: Long, ids: Set<Long>, beats: Double, velocity: Float, random: Random = Random.Default): Project {
    val shifts = HashMap<Double, Double>()
    return mapNotes(regionId, ids) { n ->
        val shift = shifts.getOrPut(n.start) { (random.nextDouble() * 2 - 1) * beats }
        n.copy(start = n.start + shift, velocity = n.velocity + (random.nextFloat() * 2 - 1) * velocity)
    }
}

/** Cuts a region in two at a song position. A note across the cut stays in the first part, shortened. */
fun Project.splitRegion(id: Long, at: Double): Project {
    val t = tracks.find { tr -> tr.regions.any { it.id == id } } ?: return this
    val r = t.regions.first { it.id == id }
    val cut = at - r.start
    if (cut < MinNoteLength || cut > r.length - MinNoteLength) return this
    if (r.isFolder) {
        var next = nextId
        val (a, b) = r.splitFolder(cut) { next++ }
        return updateTrack(t.id) { it.copy(regions = it.regions.flatMap { x -> if (x.id == id) listOf(a, b) else listOf(x) }) }.copy(nextId = next)
    }
    if (r.generated) {
        // Two players carry on where one was. A pattern can only be cut where it repeats.
        val whole = r.pattern?.let { p -> (cut / (p.length * p.rate)).let { kotlin.math.abs(it - round(it)) < Eps } } ?: true
        if (!whole) return toMidiRegion(id).splitRegion(id, at)
        return updateTrack(t.id) { it.copy(regions = it.regions.flatMap { x -> if (x.id == id) listOf(r.copy(length = cut, wheels = r.wheels.cut(0.0, cut)), r.copy(id = nextId, start = at, length = r.length - cut, wheels = r.wheels.cut(cut, r.length))) else listOf(x) }) }.copy(nextId = nextId + 1)
    }
    val (before, after) = r.notes.filter { it.start < r.length }.partition { it.start < cut - Eps }
    val first = r.copy(length = cut, fadeOut = null, wheels = r.wheels.cut(0.0, cut), notes = before.map { if (it.end > cut) it.copy(length = max(MinNoteLength, cut - it.start)) else it })
    val second = Region(
        nextId, at, r.length - cut, after.map { it.copy(start = max(0.0, it.start - cut)) },
        r.clip?.from(tempo, r.start, at), fadeOut = r.fadeOut, wheels = r.wheels.cut(cut, r.length),
    )
    return updateTrack(t.id) { it.copy(regions = it.regions.flatMap { x -> if (x.id == id) listOf(first, second) else listOf(x) }) }.copy(nextId = nextId + 1)
}

/** The region that [joinRegion] would add to this one. Audio must carry straight on in the same file. */
fun Project.joinable(id: Long): Region? {
    val regions = tracks.find { t -> t.regions.any { it.id == id } }?.regions ?: return null
    val r = regions.first { it.id == id }
    val next = regions.filter { it.start >= r.end - Eps }.minByOrNull { it.start } ?: return null
    if (!r.isAudio && !next.isAudio) return next
    if (r.clip == null || next.clip == null || next.start > r.end + Eps) return null
    return next.takeIf { r.clip.leadsTo(next.clip, tempo, r.start, r.length) }
}

fun Project.joinRegion(id: Long): Project {
    val next = joinable(id) ?: return this
    regionOf(id)?.takeIf { it.session != null && it.session == next.session && next.start < it.end + Eps && it.wheels.isEmpty() && next.wheels.isEmpty() }?.let { r -> return deleteRegion(next.id).updateRegion(id) { it.copy(length = next.end - r.start) } }
    return deleteRegion(next.id).toMidiRegion(id).updateRegion(id) { r ->
        val shift = next.start - r.start
        val kept = r.notes.filter { it.start < r.length }.map { if (it.end > r.length) it.copy(length = max(MinNoteLength, r.length - it.start)) else it }
        r.copy(length = next.end - r.start, fadeOut = next.fadeOut, wheels = strung(listOf(Triple(0.0, r.length, r.wheels), Triple(shift, shift + next.length, next.wheels))), notes = kept + next.notes.filter { it.start < next.length }.map { it.copy(start = it.start + shift) })
    }
}

// --- Automation -------------------------------------------------------------------------------

fun Track.automationOf(target: Pair<EffectType?, Int>) = automation.find { it.target == target }

/** Replaces the points of one lane. Without points the control goes back to its knob or fader. */
fun Track.withAutomation(target: Pair<EffectType?, Int>, points: List<AutomationPoint>) = copy(
    automation = automation.filter { it.target != target } +
        if (points.isEmpty()) emptyList() else listOf(Automation(target.first, target.second, points.sortedBy { it.beat })),
)

fun List<AutomationPoint>.valueAt(beat: Double): Float {
    val i = indexOfFirst { it.beat > beat }
    if (i < 0) return last().value
    if (i == 0) return first().value
    val a = this[i - 1]; val b = this[i]
    return a.value + (b.value - a.value) * ((beat - a.beat) / (b.beat - a.beat)).toFloat()
}

// --- Song structure ----------------------------------------------------------------------------

/** Sets what happens at a bar line. Null removes that change. At the first bar, tempo and time signature are the project's own. */
fun Project.setSongPoint(bar: Int, section: String?, bpm: Int?, signature: TimeSignature?): Project {
    val beat = bars.barStart(bar)
    val here = { b: Double -> kotlin.math.abs(b - beat) < Eps }
    val named = copy(markers = (markers.filterNot { here(it.beat) } + listOfNotNull(section?.let { Marker(beat, it) })).sortedBy { it.beat })
    if (bar == 0) return named.copy(bpm = bpm ?: this.bpm, timeSignature = signature ?: timeSignature)
    return named.copy(
        tempoChanges = (tempoChanges.filterNot { here(it.beat) } + listOfNotNull(bpm?.let { TempoChange(beat, it) })).sortedBy { it.beat },
        meterChanges = (meterChanges.filterNot { it.bar == bar } + listOfNotNull(signature?.let { MeterChange(bar, it) })).sortedBy { it.bar },
    )
}
