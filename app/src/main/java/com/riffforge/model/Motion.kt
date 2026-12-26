package com.riffforge.model

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random

/*
 * Chord regions: the song's chord track, played with a pattern by any pitched instrument. A pattern says when
 * each note of the chord sounds, whatever the chord is, so the same one fits any song.
 */

/** The names below are saved in projects: append, never rename. */
enum class PatternGroup(val label: String) { Held("Chords"), Strum("Strums"), Arp("Arpeggios"), Rhythm("Rhythms"), Bass("Bass lines"), Phrase("Phrases") }
/** How the notes of a chord struck together are spread. [Alternate] is down on the beat and up between. */
enum class Strumming(val label: String) { Together("Together"), Down("Down"), Up("Up"), Alternate("Down and up") }
enum class Voicing(val label: String, val about: String) {
    Auto("Automatic", "Guitar shapes on guitars and smooth on all else"), Smooth("Smooth", "The nearest inversion, so that hands move little"), Root("Root position", "The root at the bottom"),
    Open("Open", "Spread over two octaves"), Drop("Drop 2", "The second note from the top an octave down"),
    Strings("Guitar shape", "As a hand would finger it, over all the strings"),
}

/** Rows of a [ChordPattern]: these, and 1 to [ChordRows] for the notes of the chord from the lowest up. Beyond the last it goes on an octave higher. */
const val BassRow = 0
const val WholeRow = 100
const val ChordRows = 8
fun chordRowName(row: Int) = when (row) { BassRow -> "Bass"; WholeRow -> "Whole chord"; else -> "Note $row" }
private val AllRows = listOf(WholeRow) + (ChordRows downTo 1) + BassRow

/** [grid]'s rows are notes of the chord rather than pitches. */
@Serializable data class ChordPattern(val name: String, val group: PatternGroup, val grid: StepPattern, val strumming: Strumming = Strumming.Together) {
    /** With every row there is to write on, highest first. */
    val whole get() = copy(grid = grid.copy(rows = AllRows.map { r -> grid.rows.find { it.pitch == r } ?: StepRow(r) }))
    /** Whether they play the same. */
    fun plays(o: ChordPattern) = grid.copy(rows = emptyList()) == o.grid.copy(rows = emptyList()) && whole.grid.rows == o.whole.grid.rows
}

/** What a chord region is asked for. It has a copy of its pattern. */
@Serializable data class Motion(
    val pattern: ChordPattern = ChordPatterns[0], val voicing: Voicing = Voicing.Auto, val octave: Int = 0,
    val strumming: Strumming = pattern.strumming,
    /** Between one note of a strum and the next, in beats. */
    val spread: Float = 0.03f,
    val level: Float = 1f,
) {
    fun with(p: ChordPattern) = copy(pattern = p, strumming = p.strumming)
}

/** Kits have pieces instead of pitches, so a chord means nothing to them. */
val Instrument.playsChords get() = hasNotes && !isKit
fun Track.newMotion(): Motion = Motion(ChordPatterns.first { it.name == when { instrument.isBass -> "Eighths"; instrument.isStringed -> "Folk strum"; else -> "Long chords" } })
/** Whether chords come as guitar shapes. Only strings have those. */
private fun Motion.fretted(t: Track) = voicing == Voicing.Strings && t.instrument.isStringed || voicing == Voicing.Auto && t.instrument.isStringed && !t.instrument.isBass

// --- Patterns ------------------------------------------------------------------------------------------

/** Rows of steps: 1 to 9 is a hit and how hard, - holds it, anything else is a rest. a is the whole chord and b the bass. */
private fun pattern(group: PatternGroup, name: String, vararg rows: Pair<Char, String>, strum: Strumming = Strumming.Together, swing: Double = 0.5, rate: Double = 0.25): ChordPattern {
    val length = rows.maxOf { it.second.length }
    return ChordPattern(name, group, StepPattern(length, rate, swing, rows.map { (row, text) ->
        StepRow(if (row == 'a') WholeRow else if (row == 'b') BassRow else row.digitToInt(), text.indices.filter { text[it] in '1'..'9' }.associateWith { i ->
            Step(text[i].digitToInt() * 0.105f, (1 + text.drop(i + 1).takeWhile { it == '-' }.length) * 0.96f)
        })
    }.sortedByDescending { it.pitch }), strum)
}

