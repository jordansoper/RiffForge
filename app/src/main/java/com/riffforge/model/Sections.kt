package com.riffforge.model

import kotlin.math.abs
import kotlin.math.max

/*
 * Moving whole stretches of the song about, on every track at once and with the tempo, time signatures, markers,
 * chords and automation that belong to them. All of it is the song laid out again from a list of [Part]s.
 */

private const val Eps = 1e-6
private const val End = Int.MAX_VALUE

/** Bars [from] until [to], counted from 0. */
data class Section(val name: String, val from: Int, val to: Int)

/** The stretches between markers. The last goes on until the song ends. */
fun Project.sections(): List<Section> {
    val last = max(1, bars.bar(bars.up(end)))
    val starts = markers.sortedBy { it.beat }.map { bars.bar(it.beat + Eps) to it.name }.let { l -> if (l.isEmpty() || l[0].first == 0) l else listOf(0 to "Start") + l }
    return starts.mapIndexed { i, (bar, name) -> Section(name, bar, starts.getOrNull(i + 1)?.first ?: max(last, bar + 1)) }.filter { it.to > it.from }
}
val Project.lastBar get() = bars.bar(bars.up(end))

/** Bars [from] until [to] of the song as it was, or that many empty ones like those before them. */
private data class Part(val from: Int, val to: Int, val empty: Boolean = false)

fun Project.insertBars(at: Int, count: Int): Project = if (count < 1 || at < 0) this else laidOut(listOf(Part(0, at), Part(0, count, true), Part(at, End)))
fun Project.deleteBars(from: Int, to: Int): Project = if (to <= from || from < 0) this else laidOut(listOf(Part(0, from), Part(to, End)))
/** Puts a copy of bars [from] until [to] before bar [at], [times] over. */
fun Project.copyBars(from: Int, to: Int, at: Int, times: Int = 1): Project = if (to <= from || from < 0 || at < 0) this else laidOut(listOf(Part(0, at)) + List(times) { Part(from, to) } + Part(at, End))
/** Moves bars [from] until [to] to before what is now bar [at]. */
fun Project.moveBars(from: Int, to: Int, at: Int): Project = when {
    to <= from || from < 0 || at < 0 || at in from..to -> this
    at < from -> laidOut(listOf(Part(0, at), Part(from, to), Part(at, from), Part(to, End)))
    else -> laidOut(listOf(Part(0, from), Part(to, at), Part(from, to), Part(at, End)))
}

