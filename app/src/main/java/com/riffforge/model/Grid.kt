package com.riffforge.model

import kotlinx.serialization.Serializable
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/*
 * Live Loops. Tracks hold cells beside their regions, one for each scene, and a cell is launched instead of
 * having a place in the song. The engine knows nothing of this: what has been launched is written out as
 * regions ahead of the playhead by [performed], so it starts on the exact frame like anything else, and
 * recording a performance is a matter of keeping those regions; see [keep].
 */

/** A column of the grid. */
@Serializable data class Scene(val id: Long, val name: String)

/** Its [region] always starts at 0, and lasts as long as one time round. */
@Serializable data class Cell(val scene: Long, val region: Region, val loop: Boolean = true)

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
fun Project.putCell(trackId: Long, scene: Long, region: Region, loop: Boolean = true): Project {
    val t = track(trackId) ?: return this
    var next = nextId
    val cell = Cell(scene, region.reissued { next++ }.copy(start = 0.0), loop)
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
fun Project.deleteScene(id: Long) = if (scenes.size < 2) this else copy(scenes = scenes.filter { it.id != id }, tracks = tracks.map { t -> t.copy(cells = t.cells.filter { it.scene != id }) })
/** A copy to the right of it. */
fun Project.duplicateScene(id: Long): Project {
    if (scenes.size >= MaxScenes) return this
    val i = scenes.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return this
    val new = Scene(scenes.maxOf { it.id } + 1, "${scenes[i].name} copy")
    return tracks.fold(copy(scenes = scenes.take(i + 1) + new + scenes.drop(i + 1))) { p, t -> t.cell(id)?.let { p.putCell(t.id, new.id, it.region, it.loop) } ?: p }
}

// --- Performing ------------------------------------------------------------------------------------------

/** From [at] on, a track plays a [cell], given by its region's id, or its regions in the [song], or nothing. */
data class Turn(val at: Double, val number: Int, val cell: Long? = null, val song: Boolean = false)

/** What has been launched since playback began. Tracks that are not named play the song. */
data class Jam(val turns: Map<Long, List<Turn>> = emptyMap(), private val number: Int = 0) {
    fun now(track: Long, beat: Double) = turns[track]?.lastOrNull { it.at <= beat + Eps }
    fun next(track: Long, beat: Double) = turns[track]?.lastOrNull { it.at > beat + Eps }
    fun queue(track: Long, at: Double, cell: Long?, song: Boolean = false) =
        Jam(turns + (track to turns[track].orEmpty().filter { it.at < at - Eps } + Turn(at, number, cell, song)), number + 1)
    /** Takes back what has not started yet. */
    fun cancel(track: Long, beat: Double) = copy(turns = (turns + (track to turns[track].orEmpty().filter { it.at <= beat + Eps })).filterValues { it.isNotEmpty() })
    /** Playback has jumped: whatever plays or waits begins afresh. */
    fun restart(at: Double) = turns.entries.fold(Jam(number = number)) { j, (t, all) -> all.last().let { if (it.song) j else j.queue(t, at, it.cell) } }
}

/** Whether a cell is still going on [beat]. */
fun Turn.sounds(cell: Cell, beat: Double) = beat >= at - Eps && (cell.loop || beat < at + cell.region.length)

/** The project with its regions as they are heard: cells written out between [from] and [to] wherever they play. */
fun Project.performed(jam: Jam, from: Double, to: Double): Project = copy(loopOn = false, tracks = tracks.map { t ->
    val turns = jam.turns[t.id].orEmpty()
    if (turns.isEmpty()) t else t.copy(regions = written(t, turns, from, to, true))
})

/** Audio with Flex as the only take of a folder. However that is cut, what has been worked out for it still fits. */
internal fun Region.whole() = if (clip?.flex != null) copy(clip = null, takes = listOf(Take(0, "", 0.0, length, clip = clip)), comp = listOf(CompPart(0.0, 0))) else this

/** [whole] keeps cut audio with Flex whole underneath, so that what has been worked out for it still fits. */
private fun Project.written(t: Track, turns: List<Turn>, from: Double, to: Double, whole: Boolean): List<Region> {
    fun Region.ready() = if (whole) whole() else this
    val song = { a: Double, b: Double, turn: Int -> t.regions.mapIndexedNotNull { i, r -> r.ready().within(tempo, a, b) { written(turn, i) } } }
    return song(Double.NEGATIVE_INFINITY, turns[0].at, 0xFFFF) + turns.flatMapIndexed { i, turn ->
        val until = turns.getOrNull(i + 1)?.at ?: if (turn.song) Double.POSITIVE_INFINITY else to
        if (turn.song) return@flatMapIndexed song(turn.at, until, turn.number)
        val cell = t.cells.find { it.region.id == turn.cell } ?: return@flatMapIndexed emptyList()
        val r = cell.region.ready(); val length = max(MinNoteLength, r.length)
        val first = max(0, floor((from - turn.at) / length).toInt())
        val last = if (cell.loop) ceil((min(until, to) - turn.at) / length - Eps).toInt() - 1 else 0
        (first..last).mapNotNull { k ->
            r.copy(id = written(turn.number, k), start = turn.at + k * length, session = null, pattern = null, motion = null, takes = if (r.isAudio) r.takes else emptyList(), comp = if (r.isAudio) r.comp else emptyList())
                .within(tempo, Double.NEGATIVE_INFINITY, until) { 0 }
        }
    }
}

/** Puts what was performed between [from] and [to] into the song, in place of what the same tracks had there. */
fun Project.keep(jam: Jam, from: Double, to: Double): Project {
    var next = nextId
    val kept = tracks.map { t ->
        val turns = jam.turns[t.id].orEmpty()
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