val ChordPatterns: List<ChordPattern> = listOf(
    pattern(PatternGroup.Held, "Long chords", 'a' to "8---------------", 'b' to "7---------------"),
    pattern(PatternGroup.Held, "Halves", 'a' to "8-------7-------", 'b' to "7-------7-------"),
    pattern(PatternGroup.Held, "Quarters", 'a' to "8---6---7---6---", 'b' to "7-------7-------"),
    pattern(PatternGroup.Held, "Build up", '1' to "7---------------", '2' to "....7-----------", '3' to "........7-------", '4' to "............7---", 'b' to "7---------------"),
    pattern(PatternGroup.Held, "Pedal and chords", 'a' to "....7---....7---", 'b' to "8---------------"),
    pattern(PatternGroup.Held, "Two-bar swell", 'a' to "5---------------7---------------", 'b' to "6-------------------------------"),

    pattern(PatternGroup.Strum, "Down strums", 'a' to "8---7---8---7---", strum = Strumming.Down),
    pattern(PatternGroup.Strum, "Folk strum", 'a' to "9---7-6-..6-7-6-", strum = Strumming.Alternate),
    pattern(PatternGroup.Strum, "Pop strum", 'a' to "9-----7-..6-8-6-", strum = Strumming.Alternate),
    pattern(PatternGroup.Strum, "Rock eighths", 'a' to "9-7-8-7-9-7-8-7-", strum = Strumming.Down),
    pattern(PatternGroup.Strum, "Ballad strum", 'a' to "8-------6---5-5-", strum = Strumming.Alternate),
    pattern(PatternGroup.Strum, "Reggae", 'a' to "....7.......7...", strum = Strumming.Up),
    pattern(PatternGroup.Strum, "Ska", 'a' to "..7...7...7...7.", strum = Strumming.Up),
    pattern(PatternGroup.Strum, "Funk sixteenths", 'a' to "9.5.6.45.59.5.65", strum = Strumming.Alternate),
    pattern(PatternGroup.Strum, "Country boom-chick", 'b' to "8-......8-......", 'a' to "....7-......7-6-", strum = Strumming.Alternate),

    pattern(PatternGroup.Arp, "Up", '1' to "8-......8-......", '2' to "..7-......7-....", '3' to "....7-......7-..", '4' to "......7-......7-"),
    pattern(PatternGroup.Arp, "Down", '4' to "8-......8-......", '3' to "..7-......7-....", '2' to "....7-......7-..", '1' to "......7-......7-"),
    pattern(PatternGroup.Arp, "Up and down", '1' to "8-..............", '2' to "..7-........7-..", '3' to "....7-....7-....", '4' to "......7-7-......", '5' to "................", 'b' to "7---------------"),
    pattern(PatternGroup.Arp, "Sixteenths", '1' to "8.......7.......", '2' to ".6.....6.6.....6", '3' to "..6...6...6...6.", '4' to "...7.7.....7.7..", '5' to "....7.......7..."),
    pattern(PatternGroup.Arp, "Broken chords", '1' to "8-......8-......", '3' to "..6-..6-..6-..6-", '2' to "....7-......7-.."),
    pattern(PatternGroup.Arp, "Fingerpicked", 'b' to "8-------7-------", '2' to "..6-......6-....", '3' to "....7-......7-..", '4' to "......6-......6-"),
    pattern(PatternGroup.Arp, "Travis picking", 'b' to "8---....8---....", '1' to "....6---....6---", '3' to "..6-......6-..6-", '4' to "......7-....7-.."),
    pattern(PatternGroup.Arp, "Triplets", '1' to "8..7..8..7..", '2' to ".6..6..6..6.", '3' to "..6..6..6..6", rate = 1.0 / 3),
    pattern(PatternGroup.Arp, "Wide", 'b' to "8---------------", '2' to "..6-------------", '4' to "....7-------6---", '6' to "........7-------"),

    pattern(PatternGroup.Rhythm, "Pulse", 'a' to "8.6.7.6.8.6.7.6."),
    pattern(PatternGroup.Rhythm, "Off beats", 'a' to "..8...8...8...8.", 'b' to "7---....7---...."),
    pattern(PatternGroup.Rhythm, "House stabs", 'a' to "8..8..8...8..8.."),
    pattern(PatternGroup.Rhythm, "Charleston", 'a' to "8-....7.........", 'b' to "7---....7---....", swing = 0.62),
    pattern(PatternGroup.Rhythm, "Pushed", 'a' to "8-----7-......8-", 'b' to "8---....7---...."),
    pattern(PatternGroup.Rhythm, "Son clave", 'a' to "8..7..8...7.8...", 'b' to "7-------7-------"),
    pattern(PatternGroup.Rhythm, "Bossa nova", 'a' to "7..6..7...6..6..", 'b' to "8-----6-8-----6-"),
    pattern(PatternGroup.Rhythm, "Funk comp", 'a' to "8..6....5.7..6..", 'b' to "8.....6.7......."),
    pattern(PatternGroup.Rhythm, "Gated trance", 'a' to "8.68.68.68.68.68"),
    pattern(PatternGroup.Rhythm, "Metal gallop", 'a' to "9.779.779.779.77"),
    pattern(PatternGroup.Rhythm, "Chugs", 'a' to "9-......9-....9-", 'b' to "..7777....7777.."),

    pattern(PatternGroup.Bass, "Roots", 'b' to "8---------------"),
    pattern(PatternGroup.Bass, "Eighths", 'b' to "8-7-7-7-8-7-7-7-"),
    pattern(PatternGroup.Bass, "Off-beat bass", 'b' to "..8-..8-..8-..8-"),
    pattern(PatternGroup.Bass, "Dotted", 'b' to "8-----7-....7---"),
    pattern(PatternGroup.Bass, "Rolling sixteenths", 'b' to ".877.877.877.877"),
    pattern(PatternGroup.Bass, "Root and chord", 'b' to "8---....8---....", '1' to "....6---........", '3' to "............6---"),

    pattern(PatternGroup.Phrase, "Top line", '4' to "8---..7-....7---", '3' to "....6-......", '5' to "........8---", 'b' to "6---------------"),
    pattern(PatternGroup.Phrase, "Question and answer", '3' to "8---..6-................6-......", '4' to "....7-........6-....7-....6-....", '5' to "........8-----..........8-......", '2' to "................7---........7---"),
    pattern(PatternGroup.Phrase, "Ostinato", '5' to "8-..7-..8-..7-..", '3' to "..6-......6-....", '4' to "......6-......6-"),
    pattern(PatternGroup.Phrase, "Bells", '6' to "8---............", '4' to "......7---......", '5' to "............7---", '1' to "6---------------"),
    pattern(PatternGroup.Phrase, "Three over four", '1' to "8.....7.....7...", '3' to "..6.....6.....6.", '5' to "....7.....7....."),
)

