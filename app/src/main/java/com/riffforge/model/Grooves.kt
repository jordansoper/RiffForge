package com.riffforge.model

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.roundToInt

/** Names are saved: append only. */
enum class GrooveStyle(val label: String) {
    Rock("Rock"), Metal("Metal"), Punk("Punk"), Pop("Pop"), Funk("Funk"), HipHop("Hip-hop"), Electronic("Electronic"), Jazz("Jazz"), Blues("Blues"), Latin("Latin"), Reggae("Reggae"), Country("Country"),
}

/** A beat, or a fill that ends a bar. A beat is whole bars of its [meter]; a fill without one can end any bar it [fits], counted as it is. */
@Serializable
data class DrumLoop(val name: String, val style: GrooveStyle, val pattern: StepPattern, val meter: TimeSignature? = null, val fill: Boolean = false, val inThrees: Boolean = false) {
    /** In quarter notes. */
    val beats get() = pattern.length * pattern.rate
    /** Beats belong to one meter. Fills go by how the bar is counted: in threes, or in twos. */
    fun fits(m: TimeSignature): Boolean = if (meter != null) meter == m else fill && beats <= m.barLength + 1e-6 && (if (inThrees) m.denominator >= 8 else !m.compound)
}

/** Counted in threes, as 6/8 and 12/8 are. */
val TimeSignature.compound get() = denominator >= 8 && numerator > 3 && numerator % 3 == 0

/** What keeps time. Null pitch: as the beat has it. */
enum class Timekeeper(val label: String, val pitch: Int?) {
    Own("As written", null), Closed("Closed hat", 42), Open("Open hat", 46), Pedal("Pedal hat", 44), Ride("Ride", 51), Bell("Ride bell", 53), Crash("Crash", 49), China("China", 52), Rim("Rim", 37), Floor("Floor tom", 41)
}
private val Keepers = setOf(37, 41, 42, 44, 46, 49, 51, 52, 53, 57, 59)

enum class GrooveFeel(val label: String, val rate: Double) { Half("Half time", 2.0), Normal("Normal", 1.0), Double("Double time", 0.5) }

/** The same beat, its busiest cymbal moved to another piece. */
fun StepPattern.on(k: Timekeeper): StepPattern {
    val to = k.pitch ?: return this
    val from = rows.filter { it.pitch in Keepers }.maxByOrNull { it.steps.size }?.takeIf { it.pitch != to } ?: return this
    val there = rows.find { it.pitch == to }
    return copy(rows = (rows.filter { it !== from && it !== there } + StepRow(to, from.steps + there?.steps.orEmpty())).sortedByDescending { it.pitch })
}

/** Changes how hard every hit is, in proportion. */
fun StepPattern.louder(by: Float) = if (by == 1f) this else copy(rows = rows.map { r -> r.copy(steps = r.steps.mapValues { (_, s) -> s.copy(velocity = (s.velocity * by).coerceIn(0.05f, 1f)) }) })

/** Acoustic kits have no clap or cowbell: the nearest they have. */
fun StepPattern.on(kit: Instrument): StepPattern {
    val has = kit.pieces
    val rows = rows.groupBy { r -> if (r.pitch in has) r.pitch else if (r.pitch == 39) 38 else if (r.pitch == 56) 53 else 38 }
    return copy(rows = rows.map { (p, l) -> l.first().copy(pitch = p, steps = l.fold(emptyMap()) { a, r -> r.steps + a }) }.sortedByDescending { it.pitch })
}

// --- Putting them in the song ----------------------------------------------------------------------------

/** What a track plays from a bar on: [bars] of [beat], with [fill] at the end of every [every] bars (0: none). */
data class DrumRun(val beat: DrumLoop, val fill: DrumLoop?, val bars: Int, val every: Int, val crash: Boolean, val meter: TimeSignature) {
    /** Where each pattern goes, in quarter notes from the start. */
    fun pieces(): List<Triple<Double, Double, DrumLoop>> = buildList {
        val bar = meter.barLength
        val f = fill?.takeIf { every > 0 && it.fits(meter) }
        val group = if (f == null) bars else every
        var at = 0
        while (at < bars) {
            val n = minOf(group, bars - at); val from = at * bar; val to = (at + n) * bar
            val filled = f != null && n == group
            val cut = if (filled) to - f!!.beats else to
            if (cut - from > 1e-6) add(Triple(from, cut - from, if (crash) beat.copy(pattern = beat.pattern.copy(crash = 49)) else beat))
            if (filled) add(Triple(cut, to - cut, f!!))
            at += n
        }
    }
    val length get() = bars * meter.barLength
    /** The notes, to hear it before it is in a song. */
    fun hearing(): List<Note> = pieces().flatMap { (at, length, g) -> g.pattern.perform(length).filter { it.start < length - 1e-6 }.map { it.copy(start = it.start + at) } }.sortedBy { it.start }
}

