package com.riffforge.model

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random

/** Who can play an instrument by themselves. */
enum class Player(val label: String) { Drummer("Drummer"), Bassist("Bass Player"), Keyboardist("Keyboard Player") }

val Instrument.player get() = when (this) {
    Instrument.Drums, Instrument.JazzKit, Instrument.DrumMachine, Instrument.StudioKit -> Player.Drummer
    Instrument.Bass, Instrument.UprightBass, Instrument.SynthBass -> Player.Bassist
    Instrument.Piano, Instrument.UprightPiano, Instrument.ElectricPiano, Instrument.PipeOrgan, Instrument.DrawbarOrgan, Instrument.Lead, Instrument.Pad,
    Instrument.Pluck, Instrument.Synth, Instrument.Harp, Instrument.Marimba, Instrument.Strings, Instrument.Pizzicato,
    Instrument.Harpsichord, Instrument.Accordion, Instrument.ChoirAah, Instrument.ChoirOoh, Instrument.Kalimba, Instrument.Handpan, Instrument.SteelDrum, Instrument.Plugin -> Player.Keyboardist
    else -> null
}

/** The names below are saved in projects: append, never rename. [grid] is the note that swings, in beats. */
enum class Style(val label: String, val grid: Double = 0.5, val swing: Float = 0f) {
    Pop("Pop"), Rock("Rock"), Ballad("Ballad"), Funk("Funk", 0.25), HipHop("Hip-Hop", 0.25, 0.4f), House("House", 0.25), Jazz("Jazz", swing = 1f), Metal("Metal")
}
enum class DrumPart(val label: String) { Kick("Kick"), Snare("Snare"), Cymbals("Cymbals"), Toms("Toms") }
enum class Lead(val label: String, val pitch: Int) { Auto("Auto", 0), HiHat("Hi-hat", 42), Ride("Ride", 51), Crash("Crash", 57), Toms("Toms", 43), China("China", 52) }
enum class Hands(val label: String) { Style("Rhythm"), Broken("Broken chords"), Held("Held chords") }

/** Where the snare falls, whatever the style. */
enum class Backbeat(val label: String) { Style("From the style"), Normal("Normal"), HalfTime("Half-time"), DoubleTime("Double-time"), DBeat("D-beat"), Blast("Blast") }
/** How often the cymbals are struck. */
enum class Pulse(val label: String) { Style("Rhythm"), Quarter("1/4"), Eighth("1/8"), Sixteenth("1/16") }

/** What a session player is asked for. Each player uses the parts that concern it. The same request always plays the same notes. */
@Serializable
data class Session(
    val style: Style = Style.Pop, val complexity: Float = 0.4f, val intensity: Float = 0.6f, val fills: Float = 0.4f,
    /** 0 is straight and 1 a full triplet. */
    val swing: Float = style.swing,
    /** Another take on the same settings. */
    val take: Int = 0,
    /** Id of the track whose rhythm to play along with. */
    val follow: Long? = null,
    val resting: Set<DrumPart> = emptySet(), val lead: Lead = Lead.Auto,
    val hands: Hands = Hands.Style, val leftHand: Boolean = true, val octave: Int = 0,
    /** Other than [Backbeat.Style], the drummer also leans on the timing of whom it follows, and marks where they come in after a rest. */
    val backbeat: Backbeat = Backbeat.Style, val pulse: Pulse = Pulse.Style,
    /** How much of the rhythm that is followed the kick plays. The rest is the drummer's own. */
    val lock: Float = 1f,
    /** How uneven the playing is. At 1, by up to a fiftieth of a beat and a tenth of the strength. */
    val human: Float = 0.5f,
    /** What was heard in the recordings that are followed, by file; see Riff.kt. */
    val heard: Map<String, List<HeardHit>> = emptyMap(),
)

/*
 * Rhythms are written on sixteenths. For drums a digit is how much complexity, out of 9, brings the
 * hit in. For the bass: R root, 3 third, 5 fifth, 8 octave, a approach to the next chord, x dead note.
 * 32 steps make a two-bar phrase.
 */
private class Groove(val kick: String, val snare: String, val ghost: String, val time: String, val open: String = "")