// --- Playing -------------------------------------------------------------------------------------------

private class Voice(val pitch: Int, val string: Int? = null)

/** The notes of a chord on a track, lowest first. */
private fun Motion.voices(c: Chord, t: Track): List<Voice> {
    if (fretted(t)) shape(c, t.strings, octave).let { if (it.isNotEmpty()) return it }
    val centre = t.instrument.middle + 1.0 + 12 * octave
    val close = c.intervals.distinct().sorted()
    fun near(shape: List<Int>) = (-1..10).map { o -> shape.map { c.root + it + 12 * o } }.minBy { abs(it.average() - centre) }
    val notes = when (voicing) {
        Voicing.Root -> near(close)
        Voicing.Open -> near(close.mapIndexed { i, x -> if (i % 2 == 1) x + 12 else x })
        else -> close.indices.map { up -> near(close.mapIndexed { i, x -> if (i < up) x + 12 else x }.distinct().sorted()) }.filter { it.size == close.size }.ifEmpty { listOf(near(close)) }.minBy { abs(it.average() - centre) }
            .let { if (voicing == Voicing.Drop && it.size > 2) it.mapIndexed { i, x -> if (i == it.size - 2) x - 12 else x } else it }
    }.distinct().sorted()
    val range = t.playable
    val by = if (notes.first() < range.first) (range.first - notes.first() + 11) / 12 * 12 else if (notes.last() > range.last) -(notes.last() - range.last + 11) / 12 * 12 else 0
    return notes.map { it + by }.filter { it in range }.map { Voice(it) }
}

