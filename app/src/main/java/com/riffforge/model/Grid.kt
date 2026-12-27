package com.riffforge.model

import kotlinx.serialization.Serializable
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.random.Random

/*
 * Live Loops. Tracks hold cells beside their regions, one for each scene, and a cell is launched instead of
 * having a place in the song. The engine knows nothing of this: what has been launched is written out as
 * regions ahead of the playhead by [performed], so it starts on the exact frame like anything else, and
 * recording a performance is a matter of keeping those regions; see [keep].
 */

/** A column of the grid. */
@Serializable data class Scene(val id: Long, val name: String)

/** Its [region] always starts at 0, and lasts as long as one time round. */
@Serializable data class Cell(val scene: Long, val region: Region, val loop: Boolean = true, val follow: Follow? = null)

/**
 * What a track plays by itself after a cell. Neighbours are the cells beside it on the same track, up to the first
 * empty place on either side. Names are saved in projects.
 */
enum class FollowAction(val label: String) {
    Again("The same again"), Next("The next one"), Previous("The one before"), First("The first of its neighbours"), Last("The last of its neighbours"),
    Any("Any of its neighbours"), Other("Any of the others"), Stop("Nothing"), Song("The song")
}

/** After [times] times round the track goes on with [first], or if [chance], in per cent, was against it, with [second]. */
@Serializable data class Follow(val times: Int = 1, val first: FollowAction = FollowAction.Next, val second: FollowAction = FollowAction.Again, val chance: Int = 100)

/** When a launched cell starts. Bars are counted from the start of the song. Names are saved in projects. */
enum class LaunchGrid(val label: String, val beats: Double, val bars: Int) {
    Eighth("1/8", 0.5, 0), Quarter("1/4", 1.0, 0), Half("1/2", 2.0, 0), Bar("1 bar", 0.0, 1), TwoBars("2 bars", 0.0, 2), FourBars("4 bars", 0.0, 4), EightBars("8 bars", 0.0, 8)
}

val DefaultScenes = (1L..4L).map { Scene(it, "Scene $it") }
const val MaxScenes = 32

private const val Eps = 1e-6
/** Regions made for playing have ids from here on, apart from those of the project and small enough for [pieces]. */
private const val Written = 1L shl 32
private fun written(turn: Int, pass: Int) = Written + (turn and 0xFFFF) * 65536L + (pass and 0xFFFF)

/** Regions, and what is in cells. */
val Track.material get() = if (cells.isEmpty()) regions else regions + cells.map { it.region }
fun Track.mapMaterial(f: (Region) -> Region) = copy(regions = regions.map(f), cells = if (cells.isEmpty()) cells else cells.map { c -> c.copy(region = f(c.region)) })
fun Track.cell(scene: Long) = cells.find { it.scene == scene }
fun Project.cellOf(regionId: Long?): Cell? = tracks.firstNotNullOfOrNull { t -> t.cells.find { it.region.id == regionId } }

/** The first moment from [beat] on at which a cell may start. */
fun Project.launchBeat(beat: Double): Double {
    val at = max(0.0, beat)
    if (grid.bars > 0) return bars.barStart(ceil(bars.bar(bars.up(at)) / grid.bars.toDouble() - Eps).toInt() * grid.bars)
    val bar = bars.down(at)
    return min(bar + ceil((at - bar) / grid.beats - Eps) * grid.beats, bars.barStart(bars.bar(at) + 1))
}

// --- Editing the grid -----------------------------------------------------------------------------------

fun Project.updateCell(regionId: Long, f: (Cell) -> Cell) = copy(tracks = tracks.map { t -> if (t.cells.none { it.region.id == regionId }) t else t.copy(cells = t.cells.map { if (it.region.id == regionId) f(it) else it }) })

/** Puts a copy of a region in a cell, replacing what is there. */
fun Project.putCell(trackId: Long, scene: Long, region: Region, loop: Boolean = true, follow: Follow? = null): Project {
    val t = track(trackId) ?: return this
    var next = nextId
    val cell = Cell(scene, region.reissued { next++ }.copy(start = 0.0), loop, follow)
    return updateTrack(t.id) { it.copy(cells = it.cells.filter { c -> c.scene != scene } + cell) }.copy(nextId = next)
}