private val Grooves = mapOf(
    Style.Pop to Groove("0.....6.0.3.....0.....4.0.3...8.", "....0.......0...", ".......7.7.....8", "0.0.0.0.0.0.0.0."),
    Style.Rock to Groove("0.....5.0.2.....0.3...5.0.2...7.", "....0.......0...", ".......8.7......", "0.0.0.0.0.0.0.0."),
    Style.Ballad to Groove("0.........6.....0.......5.6.....", "........0.......", "......8........7", "0.4.0.4.0.4.0.4."),
    Style.Funk to Groove("0..3..0...2..5..0.4...0...0..3..", "....0.......0...", ".3.....2.2.4...5", "0505050505050505", "..............6."),
    Style.HipHop to Groove("0......2..0.....0..4...2..0..5..", "....0.......0...", ".......6.......5", "0.0.0.060.0.0.67"),
    Style.House to Groove("0...0...0...0...0...0...0...0..7", "....0.......0...", ".......6.7......", "3.4.3.4.3.4.3.4.", "..0...0...0...0."),
    Style.Jazz to Groove("5.......7.........6.......7.....", "", "......4.....6....2........3...7.", "0...0.0.0...0.0."),
    Style.Metal to Groove("0727472707274727", "....0.......0...", "", "0.3.0.3.0.3.0.3."),
)

/** Instead of those, when the backbeat is chosen. In half-time the snare is on the middle beat of the bar, however many it has. */
private val Backbeats = mapOf(
    Backbeat.Normal to Groove("0.....5.0.2...7.", "....0.......0...", ".......7.7.....8", "0.0.0.0.0.0.0.0."),
    Backbeat.HalfTime to Groove("0.....4...3...7.", "", ".....8.....6...7", "0.0.0.0.0.0.0.0."),
    Backbeat.DoubleTime to Groove("0...0..60...0..4", "..0...0...0...0.", "", "0.0.0.0.0.0.0.0."),
    Backbeat.DBeat to Groove("0.....0...0....7", "....0.......0...", "", "0.0.0.0.0.0.0.0."),
    Backbeat.Blast to Groove("0.0.0.0.0.0.0.0.", ".0.0.0.0.0.0.0.0", "", "0.0.0.0.0.0.0.0."),
)

private val BassLines = mapOf(
    Style.Pop to listOf("R.......R.......", "R.....R.R.....R.", "R.R.R.R.R.R.5.8a"),
    Style.Rock to listOf("R...R...R...R...", "R.R.R.R.R.R.R.R.", "R.R.R.RRR.R.5.a."),
    Style.Ballad to listOf("R...............", "R.........5.....", "R.....5.8...5.a."),
    Style.Funk to listOf("R.....R...R.....", "R..R..8...R..5..", "R..Rx.8..RR.x58a"),
    Style.HipHop to listOf("R.........R.....", "R......R..R.....", "R..R...R..8..5.a"),
    Style.House to listOf("..R...R...R...R.", "..R...R...R..RR.", "R.8.R.8.R.8.R.8a"),
    Style.Jazz to listOf("R.......5.......", "R...3...5...a...", "R...3...5.8.a..."),
    Style.Metal to listOf("R.......R.......", "R.R.R.R.R.R.R.R.", "RRRRRRRRRRRRRRRR"),
)

private val Comping = mapOf(
    Style.Pop to listOf("R.......R.......", "R...R...R...R...", "R...R.R.R.R.R.R."), Style.Rock to listOf("R.......R.......", "R...R...R...R...", "R.R.R.R.R.R.R.R."),
    Style.Ballad to listOf("R...............", "R.......R.......", "R...R...R...R.R."), Style.Funk to listOf("R.....R.........", "R..R..R...R.....", "R..R..R..R..R.R."),
    Style.HipHop to listOf("R...............", "R......R........", "R......R..R....."), Style.House to listOf("..R...R...R...R.", "R..R..R...R..R..", "R..R..R.R..R..RR"),
    Style.Jazz to listOf("R.....R.........", "R.....R.......R.", "..R...R...R...R."), Style.Metal to listOf("R...............", "R.......R.......", "R...R...R...R..."),
)