/** Without what is between two moments of the song. What sticks out on either side carries on as it was, where it can. */
internal fun Track.cleared(tempo: TempoMap, from: Double, to: Double, new: () -> Long): Track = copy(regions = regions.flatMap { r ->
    val repeats = r.pattern?.let { p -> ((to - r.start) / (p.length * p.rate)).let { abs(it - it.roundToInt()) < 1e-6 } } ?: false
    if (r.end <= from + 1e-6 || r.start >= to - 1e-6) listOf(r)
    else listOfNotNull(
        if (r.motion != null || r.pattern != null) r.copy(length = from - r.start).takeIf { r.start < from - 1e-6 } else r.within(tempo, Double.NEGATIVE_INFINITY, from, new),
        if (r.end <= to + 1e-6) null else if (r.motion != null || repeats) r.copy(id = new(), start = to, length = r.end - to, pattern = r.pattern?.copy(crash = null)) else r.within(tempo, to, Double.MAX_VALUE, new),
    )
})

/** How many bars from [bar] on can be played in [meter]: up to where the song changes to another, if it is in it now. */
fun Project.barsIn(meter: TimeSignature, bar: Int, wanted: Int): Int =
    if (bars.signature(bars.barStart(bar)) != meter) wanted else (1 until wanted).firstOrNull { bars.signature(bars.barStart(bar + it)) != meter } ?: wanted

/** Has kits play [part] from [bar], in place of what they had there. A part in another meter brings it along, for as long as it lasts if the song goes on after it. */
fun Project.putDrums(trackIds: Collection<Long>, part: DrumRun, bar: Int): Project {
    val from = bars.barStart(bar)
    val before = bars.signature(from)
    var p = this
    if (before != part.meter) {
        val after = bars.signature(bars.barStart(bar + part.bars))
        val more = tracks.any { t -> t.regions.any { it.end > from + part.length + 1e-6 } } || meterChanges.any { it.bar > bar }
        val kept = meterChanges.filter { it.bar < bar || it.bar > bar + part.bars } + listOfNotNull(MeterChange(bar + part.bars, after).takeIf { more }, MeterChange(bar, part.meter).takeIf { bar > 0 })
        p = copy(timeSignature = if (bar == 0) part.meter else timeSignature, meterChanges = kept.sortedBy { it.bar })
    }
    return p.lay(trackIds, from, from + part.length, part.pieces().map { it.copy(first = it.first + from) })
}

/** Ends one bar with a fill. */
fun Project.putFill(trackIds: Collection<Long>, fill: DrumLoop, bar: Int): Project = bars.barStart(bar + 1).let { end -> lay(trackIds, end - fill.beats, end, listOf(Triple(end - fill.beats, fill.beats, fill))) }

private fun Project.lay(trackIds: Collection<Long>, from: Double, to: Double, pieces: List<Triple<Double, Double, DrumLoop>>): Project {
    var next = nextId
    val all = tracks.map { t ->
        if (t.id !in trackIds || !t.instrument.isKit) t
        else t.cleared(tempo, from, to) { next++ }.let { c -> c.copy(regions = (c.regions + pieces.map { (at, length, g) -> Region(next++, at, length, pattern = g.pattern.on(t.instrument), name = g.name) }).sortedBy { it.start }) }
    }
    return copy(tracks = all, nextId = next)
}

// --- The beats -------------------------------------------------------------------------------------------

private val Letters = mapOf(
    'k' to 36, 's' to 38, 'r' to 37, 'a' to 39, 'h' to 42, 'o' to 46, 'p' to 44, 'd' to 51, 'b' to 53, 'c' to 49, 'e' to 57, 'x' to 52, 'z' to 55,
    't' to 48, 'm' to 45, 'f' to 41, 'w' to 56,
)

/** Rows of steps, each a letter from [Letters], a space and its hits: 1 to 9 is how hard, a to i the same but struck twice. Anything else is a rest. */
private fun steps(rate: Double, swing: Double, human: Float, rows: Array<out String>) = StepPattern(rows.maxOf { it.length - 2 }, rate, swing, rows.map { r ->
    StepRow(Letters.getValue(r[0]), buildMap {
        r.drop(2).forEachIndexed { i, c -> val twice = c in 'a'..'i'; val v = if (twice) c - 'a' + 1 else if (c in '1'..'9') c - '0' else 0; if (v > 0) put(i, Step(0.1f + v * 0.1f, 0.9f, if (twice) 2 else 1)) }
    })
}.sortedByDescending { it.pitch }, human = human)

private const val T = 1.0 / 3
private const val S = 1.0 / 6

private class Book(val meter: TimeSignature) {
    val all = mutableListOf<DrumLoop>()
    fun beat(style: GrooveStyle, name: String, vararg rows: String, rate: Double = 0.25, swing: Double = 0.5, human: Float = if (style == GrooveStyle.Electronic) 0f else 0.3f) { all += DrumLoop(name, style, steps(rate, swing, human, rows), meter) }
}
private fun book(n: Int, d: Int, f: Book.() -> Unit) = Book(TimeSignature(n, d)).apply(f).all.toList()