/** Copies a region of the song to a cell. It is made to last whole bars, or it would drift from the others. */
fun Project.regionToCell(regionId: Long, trackId: Long, scene: Long): Project {
    val r = regionOf(regionId) ?: return this
    return putCell(trackId, scene, r.copy(length = wholeBars(r.length, r.start), muted = false))
}

/** Rounded up, but for the moment by which a recording overshoots the line. */
fun Project.wholeBars(length: Double, from: Double = 0.0) = bars.barLength(from).let { max(1.0, round(length / it + 0.4)) * it }

/** An empty cell of [bars] bars, of the kind the track makes. */
fun Project.newCell(trackId: Long, scene: Long, kind: RegionKind, bars: Int = 4): Project {
    val t = track(trackId) ?: return this
    return putCell(trackId, scene, Region(
        0, 0.0, bars * this.bars.barLength(0.0),
        session = if (kind == RegionKind.Player && t.instrument.player != null) Session() else null,
        pattern = if (kind == RegionKind.Pattern) t.newPattern() else null,
        motion = if (kind == RegionKind.Chords && t.instrument.playsChords) t.newMotion() else null,
    ))
}

fun Project.addScene(): Project = if (scenes.size >= MaxScenes) this else (scenes.maxOfOrNull { it.id } ?: 0L).let { copy(scenes = scenes + Scene(it + 1, "Scene ${it + 1}")) }
fun Project.deleteScene(id: Long) = if (scenes.size < 2) this else copy(scenes = scenes.filter { it.id != id }, tracks = tracks.map { t -> t.copy(cells = t.cells.filter { it.scene != id }) }).tidyMidi()
/** A copy to the right of it. */
fun Project.duplicateScene(id: Long): Project {
    if (scenes.size >= MaxScenes) return this
    val i = scenes.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return this
    val new = Scene(scenes.maxOf { it.id } + 1, "${scenes[i].name} copy")
    return tracks.fold(copy(scenes = scenes.take(i + 1) + new + scenes.drop(i + 1))) { p, t -> t.cell(id)?.let { p.putCell(t.id, new.id, it.region, it.loop, it.follow) } ?: p }
}

// --- Performing ------------------------------------------------------------------------------------------

/** From [at] on, a track plays a [cell], given by its region's id, or its regions in the [song], or nothing. [auto] if that follows from the cell before. */
data class Turn(val at: Double, val number: Int, val cell: Long? = null, val song: Boolean = false, val auto: Boolean = false)

/**
 * A cell that is heard before its recording is finished. [cell] has what there was of it a moment before its end,
 * and stands in until beat [until], from where the finished one is played.
 */
data class EarlyStart(val cell: Cell, val until: Double)

/** What has been launched since playback began. Tracks that are not named play the song. [luck] decides what is left to chance. */
data class Jam(val turns: Map<Long, List<Turn>> = emptyMap(), private val number: Int = 0, private val luck: Int = 0, val early: Map<Long, EarlyStart> = emptyMap()) {
    fun now(track: Long, beat: Double) = turns[track]?.lastOrNull { it.at <= beat + Eps }
    /** What was asked for and has not started yet. */
    fun next(track: Long, beat: Double) = turns[track]?.lastOrNull { !it.auto && it.at > beat + Eps }
    /** What starts within a bar or so, whether it was asked for or not. */
    fun coming(track: Long, beat: Double) = next(track, beat) ?: turns[track]?.firstOrNull { it.at > beat + Eps && it.at < beat + 4 }
    /** What a track has come to, or is about to. */
    fun current(track: Long, beat: Double) = next(track, beat) ?: now(track, beat)
    fun queue(track: Long, at: Double, cell: Long?, song: Boolean = false) =
        Jam(turns + (track to turns[track].orEmpty().filter { it.at < at - Eps } + Turn(at, number, cell, song)), number + 1, luck, early)
    /** Takes back what has not started yet. */
    fun cancel(track: Long, beat: Double) = copy(turns = (turns + (track to turns[track].orEmpty().filter { it.at <= beat + Eps })).filterValues { it.isNotEmpty() })
    /** The recording of a cell that began [early] is finished, and in the project as cell [id]. */
    fun finished(old: Long, id: Long, until: Double) = copy(
        turns = turns.mapValues { (_, l) -> l.map { if (it.cell == old) it.copy(cell = id) else it } },
        early = early - old + listOfNotNull(early[old]?.let { id to it.copy(until = until) }),
    )
    /** Playback has jumped from [now]: whatever plays or waits begins afresh. */
    fun restart(at: Double, now: Double = Double.MAX_VALUE) = turns.keys.fold(Jam(number = number, luck = luck)) { j, t -> current(t, now).let { if (it == null || it.song) j else j.queue(t, at, it.cell) } }