private class Bar(val number: Int, val start: Double, val length: Double, val signature: TimeSignature) {
    val steps = (length * 4).roundToInt()
    /** 6/8, 9/8 and 12/8 are felt in dotted quarters. */
    val compound = signature.denominator == 8 && signature.numerator % 3 == 0 && signature.numerator > 3
    val beat = if (compound) 1.5 else 1.0

    /** Where in a sixteen-step rhythm this bar's step falls, whatever the time signature. Null between. */
    fun place(step: Int): Int? = if (!compound) (if (step < 16) step else 8 + step % 8)
        else when (step % 6) { 0 -> 0; 2 -> 2; 4 -> 3; else -> null }?.let { step / 6 % 4 * 4 + it }

    fun at(rhythm: String, step: Int): Char = place(step)?.let { rhythm.getOrNull(if (rhythm.length > 16) it + 16 * (number % 2) else it) } ?: '.'
}

private fun Project.barsIn(r: Region) = (bars.bar(r.start)..bars.bar(r.end - 1e-4)).map { b -> bars.barStart(b).let { Bar(b, it, bars.barLength(it), bars.signature(it)) } }

/** Song times at which the followed track plays. */
private fun Project.rhythmOf(s: Session): List<Double>? = s.follow?.let { riffOf(it, s.heard) }?.map { it.beat }

private fun tier(c: Float) = if (c < 0.34f) 0 else if (c < 0.67f) 1 else 2

/** Notes for a region, relative to its start, without ids. */
internal fun Project.perform(t: Track, r: Region, s: Session): List<Note> {
    val bars = barsIn(r)
    val notes = when (t.instrument.player) {
        Player.Drummer -> drums(r, s, bars)
        Player.Bassist -> bass(t, r, s, bars)
        Player.Keyboardist -> keys(r, s, bars)
        null -> return r.notes
    }
    // Then play it like a person: swung, and never quite the same twice.
    return notes.map { (bar, at, n) ->
        val random = Random((s.take * 31L + bar.number) * 8191 + (n.start * 96).roundToInt() * 131L + n.pitch)
        val pair = s.style.grid * 2; val local = n.start - bar.start; val within = local % pair; val late = s.swing / 3
        val swung = if (!at || bar.compound || s.swing == 0f) n.start
            else bar.start + local - within + if (within < pair / 2) within * (1 + late) else pair / 2 * (1 + late) + (within - pair / 2) * (1 - late)
        val start = swung + if (local < 1e-6) 0.0 else (random.nextDouble() - 0.5) * 0.04 * s.human
        n.copy(start = max(0.0, start - r.start), velocity = (n.velocity * (1 - 0.1f * s.human + random.nextFloat() * 0.2f * s.human)).coerceIn(0.05f, 1f)) to (swung > r.start - 1e-6 && swung < r.end - 0.02)
    }.filter { it.second }.map { it.first }
}

/** A note in song time, its bar, and whether it was written on the grid and so may swing. */
private data class Played(val bar: Bar, val swings: Boolean, val note: Note)