val Beats: List<DrumLoop> = listOf(
    book(4, 4) {
        beat(GrooveStyle.Rock, "Basic rock", "h 8.6.8.6.8.6.8.6.", "s ....8.......8...", "k 8.......8.......")
        beat(GrooveStyle.Rock, "Pushed rock", "h 8.6.8.6.8.6.8.6.", "s ....8.......8...", "k 8.....7.8.7.....")
        beat(GrooveStyle.Rock, "Driving rock", "h 8.6.8.6.8.6.8.6.", "s ....9.......9...", "k 8.7.....8.7...7.")
        beat(GrooveStyle.Rock, "Four on the floor rock", "o 8.6.8.6.8.6.8.6.", "s ....9.......9...", "k 9...8...9...8...")
        beat(GrooveStyle.Rock, "Ride groove", "d 8.6.8.6.8.6.8.6.", "s ....8..2....8..2", "k 8.....7...7.....")
        beat(GrooveStyle.Rock, "Sixteenth hats", "h 8565856585658565", "s ....8.......8...", "k 8.....7.8.......")
        beat(GrooveStyle.Rock, "Ghost notes", "h 8.6.8.6.8.6.8.6.", "s ....8..2.2..8..2", "k 8..7......7.....")
        beat(GrooveStyle.Rock, "Open hat lift", "h 8.6.8.6.8.6.8...", "o ..............8.", "s ....8.......8...", "k 8......78.......")
        beat(GrooveStyle.Rock, "Half-time rock", "h 8.6.7.6.8.6.7.6.", "s ........9.......", "k 8.....7.....7...")
        beat(GrooveStyle.Rock, "Tom groove", "f 8.6.7.6.8.6.7.6.", "s ....9.......9...", "k 8.......8.7.....")
        beat(GrooveStyle.Rock, "Two-bar rock", "h 8.6.8.6.8.6.8.6.8.6.8.6.8.6.8.6.", "s ....8.......8.......8.......8...", "k 8.......8.7.....8..7..7.......7.")

        beat(GrooveStyle.Metal, "Double kick", "d 8...8...8...8...", "s ....9.......9...", "k 9898989898989898")
        beat(GrooveStyle.Metal, "Thrash", "h 8.7.8.7.8.7.8.7.", "s ..9...9...9...9.", "k 9...9...9...9...")
        beat(GrooveStyle.Metal, "Gallop", "h 8...8...8...8...", "s ....9.......9...", "k 9.889.889.889.88")
        beat(GrooveStyle.Metal, "Groove metal", "x 8...8...8...8...", "s ....9.......9...", "k 9..9..9...99..9.")
        beat(GrooveStyle.Metal, "Traditional blast", "d 8.8.8.8.8.8.8.8.", "s .8.8.8.8.8.8.8.8", "k 9.9.9.9.9.9.9.9.")
        beat(GrooveStyle.Metal, "Hammer blast", "d 8.8.8.8.8.8.8.8.", "s 8.8.8.8.8.8.8.8.", "k 9.9.9.9.9.9.9.9.")
        beat(GrooveStyle.Metal, "Double kick blast", "d 8.8.8.8.8.8.8.8.", "s 8.8.8.8.8.8.8.8.", "k 9898989898989898")
        beat(GrooveStyle.Metal, "Breakdown", "x 9...8...8...8...", "s ........9.......", "k 9..9..9....9..9.")
        beat(GrooveStyle.Metal, "Syncopated breakdown", "x 9...8...8...8...9...8...8...8...", "s ........9...............9.......", "k 99.9..99...9..9.9..99.9...99.9..")
        beat(GrooveStyle.Metal, "Triplet double kick", "d 8..8..8..8..", "s ...9.....9..", "k 989898989898", rate = T)
        beat(GrooveStyle.Metal, "Half-time heavy", "o 9...8...9...8...", "s ........9.......", "k 9.....9....9..9.")

        beat(GrooveStyle.Punk, "Punk", "h 8.8.8.8.8.8.8.8.", "s ....9.......9...", "k 9.....9.9.......")
        beat(GrooveStyle.Punk, "D-beat", "o 8...8...8...8...", "s ....9.......9...", "k 9.....9...9.....")
        beat(GrooveStyle.Punk, "Skate punk", "d 8.7.8.7.8.7.8.7.", "s ..9...9...9...9.", "k 9..99...9..99...")
        beat(GrooveStyle.Punk, "Floor tom punk", "f 8.8.8.8.8.8.8.8.", "s ....9.......9...", "k 9.......9.9.....")

        beat(GrooveStyle.Pop, "Pop", "h 7.5.7.5.7.5.7.5.", "s ....7.......7...", "k 8.......8..7....")
        beat(GrooveStyle.Pop, "Pop sixteenths", "h 7455745574557455", "s ....8.......8...", "k 8..7..7.8.......")
        beat(GrooveStyle.Pop, "Disco", "h 7...7...7...7...", "o ..8...8...8...8.", "s ....8.......8...", "k 9...9...9...9...")
        beat(GrooveStyle.Pop, "Clap pop", "h ..7...7...7...7.", "a ....8.......8...", "k 8.....7.8.......")
        beat(GrooveStyle.Pop, "Ballad", "h 6.4.5.4.6.4.5.4.", "r ....7.......7...", "k 7.........6.....")

        beat(GrooveStyle.Funk, "Funk", "h 8.6.8.6.8.6.8.6.", "s ....9..3.3..9..3", "k 8.7.......7..7..")
        beat(GrooveStyle.Funk, "Sixteenth funk", "h 8565856585658565", "s ....9..2.2.2.9.2", "k 8..7..7...7.....")
        beat(GrooveStyle.Funk, "Linear funk", "h .77..7.7..7..7.7", "s ....9....3..9...", "k 8..8..8.7..8..8.")
        beat(GrooveStyle.Funk, "Open hat funk", "h 8.6.8.6.8.6.8...", "o ......7.......8.", "s ....9..3....9..3", "k 8..7....7.7.....")
        beat(GrooveStyle.Funk, "Late backbeat", "h 8.6.8.6.8.6.8.6.", "s ....9..3.3...9..", "k 8.8.......8.....")

        beat(GrooveStyle.HipHop, "Boom bap", "h 7.5.7.5.7.5.7.5.", "s ....9.......9...", "k 9......7..8.....", swing = 0.58)
        beat(GrooveStyle.HipHop, "Laid back", "h 7.5.7.5.7.5.7.5.", "s ....8.......8..2", "k 8..7...7.8......", swing = 0.62)
        beat(GrooveStyle.HipHop, "Trap", "h 7.6.7.6.7.fg7.6.", "a ........9.......", "k 9......8..8.....", human = 0f)
        beat(GrooveStyle.HipHop, "Trap rolls", "h 7.6.fff.7.6.7.gg7.6.7.f.7.6.gggg", "a ........9...............9.......", "k 9.....8.....8...9..8......8.....", human = 0f)

        beat(GrooveStyle.Electronic, "House", "o ..8...8...8...8.", "a ....8.......8...", "k 9...9...9...9...")
        beat(GrooveStyle.Electronic, "Techno", "h 5.8.5.8.5.8.5.8.", "r ...6..6....6....", "k 9...9...9...9...")
        beat(GrooveStyle.Electronic, "Electro", "h 7.6.7.6.7.6.7.6.", "s ....9.......9...", "k 9.....8...8.....")
        beat(GrooveStyle.Electronic, "Drum and bass", "h 8.6.8.6.8.6.8.6.", "s ....9.......9...", "k 9.........9.....")
        beat(GrooveStyle.Electronic, "Breakbeat", "h 8.6.8.6.8.6.8.6.", "s ....9..5.5..9..5", "k 9.9.......89....")
        beat(GrooveStyle.Electronic, "Two-step garage", "h ..7..6.7..7..67.", "s ....8.......8...", "k 9.........8.....", swing = 0.58)

        beat(GrooveStyle.Jazz, "Swing", "d 8..8.68..8.6", "p ...7.....7..", "k 2..2..2..2..", rate = T)
        beat(GrooveStyle.Jazz, "Swing with comping", "d 8..8.68..8.68..8.68..8.6", "p ...7.....7.....7.....7..", "s .....3.........3..4.....", "k ........4...........5...", rate = T)
        beat(GrooveStyle.Jazz, "Two feel", "d 7.....7..7.5", "p ...6.....6..", "k 5.....5.....", rate = T)
        beat(GrooveStyle.Blues, "Shuffle", "h 8.68.68.68.6", "s ...8.....8..", "k 8.....8.....", rate = T)
        beat(GrooveStyle.Blues, "Texas shuffle", "d 8.68.68.68.6", "s 2.28.22.28.2", "k 8..7..8..7..", rate = T)
        beat(GrooveStyle.Blues, "Half-time shuffle", "h 8.68.68.68.6", "s .2..2.9..2..", "k 8....7..7...", rate = T)

        beat(GrooveStyle.Latin, "Bossa nova", "d 6.5.6.5.6.5.6.5.", "r 7..7..7...7..7..", "p ....5.......5...", "k 7..67..67..67..6")
        beat(GrooveStyle.Latin, "Samba", "d 7.577.577.577.57", "r 6..6..6..6..6.6.", "p ....6.......6...", "k 6..67..66..67..6")
        beat(GrooveStyle.Latin, "Cha-cha", "w 8...6...7...6...", "r ....7...........", "t ............6.6.", "k 7.....6.7.......")
        beat(GrooveStyle.Latin, "Reggaeton", "h 6.6.6.6.6.6.6.6.", "s ...8..8....8..8.", "k 9...9...9...9...")
        beat(GrooveStyle.Latin, "Son clave", "r 8..8..8...8.8...", "h 6.5.6.5.6.5.6.5.", "k 7.....6.7.....6.")
        beat(GrooveStyle.Reggae, "One drop", "h 7.5.7.5.7.5.7.5.", "r ........8.......", "k ........8.......", swing = 0.56)
        beat(GrooveStyle.Reggae, "Steppers", "h 7.5.7.5.7.5.7.5.", "r ........8.......", "k 8...8...8...8...", swing = 0.56)
        beat(GrooveStyle.Reggae, "Ska", "h ..8...8...8...8.", "s ....8.......8...", "k 8.......8.......")
        beat(GrooveStyle.Country, "Train beat", "s 4484448444844484", "k 8...7...8...7...", "p ..6...6...6...6.")
        beat(GrooveStyle.Country, "Two-step", "h ..7...7...7...7.", "r ....7.......7...", "k 8.......8.......")
    },
    book(3, 4) {
        beat(GrooveStyle.Rock, "Rock in three", "h 8.6.8.6.8.6.", "s ....8.......", "k 8.......7...")
        beat(GrooveStyle.Rock, "Two-bar three", "h 8.6.8.6.8.6.8.6.8.6.8.6.", "s ........8...........8...", "k 8.....7.....8..7........")
        beat(GrooveStyle.Metal, "Metal in three", "x 8...8...8...", "s ........9...", "k 989898989898")
        beat(GrooveStyle.Metal, "Half-time heavy in three", "o 9...8...8...9...8...8...", "s ............9...........", "k 9..9..9.......9..9..9.9.")
        beat(GrooveStyle.Pop, "Waltz", "h ....6...6...", "r ....6...6...", "k 8...........")
        beat(GrooveStyle.Funk, "Funk in three", "h 8.6.8.6.8.6.", "s ....9..3.3.3", "k 8..7....7...")
        beat(GrooveStyle.Jazz, "Jazz waltz", "d 8..8.68..", "p ...7.....", "k 5....4...", rate = T)
        beat(GrooveStyle.Country, "Country waltz", "h 7.5.7.5.7.5.", "r ....7...7...", "k 8...........")
    },
    book(6, 8) {
        beat(GrooveStyle.Rock, "Slow six", "h 8.6.6.8.6.6.", "s ......8.....", "k 8...........")
        beat(GrooveStyle.Rock, "Rock in six", "d 8.6.6.8.6.6.", "s ......9....2", "k 8...7...7...")
        beat(GrooveStyle.Pop, "Six-eight ballad", "h 6.4.4.6.4.4.", "r ......7.....", "k 7.........5.")
        beat(GrooveStyle.Metal, "Double kick in six", "d 8.....8.....", "s ......9.....", "k 989898989898")
        beat(GrooveStyle.Metal, "Gallop in six", "x 8.....8.....", "s ......9.....", "k 9.889.9.889.")
        beat(GrooveStyle.Punk, "Punk jig", "o 8...8.8...8.", "s ....9.....9.", "k 9.....9.....")
        beat(GrooveStyle.Latin, "Six-eight bell", "b 8...8...8.8...8...8...8.", "s ............6.....6.....", "k 7.....7.....7.....7.....")
    },
    book(12, 8) {
        beat(GrooveStyle.Blues, "Slow blues", "h 8.6.6.8.6.6.8.6.6.8.6.6.", "s ......8...........8.....", "k 8.........7.8...........")
        beat(GrooveStyle.Blues, "Gospel twelve", "d 8.6.6.8.6.6.8.6.6.8.6.6.", "s ......8....2..2...8....2", "k 8.......7.7.8.......7...")
        beat(GrooveStyle.Pop, "Twelve-eight ballad", "h 6.4.4.6.4.4.6.4.4.6.4.4.", "r ......7...........7.....", "k 7...........7.......6...")
        beat(GrooveStyle.Rock, "Stadium twelve", "o 8.....8.....8.....8.....", "s ......9...........9.....", "k 9.......9.9.9.......9...")
        beat(GrooveStyle.Metal, "Double kick twelve", "x 8.....8.....8.....8.....", "s ......9...........9.....", "k 989898989898989898989898")
        beat(GrooveStyle.Metal, "Doom twelve", "c 8.....7.....7.....7.....", "s ............9...........", "k 9...9.......9.....9.9.9.")
        beat(GrooveStyle.Latin, "Afro twelve", "b 8...8...8.8...8...8...8.", "p ......6.....6.....6.....", "f ........5.5.......5.5...", "k 7...........7...........")
    },
    book(5, 4) {
        beat(GrooveStyle.Rock, "Five, three and two", "h 8.6.8.6.8.6.8.6.8.6.", "s ....8...........8...", "k 8.......7...8.......")
        beat(GrooveStyle.Rock, "Half-time five", "d 8...7...8...7...7...", "s ........9...........", "k 8.....7.....7...7.7.")
        beat(GrooveStyle.Metal, "Metal five", "x 8...8...8...8...8...", "s ....9.......9.......", "k 9..99..99..9..9.9.9.")
        beat(GrooveStyle.Metal, "Double kick five", "d 8...8...8...8...8...", "s ........9.......9...", "k 98989898989898989898")
        beat(GrooveStyle.Funk, "Funk five", "h 8.6.8.6.8.6.8.6.8.6.", "s ....9..3.3..9..3..3.", "k 8.7.......7.....7...")
        beat(GrooveStyle.Jazz, "Jazz five", "d 8..8.68..8.68..", "p ...7.....7.....", "s .....3........4", "k 6....5...6.....", rate = T)
        beat(GrooveStyle.Electronic, "Electronic five", "h ..7...7...7...7...7.", "a ....8...........8...", "k 9.......9...9.......")
    },
    book(7, 8) {
        beat(GrooveStyle.Rock, "Seven, two two three", "h 8.6.8.6.8.6.6.", "s ....8.....8...", "k 8.......8.....")
        beat(GrooveStyle.Rock, "Seven, three two two", "d 8.6.6.8.6.8.6.", "s ......8...8...", "k 8...7...7.....")
        beat(GrooveStyle.Rock, "Two-bar seven", "h 8.6.8.6.8.6.8.6.8.6.8.6.8.6.", "s ....8.......8.......8.......", "k 8.......8.......7.......8.7.")
        beat(GrooveStyle.Metal, "Metal seven", "x 8...8...8.....", "s ....9.....9...", "k 9.889.889.8898")
        beat(GrooveStyle.Metal, "Double kick seven", "d 8.8.8.8.8.8.8.", "s ....9.....9...", "k 98989898989898")
        beat(GrooveStyle.Metal, "Half-time heavy seven", "o 9...8...9.....9...8...9.....", "s ..............9.............", "k 9..9..9...9.....9..9..9.9.99")
        beat(GrooveStyle.Funk, "Funk seven", "h 8.6.8.6.8.6.8.", "s ....9..3.39..3", "k 8.7.....7.....")
        beat(GrooveStyle.Electronic, "Electronic seven", "h ..7...7...7.7.", "a ....8.....8...", "k 9.......9.....")
    },
    book(9, 8) {
        beat(GrooveStyle.Rock, "Nine in threes", "h 8.6.6.8.6.6.8.6.6.", "s ......8.....7.....", "k 8.........7.......")
        beat(GrooveStyle.Rock, "Nine, two two two three", "d 8.6.8.6.8.6.8.6.6.", "s ....8.......8.....", "k 8.......8.....7...")
        beat(GrooveStyle.Metal, "Metal nine", "x 8.....8.....8.....", "s ......9.....9.....", "k 9.889.9.889.989898")
        beat(GrooveStyle.Blues, "Slow nine", "d 7.5.5.7.5.5.7.5.5.", "r ......7.....7.....", "k 8...........6.....")
    },
    book(2, 4) {
        beat(GrooveStyle.Country, "Polka", "h ..7...7.", "s ..7...7.", "k 8...8...")
        beat(GrooveStyle.Rock, "March", "s 8.558.55", "k 8...7...", "p ..5...5.")
        beat(GrooveStyle.Latin, "Baião", "h 7.5.7.5.", "r ..6...6.", "k 8..8..6.")
        beat(GrooveStyle.Metal, "Blast in two", "d 8.8.8.8.", "s .8.8.8.8", "k 9.9.9.9.")
    },
    book(5, 8) {
        beat(GrooveStyle.Rock, "Quick five, three and two", "h 8.6.6.8.6.", "s ......8...", "k 8...7.....")
        beat(GrooveStyle.Rock, "Quick five, two and three", "d 8.6.8.6.6.", "s ....8.....", "k 8.......7.")
        beat(GrooveStyle.Metal, "Metal quick five", "x 8.....8...", "s ......9...", "k 9.889.9.88")
    },
    book(11, 8) {
        beat(GrooveStyle.Rock, "Eleven", "h 8.6.8.6.8.6.8.6.8.6.6.", "s ....8.......8.....7...", "k 8.......8.......8.....")
        beat(GrooveStyle.Metal, "Metal eleven", "x 8.....8.....8.....8...", "s ......9...........9...", "k 9.889.9.889.9.889.9.99")
        beat(GrooveStyle.Funk, "Funk eleven", "h 8.6.8.6.8.6.8.6.8.6.8.", "s ....9..3.3..9..3..9...", "k 8.7.......7...7.......")
    },
    book(13, 8) {
        beat(GrooveStyle.Rock, "Thirteen", "h 8.6.8.6.8.6.8.6.8.6.8.6.6.", "s ....8.......8.........8...", "k 8.......8.......8.....7...")
        beat(GrooveStyle.Metal, "Metal thirteen", "x 8.....8.....8.....8...8...", "s ......9...........9.......", "k 9.889.9.889.9.889.9.889.88")
    },
    book(6, 4) {
        beat(GrooveStyle.Rock, "Long six", "h 8.6.8.6.8.6.8.6.8.6.8.6.", "s ....8.......8.......8...", "k 8.......8.....7.8.......")
        beat(GrooveStyle.Metal, "Half-time heavy six", "o 9...8...8...8...8...8...", "s ............9...........", "k 9..9..9...99....9..9..9.")
        beat(GrooveStyle.Electronic, "Electronic six", "h ..7...7...7...7...7...7.", "a ....8.......8.......8...", "k 9.....8.9.....8.9.......")
    },
).flatten()