private val Track.playable get() = if (instrument.isStringed) strings.min()..min(127, strings.max() + 20) else 21..108

/** Frets within reach of one hand: the root, or the bass of a slash chord, on a low string and a note of the chord on each string above. */
private fun shape(c: Chord, strings: List<Int>, octave: Int): List<Voice> {
    val wanted = c.intervals.map { (c.root + it) % 12 }.toSet() + c.lowest
    val low = 5 * octave.coerceIn(0, 2)
    return (low..low + 9).flatMap { hand -> strings.indices.take(max(1, strings.size - 2)).mapNotNull { first ->
        val frets = hand..hand + 3
        fun fret(s: Int, fits: (Int) -> Boolean) = ((if (hand <= 2) listOf(0) else emptyList()) + frets).distinct().firstOrNull { fits((strings[s] + it) % 12) }
        val bass = fret(first) { it == c.lowest } ?: return@mapNotNull null
        val rest = (first + 1 until strings.size).mapNotNull { s -> fret(s) { it in wanted }?.let { Voice(strings[s] + it, s) } }
        val all = (listOf(Voice(strings[first] + bass, first)) + rest).fold(emptyList<Voice>()) { l, v -> if (l.isNotEmpty() && v.pitch <= l.last().pitch) l else l + v }
        val missing = wanted.count { w -> all.none { it.pitch % 12 == w } }
        // A power chord is played on three strings.
        val shown = if (c.shape == null && c.type == ChordType.Power) all.take(3) else all
        val skipped = shown.last().string!! - first + 1 - shown.size
        shown to missing * 10.0 + skipped * 3.0 + hand * 0.6 + first * 0.8 - shown.size
    } }.minByOrNull { it.second }?.first.orEmpty()
}

private fun Motion.bass(c: Chord, t: Track, voices: List<Voice>): Voice {
    if (fretted(t) && voices.firstOrNull()?.string != null) return voices[0]
    val low = if (t.instrument.isStringed) t.strings.min().coerceAtLeast(12) else if (t.instrument.isBass) 28 else max(24, t.instrument.middle - 26)
    val own = low + Math.floorMod(c.lowest - low, 12)
    return Voice(if (t.instrument.isBass) own + 12 * octave.coerceIn(0, 2) else own)
}

/**
 * Notes for a chord region, relative to its start, without ids. The pattern begins again with the bar, or every few bars if it is
 * as long as that. A note still held when the chord changes moves on to the next chord.
 */