private fun Project.drums(r: Region, s: Session, bars: List<Bar>): List<Played> = buildList {
    val chosen = s.backbeat != Backbeat.Style
    val g = Backbeats[s.backbeat] ?: Grooves.getValue(s.style)
    val loud = 0.45f + 0.55f * s.intensity
    val riff = s.follow?.let { riffOf(it, s.heard) }
    /** How far from its place a hit of theirs may be and still belong to it. */
    val reach = if (chosen) 0.06 else 0.01
    val lead = if (s.lead != Lead.Auto) s.lead else if (s.style == Style.Jazz) Lead.Ride else if (s.intensity > 0.85f && s.style in setOf(Style.Rock, Style.Metal)) Lead.Crash else Lead.HiHat
    // Each take leans on different optional hits, the same ones in every bar.
    fun wants(lane: Int, c: Char, step: Int) = c.isDigit() && (c == '0' || s.complexity * 9 >= c.digitToInt() + if (s.take == 0) 0 else Random(s.take * 997L + lane * 61 + step).nextInt(-2, 3))
    fun hit(b: Bar, part: DrumPart, pitch: Int, at: Double, velocity: Float, swings: Boolean = true) {
        if (part !in s.resting) add(Played(b, swings, Note(0, at, 0.12, pitch, velocity * loud)))
    }
    val every = if (s.fills < 0.3f) 8 else if (s.fills < 0.7f) 4 else 2
    fun fills(b: Bar) = s.fills > 0.02f && !(DrumPart.Snare in s.resting && DrumPart.Toms in s.resting) &&
        (b.start + b.length > r.end - 0.01 || (b.number - bars[0].number + 1) % every == 0 || markers.any { abs(it.beat - b.start - b.length) < 0.01 })

    // The whole kit goes where they strike, and not only the kick, or the two would flam.
    fun lean(at: Double): Double? = if (!chosen || riff.isNullOrEmpty()) null else {
        val k = riff.binarySearchBy(at) { it.beat }.let { if (it < 0) -it - 1 else it }
        listOfNotNull(riff.getOrNull(k - 1), riff.getOrNull(k)).minBy { abs(it.beat - at) }.beat.takeIf { abs(it - at) < reach }?.let { max(r.start, it) }
    }

    bars.forEachIndexed { i, b ->
        val random = Random((s.take * 131L + b.number) * 7919)
        val beats = (b.length / b.beat).roundToInt().coerceAtLeast(1)
        val fillBeats = if (!fills(b)) 0 else if (chosen) random.nextInt(2, 5).coerceAtMost(beats) else random.nextInt(1, 2 + (s.fills * 2.4f).toInt()).coerceAtMost(max(1, beats - 1))
        val fillFrom = b.steps - (fillBeats * b.beat * 4).roundToInt()
        val crash = s.fills > 0.02f && s.style != Style.Jazz && (i == 0 || fills(bars[i - 1]))
        if (crash) hit(b, DrumPart.Cymbals, 49, lean(b.start) ?: b.start, 0.95f)
        val theirs = riff?.filter { it.beat >= b.start - reach && it.beat < b.start + b.length - reach }.orEmpty()
        val locked = theirs.locked(s.lock, b.start, b.beat, s.take)
        locked.forEach { hit(b, DrumPart.Kick, 36, if (chosen) max(r.start, it.beat) else it.beat, if (chosen) 0.7f + 0.3f * it.force else 0.95f, false) }
        // Someone comes in after a rest.
        val entries = if (!chosen) emptyList() else theirs.filter { it.rest >= 1 && it.force >= 0.4f && !(crash && it.beat < b.start + 0.5) }
        entries.forEach { hit(b, DrumPart.Cymbals, 57, max(r.start, it.beat), 0.95f, false) }
        /** Whether the drummer's own kick is played: always alone, or while they rest, and otherwise where the lock leaves room. */
        fun own(at: Double, step: Int) = riff == null || (chosen && theirs.isEmpty()) ||
            (s.lock < 1 && Random(s.take * 409L + step).nextFloat() >= s.lock && locked.none { abs(it.beat - at) < 0.2 })
        val middle = beats / 2 * (b.beat * 4).toInt()
        for (step in 0 until b.steps) {
            val even = b.start + step * 0.25
            val led = lean(even); val at = led ?: even; val swings = led == null
            val onBeat = step % (b.beat * 4).toInt() == 0
            if (step >= fillFrom) {
                val along = (step - fillFrom).toFloat() / (b.steps - fillFrom)
                if (onBeat && own(at, step)) hit(b, DrumPart.Kick, 36, at, 0.85f, swings)
                if (onBeat || (step % 2 == 0 && random.nextFloat() < 0.6f + s.complexity) || random.nextFloat() < s.complexity * 0.9f) {
                    val drum = listOf(38, 50, 47, 43)[if (DrumPart.Toms in s.resting) 0 else if (DrumPart.Snare in s.resting) 1 + (along * 3).toInt() else (along * 4).toInt()]
                    hit(b, if (drum == 38) DrumPart.Snare else DrumPart.Toms, drum, at, 0.65f + 0.3f * along, swings)
                }
                continue
            }
            if (wants(0, b.at(g.kick, step), step) && own(at, step)) hit(b, DrumPart.Kick, 36, at, if (s.style == Style.Jazz && !chosen) 0.4f else if (onBeat) 0.95f else 0.85f, swings)
            if (if (s.backbeat == Backbeat.HalfTime) step == middle else wants(1, b.at(g.snare, step), step)) hit(b, DrumPart.Snare, 38, at, 0.95f, swings)
            else if (wants(2, b.at(g.ghost, step), step)) hit(b, DrumPart.Snare, 38, at, 0.38f, swings)
            if (s.style == Style.Jazz && !chosen && b.place(step) in setOf(4, 12)) hit(b, DrumPart.Cymbals, 44, at, 0.6f)
            if (step == 0 && crash || entries.any { abs(it.beat - at) < 0.12 }) continue
            val time = when (s.pulse) {
                Pulse.Style -> if (b.compound) step % 2 == 0 else wants(4, b.at(g.time, step), step)
                Pulse.Quarter -> onBeat; Pulse.Eighth -> step % 2 == 0; Pulse.Sixteenth -> true
            }
            if (wants(3, b.at(g.open, step), step)) hit(b, DrumPart.Cymbals, 46, at, 0.75f, swings)
            else if (time) {
                val pitch = if (lead == Lead.HiHat && s.intensity > 0.75f && s.style != Style.House) 46 else lead.pitch
                hit(b, if (lead == Lead.Toms) DrumPart.Toms else DrumPart.Cymbals, pitch, at, if (onBeat) 0.8f else if (step % 2 == 0) 0.6f else 0.45f, swings)
            }
        }
    }
}