private val filled = mutableListOf<DrumLoop>()
private fun fill(style: GrooveStyle, name: String, vararg rows: String, rate: Double = 0.25, swing: Double = 0.5, meter: TimeSignature? = null, threes: Boolean = false) { filled += DrumLoop(name, style, steps(rate, swing, if (style == GrooveStyle.Electronic) 0f else 0.3f, rows), meter, fill = true, inThrees = threes) }
private fun three(style: GrooveStyle, name: String, vararg rows: String) = fill(style, name, *rows, threes = true)

/** From one beat to a whole bar. */
val Fills: List<DrumLoop> = run {
    // One beat.
    fill(GrooveStyle.Rock, "Snare pickup", "s 6789")
    fill(GrooveStyle.Rock, "Snare and floor", "s 8.8.", "f .8.8")
    fill(GrooveStyle.Pop, "Two hits", "s 8.8.", "k 8...")
    fill(GrooveStyle.Metal, "Kick burst", "k 9999", "s 9...")
    fill(GrooveStyle.Funk, "Open hat stop", "o 8...", "k 8..8", "s ..8.")
    fill(GrooveStyle.HipHop, "Snare roll", "s efgh")
    // Two beats.
    fill(GrooveStyle.Rock, "Snare to toms", "s 88......", "t ..88....", "m ....88..", "f ......88", "k 8...8...")
    fill(GrooveStyle.Rock, "Eighths down", "s 8.......", "t ..8.....", "m ....8...", "f ......8.", "k 8...8...")
    fill(GrooveStyle.Rock, "Snare build", "s 45566789", "k 7...7...")
    fill(GrooveStyle.Metal, "Hands and feet", "s 99......", "t ....99..", "k ..99..99")
    fill(GrooveStyle.Metal, "Gravity roll", "s hhhhhhhh", "k 9...9...")
    fill(GrooveStyle.Punk, "Fast snare", "s 98889888", "k 9...9...")
    fill(GrooveStyle.Pop, "Tom answer", "s 8..8....", "f ....8.8.", "k 8...8...")
    fill(GrooveStyle.Funk, "Ghosted fill", "s 8.2822.8", "k .8....8.", "h 6...6...")
    fill(GrooveStyle.Electronic, "Clap build", "a 8.8.8888", "k 9...9...")
    fill(GrooveStyle.Jazz, "Triplet snare", "s 748657", "p ...7..", rate = T)
    fill(GrooveStyle.Blues, "Triplet toms", "s 88....", "t ..88..", "f ....88", "k 8..8..", rate = T)
    fill(GrooveStyle.Latin, "Timbale break", "t 8..8..8.", "s ..6..6.8", "k 7...7...")
    fill(GrooveStyle.Reggae, "Rim and roll", "r 8..8....", "t ....88..", "f ......8.", "k 7.......")
    fill(GrooveStyle.Country, "Train stop", "s 44848.8.", "k 8...8...")
    // Three beats.
    fill(GrooveStyle.Rock, "Three-beat toms", "s 8888........", "t ....8888....", "f ........8888", "k 8...8...8...")
    fill(GrooveStyle.Metal, "Three-beat herta", "s h8.h8.h8.h8.", "k ..9..9..9..9")
    fill(GrooveStyle.Jazz, "Waltz triplets", "s 7.57.5...", "t ......6.5", "p ...7.....", "k 5.....5..", rate = T)
    // Four beats.
    fill(GrooveStyle.Rock, "Down the toms", "s 8888............", "t ....8888........", "m ........8888....", "f ............8888", "k 8...8...8...8...")
    fill(GrooveStyle.Rock, "Big snare build", "s 3344455566778899", "k 7...7...7...7...")
    fill(GrooveStyle.Rock, "Flammed quarters", "s 9...9...9...9.9.", "f 9...9...9...9.9.", "k ..8...8...8.....")
    fill(GrooveStyle.Rock, "Syncopated toms", "s 8..8............", "t ......8..8......", "f ............8.88", "k 8..8..8..8..8...")
    fill(GrooveStyle.Metal, "Linear sixteenths", "s 99......99......", "t ....99..........", "f ............99..", "k ..99..99..99..99")
    fill(GrooveStyle.Metal, "Sextuplets", "s 989898..................", "t ......989898............", "m ............989898......", "f ..................989898", "k 9.....9.....9.....9.....", rate = S)
    fill(GrooveStyle.Metal, "Kick roll and accents", "c 9.....9.....9...", "s ...9.....9....9.", "k 9999999999999999")
    fill(GrooveStyle.Metal, "Stop and go", "x 9.....9.........", "s ............9999", "k 9.....9.........")
    fill(GrooveStyle.Punk, "Snare then floor", "s 98889888........", "f ........98889888", "k 9...9...9...9...")
    fill(GrooveStyle.Pop, "Space fill", "s ....8.......8.8.", "f ..........8.....", "k 8.......8.......")
    fill(GrooveStyle.Funk, "Linear funk fill", "s 8..2..8..2..8.2.", "h .6..6..6..6..6..", "k ..8..8..8..8...8")
    fill(GrooveStyle.HipHop, "Drop out", "k 9..............8", "s ............8.8.")
    fill(GrooveStyle.Electronic, "Snare riser", "s 5...5...6.6.7788", "k 9...9...9...9...")
    fill(GrooveStyle.Jazz, "Triplets round the kit", "s 7.58.5......", "t ......7.5...", "f .........7.8", "p ...7.....7..", "k 5.....5.....", rate = T)
    fill(GrooveStyle.Blues, "Shuffle fill", "s 8.88.8......", "t ......8.8...", "f .........8.8", "k 8..8..8..8..", rate = T)
    fill(GrooveStyle.Latin, "Samba break", "s 7.774.774.774.77", "t ....7...7.......", "k 7..77..77..77..7")
    // For bars counted in threes: three, six and twelve eighths.
    three(GrooveStyle.Rock, "Three eighths of snare", "s 8.8.88", "k 8.....")
    three(GrooveStyle.Rock, "Three down", "s 8.....", "t ..8...", "f ....8.", "k 8.....")
    three(GrooveStyle.Metal, "Three on the kick", "s 9.....", "k 999999")
    three(GrooveStyle.Rock, "Six down the toms", "s 8888........", "t ....8888....", "f ........8888", "k 8.....8.....")
    three(GrooveStyle.Blues, "Six-eight roll", "s 8.6.688.6688", "k 8.....8.....")
    three(GrooveStyle.Pop, "Six easy", "s 7.....7...7.", "f ..6.6.......", "k 7.....7.....")
    three(GrooveStyle.Metal, "Six hands and feet", "s 99..........", "t ....99......", "f ........99..", "k ..99..99..99")
    three(GrooveStyle.Rock, "Twelve round the kit", "s 888888..................", "t ......888888............", "m ............888888......", "f ..................888888", "k 8.....8.....8.....8.....")
    three(GrooveStyle.Blues, "Twelve build", "s 4.4.4.5.5.5.6.6.6.777888", "k 7.....7.....7.....7.....")
    three(GrooveStyle.Rock, "Nine round the kit", "s 888888............", "t ......888888......", "f ............888888", "k 8.....8.....8.....")
    // Whole bars of odd ones.
    fill(GrooveStyle.Rock, "Quick five round the kit", "s 8888......", "t ....88....", "f ......8888", "k 8.....8...", meter = TimeSignature(5, 8))
    fill(GrooveStyle.Rock, "Seven round the kit", "s 8888..........", "t ....8888......", "f ........888888", "k 8...8...8.....", meter = TimeSignature(7, 8))
    fill(GrooveStyle.Metal, "Seven hands and feet", "s 99......99....", "t ....99........", "f ............99", "k ..99..99..99..", meter = TimeSignature(7, 8))
    fill(GrooveStyle.Rock, "Five round the kit", "s 88888888............", "t ........8888........", "m ............8888....", "f ................8888", "k 8...8...8...8...8...", meter = TimeSignature(5, 4))
    filled.toList()
}