    /**
     * With what follows by itself in [p], as far as [to]. What has started by [now] stays as it is. The same luck
     * always gives the same, so this can be done again whenever a cell has changed. Cell [held] goes on until told otherwise.
     */
    fun followed(p: Project, now: Double, to: Double, held: Long? = null): Jam {
        var count = number
        return copy(turns = turns.mapValues { (id, old) ->
            val t = p.track(id) ?: return@mapValues old
            val all = old.filter { !it.auto || it.at <= now + Eps }
            val on = max(0, all.indexOfLast { it.at <= now + Eps })
            all.flatMapIndexed { i, turn -> if (i < on) listOf(turn) else t.chain(p, turn, now, min(to, all.getOrNull(i + 1)?.let { it.at - 2 * Eps } ?: to), held) }
        }.mapValues { (id, l) ->
            val had = turns.getValue(id).associateBy { it.at }
            l.map { t -> if (t.number >= 0) t else t.copy(number = had[t.at]?.takeIf { it.cell == t.cell && it.song == t.song && it.auto }?.number ?: count++) }
        }).copy(number = count)
    }
    private fun Track.chain(p: Project, from: Turn, now: Double, to: Double, held: Long?): List<Turn> {
        val all = arrayListOf(from)
        while (all.size < MaxChain) {
            val last = all.last()
            val c = cells.find { it.region.id == last.cell }?.takeIf { it.region.id != held } ?: break
            val f = c.follow ?: break
            val span = max(MinNoteLength, c.region.length) * if (c.loop) max(1, f.times) else 1
            // A cell that has just been made shorter goes on to the end of the round it is in.
            val at = last.at + max(1.0, floor((now - last.at) / span + Eps) + 1) * span
            if (at > to) break
            val dice = Random(luck * 31L + id * 1009 + (at * 960).toLong())
            val beside = neighbours(p.scenes, c); val i = beside.indexOf(c)
            val action = if (dice.nextInt(100) < f.chance) f.first else f.second
            val then = when (action) {
                FollowAction.Again -> c
                FollowAction.Next -> beside[(i + 1) % beside.size]
                FollowAction.Previous -> beside[(i + beside.size - 1) % beside.size]
                FollowAction.First -> beside.first()
                FollowAction.Last -> beside.last()
                FollowAction.Any -> beside.random(dice)
                FollowAction.Other -> (beside - c).ifEmpty { beside }.random(dice)
                FollowAction.Stop, FollowAction.Song -> null
            }
            all += Turn(at, -1, then?.region?.id, action == FollowAction.Song, true)
        }
        return all
    }
}
/** As many turns as are worked out ahead. */
private const val MaxChain = 1000

/** The cells next to one, and itself, up to the first gaps. */
fun Track.neighbours(scenes: List<Scene>, c: Cell): List<Cell> {
    val row = scenes.map { cell(it.id) }; val i = row.indexOf(c)
    if (i < 0) return listOf(c)
    return row.take(i).takeLastWhile { it != null }.filterNotNull() + row.drop(i).takeWhile { it != null }.filterNotNull()
}