internal fun Project.play(t: Track, r: Region, m: Motion): List<Note> = buildList {
    val grid = m.pattern.grid; val beats = grid.length * grid.rate
    val known = HashMap<Chord, Pair<List<Voice>, Voice>>()
    fun heard(c: Chord) = known.getOrPut(c) { m.voices(c, t).let { it to m.bass(c, t, it) } }
    val changes = chords.zipWithNext().filter { (a, b) -> a.chord != b.chord }.map { it.second.beat }
    val fine = grid.rows.any { row -> row.steps.keys.any { it % 2 == 1 } }

    fun strike(row: Int, from: Double, to: Double, velocity: Float, up: Boolean) {
        val (voices, bass) = heard(chordAt(from + Early))
        fun add(v: Voice, late: Double = 0.0) { if (to - from - late > 0.02) add(Note(0, from + late - r.start, max(MinNoteLength, to - from - late), v.pitch, (velocity * m.level).coerceIn(0.05f, 1f), string = v.string)) }
        when (row) {
            BassRow -> add(bass)
            WholeRow -> (if (up) voices.reversed() else voices).forEachIndexed { i, v -> add(v, if (m.strumming == Strumming.Together) 0.0 else min(i * m.spread.toDouble(), (to - from) * 0.6)) }
            else -> if (voices.isNotEmpty()) (row - 1).let { k -> val v = voices[k % voices.size]; val high = v.pitch + 12 * (k / voices.size); add(if (k < voices.size || v.string != null || high > t.playable.last) v else Voice(high)) }
        }
    }

    var bar = bars.bar(r.start)
    while (bars.barStart(bar) < r.end - 1e-6) {
        val from = bars.barStart(bar)
        val span = max(1, (beats / bars.barLength(from)).roundToInt())
        val to = min(bars.barStart(bar + span), r.end)
        var pass = 0
        while (from + pass * beats < to - 1e-6) {
            grid.rows.filter { !it.muted }.forEach { row -> row.steps.forEach { (i, s) ->
                if (i >= grid.length || Random(((bar * 131L + pass) * 131 + row.pitch) * 131 + i).nextFloat() >= s.chance) return@forEach
                val late = if (i % 2 == 1) (grid.swing * 2 - 1) * grid.rate else 0.0
                val each = (grid.rate - late) / s.repeats
                val up = when (m.strumming) { Strumming.Up -> true; Strumming.Alternate -> if (fine) i % 2 == 1 else (i * grid.rate / 0.5).let { abs(it - it.roundToInt()) < 1e-6 && it.roundToInt() % 2 == 1 }; else -> false }
                for (k in 0 until s.repeats) {
                    val at = from + pass * beats + i * grid.rate + late + k * each
                    val end = min(to, at + if (s.repeats > 1) each * min(1f, s.gate) else grid.rate * s.gate)
                    val start = max(at, r.start)
                    if (at >= to - 1e-6 || end - start < 0.02) continue
                    (listOf(start) + changes.filter { it > start + Early && it < end - Early } + changes.filter { it >= end - Early && it < end }.take(1).ifEmpty { listOf(end) }).zipWithNext { a, b -> strike(row.pitch, a, b, s.velocity, up) }
                }
            } }
            pass++
        }
        bar += span
    }
}
/** A note this little before a chord change, in beats, belongs to the new chord. */
private const val Early = 0.1

/** What a chord or several sound like on a track with a pattern, from beat 0. */
fun Project.hearing(t: Track, steps: List<ChordStep>, m: Motion): List<Note> {
    val p = Project(bpm = bpm, timeSignature = timeSignature).writeChords(steps, 0)
    return p.play(t, Region(0, 0.0, p.bars.barStart(steps.bars)), m).sortedBy { it.start }
}

/** Writes chords into the song from [bar], [times] over, and has [trackIds] play them with [motion] in place of what those tracks had there. */
fun Project.putChords(steps: List<ChordStep>, bar: Int, times: Int, trackIds: Collection<Long>, motion: Motion): Project {
    if (steps.isEmpty()) return this
    val count = steps.bars * times
    val from = bars.barStart(bar); val to = bars.barStart(bar + count)
    var next = nextId
    val written = writeChords(steps, bar, count)
    return written.copy(tracks = written.tracks.map { t ->
        if (t.id !in trackIds || !t.instrument.playsChords) return@map t
        val left = t.regions.flatMap { r -> if (r.end <= from + 1e-6 || r.start >= to - 1e-6) listOf(r)
            // It carries on as it was on either side.
            else if (r.motion != null) listOfNotNull(r.copy(length = from - r.start).takeIf { r.start < from - 1e-6 }, r.copy(id = next++, start = to, length = r.end - to).takeIf { r.end > to + 1e-6 })
            else listOfNotNull(r.within(tempo, Double.NEGATIVE_INFINITY, from) { next++ }, r.within(tempo, to, Double.MAX_VALUE) { next++ }) }
        t.copy(regions = (left + Region(next++, from, to - from, motion = motion)).sortedBy { it.start })
    }).copy(nextId = next)
}