private fun Chord.tone(i: Int) = if (shape == null && type == ChordType.Power && i == 1) 7 else intervals.getOrElse(i) { 7 }

/** Times to play in a bar with what is written there, plus any chord change the rhythm would miss. */
private fun Project.hits(r: Region, b: Bar, rhythm: String, follow: List<Double>?): List<Triple<Double, Char, Boolean>> {
    val end = b.start + b.length
    val written = follow?.filter { it >= b.start - 0.01 && it < end - 0.01 }?.map { Triple(it, 'R', false) }?.ifEmpty { listOf(Triple(b.start, 'R', true)) }
        ?: (0 until b.steps).mapNotNull { i -> b.at(rhythm, i).takeIf { it != '.' }?.let { Triple(b.start + i * 0.25, it, true) } }
    val from = max(b.start, r.start)
    val changes = (chords.map { it.beat } + if (from > b.start) listOf(from) else emptyList()).filter { c -> c >= from && c < end - 0.01 && written.none { abs(it.first - c) < 0.26 } }
    return (written + changes.map { Triple(it, 'R', true) }).sortedBy { it.first }
}

private fun Project.bass(t: Track, r: Region, s: Session, bars: List<Bar>): List<Played> = buildList {
    val low = if (t.instrument.isStringed) t.strings.min().coerceAtLeast(12) else 28
    val follow = rhythmOf(s)
    val short = when (s.style) { Style.Funk -> 0.55; Style.HipHop, Style.House -> 0.75; Style.Metal, Style.Rock -> 0.9; else -> 0.97 }
    fun root(c: Chord) = low + Math.floorMod(c.lowest - low, 12) + 12 * s.octave.coerceIn(0, 1)
    val line = BassLines.getValue(s.style)[tier(s.complexity)]
    val hits = bars.flatMap { b -> hits(r, b, line, follow).map { b to it } }
    hits.forEachIndexed { i, (b, h) ->
        val (at, what, swings) = h
        val end = min(r.end, hits.getOrNull(i + 1)?.second?.first ?: r.end)
        val chord = chordAt(at); val next = chordAt(end)
        val random = Random((s.take * 57L + b.number % 4) * 4099 + ((at - b.start) * 4).roundToInt())
        // Other takes wander off the written notes now and then.
        val note = if (what in "R" && (s.take > 0 || follow != null) && at - b.start > 0.4 && random.nextFloat() < s.complexity * 0.5f) "58"[random.nextInt(2)] else what
        val pitch = root(chord) + when (note) {
            '3' -> chord.tone(1); '5' -> chord.tone(2); '8' -> 12
            'a' -> if (next.lowest == chord.lowest) chord.tone(2) else (root(next) - root(chord)).let { if (it > 0) it - 1 else it + 1 }
            else -> 0
        }
        val dead = note == 'x'
        add(Played(b, swings, Note(
            0, at, if (dead) 0.12 else max(0.1, (end - at) * short), max(low, pitch), (0.5f + 0.45f * s.intensity) * if (at - b.start < 0.01) 1f else 0.9f,
            if (dead) Articulation.Dead else Articulation.Open,
        )))
    }
}