/** Whether a cell is still going on [beat]. */
fun Turn.sounds(cell: Cell, beat: Double) = beat >= at - Eps && (cell.loop || beat < at + cell.region.length)

/** The project with its regions as they are heard: cells written out between [from] and [to] wherever they play. */
fun Project.performed(jam: Jam, from: Double, to: Double): Project = copy(loopOn = false, tracks = tracks.map { t ->
    val turns = jam.turns[t.id].orEmpty()
    if (turns.isEmpty()) t else t.copy(regions = written(t, turns, from, to, true, jam.early))
})

/** Audio with Flex as the only take of a folder. However that is cut, what has been worked out for it still fits. */
internal fun Region.whole() = if (clip?.flex != null) copy(clip = null, takes = listOf(Take(0, "", 0.0, length, clip = clip)), comp = listOf(CompPart(0.0, 0))) else this

/** [whole] keeps cut audio with Flex whole underneath, so that what has been worked out for it still fits. */
private fun Project.written(t: Track, turns: List<Turn>, from: Double, to: Double, whole: Boolean, early: Map<Long, EarlyStart> = emptyMap()): List<Region> {
    fun Region.ready() = if (whole) whole() else this
    val song = { a: Double, b: Double, turn: Int -> t.regions.mapIndexedNotNull { i, r -> r.ready().within(tempo, a, b) { written(turn, i) } } }
    return song(Double.NEGATIVE_INFINITY, turns[0].at, 0xFFFF) + turns.flatMapIndexed { i, turn ->
        val until = turns.getOrNull(i + 1)?.at ?: if (turn.song) Double.POSITIVE_INFINITY else to
        if (turn.song) return@flatMapIndexed song(turn.at, until, turn.number)
        val first = early[turn.cell]
        val cell = t.cells.find { it.region.id == turn.cell } ?: first?.cell ?: return@flatMapIndexed emptyList()
        val r = cell.region.ready(); val length = max(MinNoteLength, r.length)
        val begin = max(0, floor((from - turn.at) / length).toInt())
        val last = if (cell.loop) ceil((min(until, to) - turn.at) / length - Eps).toInt() - 1 else 0
        (begin..last).flatMap { k ->
            fun pass(x: Region, id: Long) = x.copy(id = id, start = turn.at + k * length, session = null, pattern = null, motion = null, takes = if (x.isAudio) x.takes else emptyList(), comp = if (x.isAudio) x.comp else emptyList())
            val all = pass(r, written(turn.number, k))
            if (first == null || all.start >= first.until - Eps) return@flatMap listOfNotNull(all.within(tempo, Double.NEGATIVE_INFINITY, until) { 0 })
            // One piece of what there was, then the rest of the finished one.
            listOfNotNull(
                pass(first.cell.region, all.id).within(tempo, Double.NEGATIVE_INFINITY, min(until, first.until)) { 0 },
                all.copy(id = written(turn.number, 0x8000 + k)).takeIf { first.until < min(until, all.end) - Eps }?.within(tempo, first.until, until) { all.id + 0x8000 },
            )
        }
    }
}

/** Puts what was performed between [from] and [to] into the song, in place of what the same tracks had there. */
fun Project.keep(jam: Jam, from: Double, to: Double): Project {
    var next = nextId
    val kept = tracks.map { t ->
        val turns = jam.turns[t.id].orEmpty().filter { it.at < to - Eps }
        val a = max(from, turns.firstOrNull()?.at ?: return@map t); val b = turns.last().let { if (it.song) min(to, it.at) else to }
        if (b < a + Eps) return@map t
        val known = HashSet<Long>()
        t.copy(regions = (
            t.regions.mapNotNull { it.within(tempo, Double.NEGATIVE_INFINITY, a) { Written } } +
                written(t, turns, a, b, false).mapNotNull { it.within(tempo, a, b) { Written } } +
                t.regions.mapNotNull { it.within(tempo, b, Double.POSITIVE_INFINITY) { Written } }
            ).map { if (it.id < Written && known.add(it.id)) it else it.reissued { next++ } })
    }
    return copy(tracks = kept, nextId = next)
}