/** The beats for a meter. There is always one: a plain one is made for a meter that has none. */
fun beatsFor(m: TimeSignature): List<DrumLoop> = Beats.filter { it.meter == m }.ifEmpty { listOf(plainBeat(m)) }
fun fillsFor(m: TimeSignature): List<DrumLoop> = Fills.filter { it.fits(m) }

/** Hats on every beat, and kick and snare in turn on every other. */
private fun plainBeat(m: TimeSignature): DrumLoop {
    val eighths = m.denominator >= 8
    val rate = if (eighths) m.beatLength else m.beatLength / 2
    val steps = if (eighths) m.numerator else m.numerator * 2
    val turns = (0 until steps).filter { it % 2 == 0 && (it < steps - 1 || steps == 1) }
    return DrumLoop("Plain $m", GrooveStyle.Rock, StepPattern(steps, rate, rows = listOf(
        StepRow(42, (0 until steps).associateWith { Step(if (it % 2 == 0) 0.85f else 0.65f) }),
        StepRow(38, turns.filterIndexed { i, _ -> i % 2 == 1 }.associateWith { Step(0.9f) }),
        StepRow(36, turns.filterIndexed { i, _ -> i % 2 == 0 }.associateWith { Step(0.9f) }),
    ), human = 0.3f), m)
}