private fun Project.laidOut(wanted: List<Part>): Project {
    val parts = wanted.filter { it.to > it.from }.fold(emptyList<Part>()) { l, p -> val b = l.lastOrNull(); if (b != null && !b.empty && !p.empty && b.to == p.from) l.dropLast(1) + b.copy(to = p.to) else l + p }
    // Whatever goes across a place where the song is cut, is cut too.
    val seams = parts.filter { !it.empty }.flatMap { listOf(it.from, it.to) }.filter { it in 1 until End }.distinct().map(bars::barStart).sorted()
    val cut = seams.fold(this) { p, at -> p.tracks.flatMap { it.regions }.filter { it.start < at - Eps && it.end > at + Eps }.fold(p) { q, r ->
        // Too close to one of its ends to be cut, it loses that end instead.
        q.splitRegion(r.id, at).takeIf { it != q } ?: q.updateRegion(r.id) { x -> if (at - x.start < MinNoteLength) x.within(tempo, at, Double.MAX_VALUE) { x.id } ?: x else x.copy(length = at - x.start) }
    } }

    val tempos = ArrayList<TempoChange>(); val meters = ArrayList<MeterChange>(); val names = ArrayList<Marker>(); val harmony = ArrayList<ChordChange>()
    val regions = tracks.associate { it.id to ArrayList<Region>() }
    val lanes = channels.filter { c -> c.automation.any { it.points.isNotEmpty() } }.associate { c -> c.id to c.automation.map { ArrayList<AutomationPoint>() } }
    val placed = ArrayList<Triple<Double, Double, Double>>()  // from, to, and where that is now
    var next = cut.nextId; val used = HashSet<Long>()
    var bar = 0; var beat = 0.0

    for (p in parts) {
        if (p.empty) {
            bar += p.to; beat += p.to * (meters.lastOrNull()?.signature ?: timeSignature).barLength
            continue
        }
        val from = bars.barStart(p.from); val to = if (p.to == End) Double.MAX_VALUE else bars.barStart(p.to); val by = beat - from
        placed += Triple(from, to, beat)
        fun inside(b: Double) = b >= from - Eps && b < to - Eps

        // Past the end of the song there is nothing left to say it for.
        val idle = p.to == End && from >= bars.up(end) - Eps && (markers.map { it.beat } + chords.map { it.beat } + tempoChanges.map { it.beat }).none { it > from - Eps } && meterChanges.none { it.bar >= p.from }
        // What was in force where this begins has to be said again, unless it is in force already.
        tempo.bpm(from).let { if (!idle || tempos.isEmpty()) if (tempos.isEmpty() || tempos.last().bpm != it) tempos += TempoChange(beat, it) }
        tempoChanges.filter { inside(it.beat) && it.beat > from + Eps }.sortedBy { it.beat }.forEach { tempos += it.copy(beat = it.beat + by) }
        bars.signature(from).let { if (!idle || meters.isEmpty()) if (meters.isEmpty() || meters.last().signature != it) meters += MeterChange(bar, it) }
        meterChanges.filter { it.bar > p.from && it.bar < p.to }.sortedBy { it.bar }.forEach { meters += it.copy(bar = it.bar - p.from + bar) }
        markers.sortedBy { it.beat }.let { all ->
            val here = all.filter { inside(it.beat) }
            if (here.firstOrNull()?.let { abs(it.beat - from) < Eps } != true && !idle) all.lastOrNull { it.beat < from }?.let { m -> if (names.lastOrNull()?.name != m.name) names += Marker(beat, m.name) }
            here.forEach { names += it.copy(beat = it.beat + by) }
        }
        chords.sortedBy { it.beat }.let { all ->
            val here = all.filter { inside(it.beat) }
            if (here.firstOrNull()?.let { abs(it.beat - from) < Eps } != true && !idle) all.lastOrNull { it.beat < from }?.let { c -> if (harmony.lastOrNull()?.chord != c.chord) harmony += c.copy(beat = beat) }
            here.forEach { harmony += it.copy(beat = it.beat + by) }
        }

        for (t in cut.tracks) t.regions.filter { inside(it.start) }.forEach { r ->
            val moved = r.copy(start = max(0.0, r.start + by))
            regions.getValue(t.id) += if (used.add(r.id)) moved else moved.reissued { next++ }
        }
        for (c in channels) lanes[c.id]?.let { all -> c.automation.forEachIndexed { i, a ->
            if (a.points.isEmpty()) return@forEachIndexed
            val points = if (p.from == 0 && beat == 0.0) a.points.filter { it.beat < to - Eps } + if (a.points.any { it.beat > to - Eps }) listOf(AutomationPoint(to, a.points.valueAt(to - Eps))) else emptyList()
                else a.points.cut(from, to).map { it.copy(beat = it.beat + from) }
            points.forEach { all[i] += it.copy(beat = it.beat + by) }
        } }
        if (p.to == End) break
        bar += p.to - p.from; beat += to - from
    }

    fun Track.relaned() = lanes[id]?.let { all -> copy(automation = automation.mapIndexed { i, a -> if (a.points.isEmpty()) a else a.copy(points = all[i].tidied()) }) } ?: this
    // Where a range is now, or what is left of it. Null if that is nothing.
    fun now(start: Double, stop: Double): Pair<Double, Double>? {
        val a = placed.firstOrNull { start >= it.first - Eps && start < it.second - Eps }?.let { start - it.first + it.third } ?: placed.filter { it.first >= start }.minByOrNull { it.first }?.third
        val b = placed.firstOrNull { stop > it.first + Eps && stop <= it.second + Eps }?.let { stop - it.first + it.third } ?: placed.filter { it.second <= stop }.maxByOrNull { it.second }?.let { it.second - it.first + it.third }
        return if (a != null && b != null && b > a + Eps) a to b else null
    }
    val loop = now(loopStart, loopEnd); val punch = now(punchStart, punchEnd)
    return cut.copy(
        bpm = tempos[0].bpm, tempoChanges = tempos.drop(1), timeSignature = meters[0].signature, meterChanges = meters.drop(1), markers = names, chords = harmony,
        tracks = cut.tracks.map { it.copy(regions = regions.getValue(it.id)).relaned() }, buses = buses.map { it.relaned() }, master = master.relaned(), nextId = next,
        // The cycle goes along with what it was around. Without that it stays where it was and is turned off.
        loopOn = loopOn && loop != null, loopStart = loop?.first ?: loopStart, loopEnd = loop?.second ?: loopEnd,
        punchOn = punchOn && punch != null, punchStart = punch?.first ?: punchStart, punchEnd = punch?.second ?: punchEnd,
    )
}