private fun Project.keys(r: Region, s: Session, bars: List<Bar>): List<Played> = buildList {
    val follow = rhythmOf(s)
    val centre = 65.0 + 12 * s.octave.coerceIn(-1, 1)
    /** The inversion nearest the middle of the keyboard, so that hands move little between chords. */
    fun voice(c: Chord): List<Int> = c.intervals.indices.flatMap { inversion ->
        val shape = c.intervals.mapIndexed { i, x -> x + if (i < inversion) 12 else 0 }.sorted()
        (3..7).map { octave -> shape.map { c.root + it + 12 * octave } }
    }.minBy { abs(it.average() - centre) }
    val loud = 0.4f + 0.45f * s.intensity
    val rhythm = when (s.hands) {
        Hands.Held -> "R..............."
        Hands.Broken -> when (tier(s.complexity)) { 0 -> "R...R...R...R..."; 1 -> "R.R.R.R.R.R.R.R."; else -> "RRRRRRRRRRRRRRRR" }
        Hands.Style -> Comping.getValue(s.style)[tier(s.complexity)]
    }
    val short = if (s.hands != Hands.Style) 0.98 else when (s.style) { Style.Funk -> 0.45; Style.House -> 0.55; Style.Jazz -> 0.6; Style.Rock -> 0.85; else -> 0.96 }
    val hits = bars.flatMap { b -> hits(r, b, rhythm, follow.takeIf { s.hands != Hands.Held }).map { b to it } }
    var run = 0; var last: Chord? = null
    hits.forEachIndexed { i, (b, h) ->
        val (at, _, swings) = h
        val end = min(r.end, hits.getOrNull(i + 1)?.second?.first ?: r.end)
        val c = chordAt(at); val chord = voice(c)
        val accent = if (at - b.start < 0.01) 1f else 0.88f
        if (s.hands == Hands.Broken) {
            if (c != last) run = 0
            val up = chord + (chord[0] + 12)
            // Up and back down; other takes start elsewhere or roll differently.
            val path = when (s.take % 3) { 0 -> up + up.drop(1).dropLast(1).reversed(); 1 -> up; else -> listOf(up[0], up[2 % up.size], up[1], up.last()) }
            add(Played(b, swings, Note(0, at, max(0.1, (end - at) * short), path[run++ % path.size], loud * accent)))
        } else chord.forEach { add(Played(b, swings, Note(0, at, max(0.1, (end - at) * short), it, loud * accent * if (it == chord.last()) 1f else 0.9f))) }
        last = c
    }
    if (s.leftHand) bars.forEach { b ->
        val middle = b.start + (if (b.compound) 3 else 2) * b.beat
        val at = (listOf(max(b.start, r.start)) + chords.map { it.beat }.filter { it > b.start + 0.01 && it < b.start + b.length - 0.01 } +
            if (tier(s.complexity) > 0 && s.hands != Hands.Held && middle < b.start + b.length - 0.01) listOf(middle) else emptyList()).distinct().sorted().filter { it >= r.start && it < r.end }
        at.forEachIndexed { i, start ->
            val end = min(r.end, at.getOrNull(i + 1) ?: (b.start + b.length))
            val low = 36 + chordAt(start).lowest
            (if (s.intensity > 0.7f) listOf(low, low + 12) else listOf(low)).forEach { add(Played(b, true, Note(0, start, max(0.1, (end - start) * 0.97), it, loud))) }
        }
    }
}
