package com.riffforge.model

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.roundToInt

/*
 * What a session player hears of the track it follows: when it is struck, how hard, and after how long a silence.
 * Notes say so themselves. A recording is listened to once, and what was heard is kept with the session, so that
 * the same project always plays the same notes and nothing here has to wait for the engine.
 */

/** A hit in a recording, in seconds of its file. [quiet] is how long there was silence before it. */
@Serializable data class HeardHit(val at: Double, val force: Float, val quiet: Double = 0.0)

/** A hit of the track that is followed, on a [beat] of the song, with the beats of silence before it. */
internal class Attack(val beat: Double, val force: Float, val rest: Double)

/** Hits closer than this, in beats, are one strum. */
private const val OneStroke = 0.1

/** Every hit worth following in a whole file. */
fun Heard.attacks(): List<HeardHit> {
    val hits = struck(0.0, frames * PitchHop)
    val loud = hits.map { s -> (0..6).maxOf { level((s / PitchHop).toInt() + it) } }
    val top = loud.maxOrNull()?.takeIf { it > 0 } ?: return emptyList()
    return hits.mapIndexed { i, s ->
        val last = (s / PitchHop).toInt() - 3 // the hit itself has begun by then
        var k = last
        while (k >= 0 && level(k) < top * 0.05f) k--
        HeardHit((s * 1000).roundToInt() / 1000.0, (1 + log10(max(1e-3f, loud[i] / top)) / 2).coerceIn(0.1f, 1f), ((last - k) * PitchHop * 100).roundToInt() / 100.0)
    }
}

/** How much a note asks for a kick: hard, low and picked rather than slurred. */
private fun Note.weight(lowest: Int): Float {
    val picked = when { articulation.isSlur -> 0.5f; articulation == Articulation.Dead -> 0.6f; articulation == Articulation.Scrape -> 0.3f; else -> 1f }
    return 0.65f * velocity * picked + 0.25f * (1 - (pitch - lowest) / 12f).coerceIn(0f, 1f)
}

/** When a track is struck. From drums, only the kick counts. Null if there is no such track. */
internal fun Project.riffOf(id: Long, heard: Map<String, List<HeardHit>>): List<Attack>? = track(id)?.let { t ->
    class Raw(val at: Double, val end: Double, val force: Float, val quiet: Double?)
    val lowest = t.sounding.minOfOrNull { r -> r.notes.minOfOrNull { it.pitch } ?: 127 } ?: 0
    val raw = t.sounding.flatMap { r ->
        val p = r.piece()
        if (p != null) heard[p.clip.file].orEmpty().mapNotNull { s ->
            val beat = p.beat(tempo, s.at)
            // Cut just before a hit, a region still begins with it.
            if (beat < r.start - 0.05 || beat >= r.end - 0.01) null else max(r.start, beat).let { Raw(it, it, s.force, s.quiet * tempo.bpm(it) / 60) }
        } else r.notes.filter { !it.muted && it.start < r.length && (!t.instrument.isKit || it.pitch in 35..36) }
            .map { Raw(r.start + it.start, r.start + minOf(it.end, r.length), if (t.instrument.isKit) it.velocity else it.weight(lowest), null) }
    }.sortedBy { it.at }
    val out = ArrayList<Attack>(); var end = Double.NEGATIVE_INFINITY; var i = 0
    while (i < raw.size) {
        val first = raw[i]; var n = 0; var force = 0f; var last = end
        while (i < raw.size && raw[i].at - first.at <= OneStroke) { force = max(force, raw[i].force); last = max(last, raw[i].end); n++; i++ }
        out += Attack(first.at, (force + if (n > 1 && first.quiet == null) 0.1f else 0f).coerceIn(0.05f, 1f), first.quiet ?: (first.at - end))
        end = last
    }
    out
}

/** The recordings that a session follows, by file. */
private fun Project.recordings(s: Session): Set<String> = track(s.follow)?.sounding?.mapNotNullTo(LinkedHashSet()) { it.clip?.file }.orEmpty()

/** Recordings that a session player follows and nobody has listened to yet. */
fun Project.unheard(): Set<String> = tracks.flatMap { t -> t.material.mapNotNull { it.session } }.filter { it.follow != null }.flatMapTo(LinkedHashSet()) { s -> recordings(s) - s.heard.keys }

/** Tells the session players what was heard in the recordings they follow. The same project if that is nothing new. */
fun Project.withHeard(known: Map<String, List<HeardHit>>): Project {
    if (known.isEmpty() || unheard().none { it in known }) return this
    return copy(tracks = tracks.map { t ->
        if (t.material.none { it.session?.follow != null }) t else t.mapMaterial { r ->
            val s = r.session ?: return@mapMaterial r
            val files = recordings(s)
            if ((files - s.heard.keys).none { it in known }) r
            else r.copy(session = s.copy(heard = files.mapNotNull { f -> (s.heard[f] ?: known[f])?.let { f to it } }.toMap()))
        }
    })
}

/**
 * Has a drummer play along with a region, bar by bar: on the first kit with nothing there yet, or else on a new one.
 * Null if it cannot be followed, or there is no room for a track.
 */
fun Project.drumsFor(id: Long): Project? {
    val t = tracks.find { t -> t.regions.any { it.id == id } }?.takeIf { !it.instrument.isKit } ?: return null
    val r = t.regions.first { it.id == id }
    val start = bars.down(r.start); val end = bars.up(r.end)
    fun Track.free() = instrument.isKit && frozen == null && regions.none { it.start < end - 1e-6 && it.end > start + 1e-6 }
    val p = if (tracks.any { it.free() }) this else addTrack(Instrument.Drums).takeIf { it !== this } ?: return null
    val session = Session(Style.Metal, intensity = 0.75f, follow = t.id, backbeat = Backbeat.Normal)
    return p.updateTrack(p.tracks.first { it.free() }.id) { it.copy(regions = it.regions + Region(p.nextId, start, end - start, session = session)) }.copy(nextId = p.nextId + 1)
}

/** The hits that a drummer who plays along with [lock] of them, 0 to 1, takes from one bar: the heaviest first. */
internal fun List<Attack>.locked(lock: Float, start: Double, beat: Double, take: Int): Set<Attack> {
    if (lock >= 1f) return toSet()
    fun near(at: Double, grid: Double) = (at / grid).let { abs(it - it.roundToInt()) * grid < 0.06 }
    fun place(a: Attack) = (a.beat - start).let { if (abs(it) < 0.06) 0.5f else if (near(it, beat)) 0.25f else if (near(it, 0.5)) 0.1f else 0f }
    fun whim(a: Attack) = if (take == 0) 0f else kotlin.random.Random(take * 613L + ((a.beat - start) * 12).roundToInt()).nextFloat() * 0.3f
    return sortedByDescending { it.force + place(it) + whim(it) }.take((lock * size).roundToInt()).toSet()
}
