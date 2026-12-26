package com.riffforge.model

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

/** Names are saved in projects: append, never rename. */
enum class ChordType(val suffix: String, val label: String, val intervals: List<Int>) {
    Major("", "Major", listOf(0, 4, 7)), Minor("m", "Minor", listOf(0, 3, 7)), Seventh("7", "7", listOf(0, 4, 7, 10)),
    MajorSeventh("maj7", "maj7", listOf(0, 4, 7, 11)), MinorSeventh("m7", "m7", listOf(0, 3, 7, 10)), AddNine("add9", "add9", listOf(0, 4, 7, 14)),
    Sixth("6", "6", listOf(0, 4, 7, 9)), Sus2("sus2", "sus2", listOf(0, 2, 7)), Sus4("sus4", "sus4", listOf(0, 5, 7)),
    Diminished("dim", "dim", listOf(0, 3, 6)), HalfDiminished("m7b5", "m7♭5", listOf(0, 3, 6, 10)), Augmented("aug", "aug", listOf(0, 4, 8)), Power("5", "5", listOf(0, 7)),
    Ninth("9", "9", listOf(0, 4, 7, 10, 14)), MajorNinth("maj9", "maj9", listOf(0, 4, 7, 11, 14)), MinorNinth("m9", "m9", listOf(0, 3, 7, 10, 14)),
    MinorAddNine("madd9", "m add9", listOf(0, 3, 7, 14)), MinorSixth("m6", "m6", listOf(0, 3, 7, 9)), SixNine("6/9", "6/9", listOf(0, 4, 7, 9, 14)),
    SeventhSus4("7sus4", "7sus4", listOf(0, 5, 7, 10)), DiminishedSeventh("dim7", "dim7", listOf(0, 3, 6, 9)), AugmentedSeventh("aug7", "aug7", listOf(0, 4, 8, 10)),
    MinorMajorSeventh("mMaj7", "m maj7", listOf(0, 3, 7, 11)), AugmentedMajorSeventh("maj7#5", "maj7♯5", listOf(0, 4, 8, 11)),
    SeventhFlatNine("7b9", "7♭9", listOf(0, 4, 7, 10, 13)), SeventhSharpNine("7#9", "7♯9", listOf(0, 4, 7, 10, 15)),
    Eleventh("11", "11", listOf(0, 7, 10, 14, 17)), MinorEleventh("m11", "m11", listOf(0, 3, 7, 10, 14, 17)), Thirteenth("13", "13", listOf(0, 4, 7, 10, 14, 21)),
    MajorSharpEleven("maj7#11", "maj7♯11", listOf(0, 4, 7, 11, 18)),
}

/** A chord of the player's own, in semitones above its root, lowest first. */
@Serializable data class ChordShape(val name: String, val intervals: List<Int>)

/** Pitch classes count from C. [bass] is the note under a slash chord, such as the E of C/E. A [shape] takes the place of [type]. */
@Serializable
data class Chord(val root: Int, val type: ChordType = ChordType.Major, val bass: Int? = null, val shape: ChordShape? = null) {
    val intervals get() = shape?.intervals ?: type.intervals
    val name get() = PitchNames[root] + (shape?.let { " ${it.name}" } ?: type.suffix) + (bass?.let { "/" + PitchNames[it] } ?: "")
    val lowest get() = bass ?: root
    fun up(semitones: Int) = copy(root = Math.floorMod(root + semitones, 12), bass = bass?.let { Math.floorMod(it + semitones, 12) })
}

/** Holds until the next one. */
@Serializable data class ChordChange(val beat: Double, val chord: Chord)

private const val Eps = 1e-6

/** The first chord also covers what comes before it. Without any, players stay on C. */
fun Project.chordAt(beat: Double): Chord = (chords.findLast { it.beat <= beat + Eps } ?: chords.firstOrNull())?.chord ?: Chord(0)

/** Null removes the chord there. */
fun Project.setChord(beat: Double, chord: Chord?): Project =
    copy(chords = (chords.filterNot { abs(it.beat - beat) < Eps } + listOfNotNull(chord?.let { ChordChange(beat, it) })).sortedBy { it.beat })

class Progression(val name: String, vararg val chords: Pair<Int, ChordType>)

/** Semitones above the key. */
val Progressions = listOf(
    Progression("I – V – vi – IV", 0 to ChordType.Major, 7 to ChordType.Major, 9 to ChordType.Minor, 5 to ChordType.Major),
    Progression("I – vi – IV – V", 0 to ChordType.Major, 9 to ChordType.Minor, 5 to ChordType.Major, 7 to ChordType.Major),
    Progression("I – IV – V – IV", 0 to ChordType.Major, 5 to ChordType.Major, 7 to ChordType.Major, 5 to ChordType.Major),
    Progression("vi – IV – I – V", 9 to ChordType.Minor, 5 to ChordType.Major, 0 to ChordType.Major, 7 to ChordType.Major),
    Progression("i – VI – III – VII (minor)", 0 to ChordType.Minor, 8 to ChordType.Major, 3 to ChordType.Major, 10 to ChordType.Major),
    Progression("i – iv – v – i (minor)", 0 to ChordType.Minor, 5 to ChordType.Minor, 7 to ChordType.Minor, 0 to ChordType.Minor),
    Progression("ii – V – I (jazz)", 2 to ChordType.MinorSeventh, 7 to ChordType.Seventh, 0 to ChordType.MajorSeventh, 0 to ChordType.MajorSeventh),
    Progression(
        "12-bar blues", 0 to ChordType.Seventh, 0 to ChordType.Seventh, 0 to ChordType.Seventh, 0 to ChordType.Seventh, 5 to ChordType.Seventh, 5 to ChordType.Seventh,
        0 to ChordType.Seventh, 0 to ChordType.Seventh, 7 to ChordType.Seventh, 5 to ChordType.Seventh, 0 to ChordType.Seventh, 7 to ChordType.Seventh,
    ),
    Progression("IV – V – iii – vi", 5 to ChordType.Major, 7 to ChordType.Major, 4 to ChordType.Minor, 9 to ChordType.Minor),
    Progression("Canon", 0 to ChordType.Major, 7 to ChordType.Major, 9 to ChordType.Minor, 4 to ChordType.Minor, 5 to ChordType.Major, 0 to ChordType.Major, 5 to ChordType.Major, 7 to ChordType.Major),
    Progression("Bittersweet: I – iii – IV – iv", 0 to ChordType.Major, 4 to ChordType.Minor, 5 to ChordType.Major, 5 to ChordType.Minor),
    Progression("Rock: I – ♭VII – IV – I", 0 to ChordType.Major, 10 to ChordType.Major, 5 to ChordType.Major, 0 to ChordType.Major),
    Progression("Dreamy: Imaj7 – IVmaj7", 0 to ChordType.MajorSeventh, 5 to ChordType.MajorSeventh),
    Progression("Neo soul", 5 to ChordType.MajorNinth, 4 to ChordType.MinorSeventh, 2 to ChordType.MinorNinth, 0 to ChordType.MajorNinth),
    Progression("Jazz turnaround", 0 to ChordType.MajorSeventh, 9 to ChordType.Seventh, 2 to ChordType.MinorSeventh, 7 to ChordType.Seventh),
    Progression("Andalusian (minor)", 0 to ChordType.Minor, 10 to ChordType.Major, 8 to ChordType.Major, 7 to ChordType.Major),
    Progression("Epic: i – ♭VI – ♭VII (minor)", 0 to ChordType.Minor, 8 to ChordType.Major, 10 to ChordType.Major, 0 to ChordType.Minor),
    Progression("Metal: i – ♭II (minor)", 0 to ChordType.Power, 0 to ChordType.Power, 1 to ChordType.Power, 0 to ChordType.Power),
    Progression("Heavy riff (minor)", 0 to ChordType.Power, 3 to ChordType.Power, 5 to ChordType.Power, 1 to ChordType.Power),
    Progression("Minor ii – V – i", 2 to ChordType.HalfDiminished, 7 to ChordType.SeventhFlatNine, 0 to ChordType.MinorSeventh, 0 to ChordType.MinorSeventh),
    Progression("House (minor)", 0 to ChordType.MinorNinth, 5 to ChordType.MinorSeventh, 8 to ChordType.MajorSeventh, 7 to ChordType.MinorSeventh),
    Progression("One chord, major", 0 to ChordType.Major), Progression("One chord, minor", 0 to ChordType.Minor),
)

/** A chord and how long it lasts, in bars. */
@Serializable data class ChordStep(val chord: Chord, val bars: Double = 1.0)

fun Progression.steps(key: Int) = chords.map { (up, type) -> ChordStep(Chord((key + up) % 12, type)) }
/** Whole bars, the last chord filling up what is over. */
val List<ChordStep>.bars get() = ceil(sumOf { it.bars } - Eps).toInt()

private fun Project.inBar(at: Double) = floor(at + Eps).toInt().let { bars.barStart(it) + max(0.0, at - it) * bars.barLength(bars.barStart(it)) }

/** Writes chords from [bar] on, over and over for [count] bars, and replaces what was there. What follows keeps its chord. */
fun Project.writeChords(steps: List<ChordStep>, bar: Int, count: Int = steps.bars): Project {
    if (steps.isEmpty() || count < 1) return this
    val from = bars.barStart(bar); val to = bars.barStart(bar + count)
    val after = chords.findLast { it.beat <= to + Eps }?.takeIf { chords.any { c -> c.beat > to + Eps } || it.beat > to - Eps }
    val starts = steps.runningFold(0.0) { at, s -> at + s.bars }
    val new = (0 until count step steps.bars).flatMap { pass -> steps.mapIndexed { i, s -> ChordChange(inBar(bar + pass + starts[i]), s.chord) } }.filter { it.beat < to - Eps }
    val kept = chords.filter { it.beat < from - Eps || it.beat > to - Eps }
    val resumed = if (after == null || kept.any { abs(it.beat - to) < Eps }) emptyList() else listOf(ChordChange(to, after.chord))
    return copy(chords = (kept + new.filterIndexed { i, c -> i == 0 || c.chord != new[i - 1].chord } + resumed).sortedBy { it.beat })
}

/** Writes a chord a bar. */
fun Project.writeProgression(progression: Progression, key: Int, bar: Int, count: Int): Project = writeChords(progression.steps(key), bar, count)

/** The chords of the song between two bars, as [writeChords] takes them. */
fun Project.chordSteps(bar: Int, count: Int): List<ChordStep> {
    if (chords.isEmpty() || count < 1) return emptyList()
    val from = bars.barStart(bar); val to = bars.barStart(bar + count)
    val at = (listOf(from) + chords.map { it.beat }.filter { it > from + Eps && it < to - Eps }) + to
    fun place(beat: Double) = bars.bar(beat + Eps).let { it + (beat - bars.barStart(it)) / bars.barLength(beat + Eps) }
    return at.zipWithNext { a, b -> ChordStep(chordAt(a), place(b) - place(a)) }
}

// --- Scales ------------------------------------------------------------------------------------------

enum class Scale(val label: String, val steps: List<Int>) {
    Major("Major", listOf(0, 2, 4, 5, 7, 9, 11)), Minor("Minor", listOf(0, 2, 3, 5, 7, 8, 10)), HarmonicMinor("Harmonic minor", listOf(0, 2, 3, 5, 7, 8, 11)),
    MelodicMinor("Melodic minor", listOf(0, 2, 3, 5, 7, 9, 11)), Dorian("Dorian", listOf(0, 2, 3, 5, 7, 9, 10)), Phrygian("Phrygian", listOf(0, 1, 3, 5, 7, 8, 10)),
    PhrygianDominant("Phrygian dominant", listOf(0, 1, 4, 5, 7, 8, 10)), Lydian("Lydian", listOf(0, 2, 4, 6, 7, 9, 11)),
    Mixolydian("Mixolydian", listOf(0, 2, 4, 5, 7, 9, 10)), Locrian("Locrian", listOf(0, 1, 3, 5, 6, 8, 10));

    val isMinor get() = 3 in steps
}
enum class ChordSize(val label: String, val notes: Int) { Triads("Triads", 3), Sevenths("7ths", 4), Ninths("9ths", 5) }

/** The chords made of every other note of the scale, one on each of its notes. One without a name is given with fewer notes. */
fun Scale.chords(key: Int, size: ChordSize): List<Chord> = steps.indices.map { i ->
    val stack = (0 until size.notes).map { k -> val at = i + 2 * k; steps[at % 7] + 12 * (at / 7) - steps[i] }
    Chord((key + steps[i]) % 12, (size.notes downTo 3).firstNotNullOf { n -> ChordType.entries.find { it.intervals == stack.take(n) } ?: ChordType.Major.takeIf { n == 3 } })
}

private val Degrees = listOf("I", "♭II", "II", "♭III", "III", "IV", "♯IV", "V", "♭VI", "VI", "♭VII", "VII")
/** What a chord is to a key, as in ♭VII or ii7. */
fun Chord.numeral(key: Int): String {
    val minor = 3 in intervals && 4 !in intervals
    val n = Degrees[Math.floorMod(root - key, 12)].let { if (minor) it.lowercase() else it }
    if (shape != null) return n
    return n + when (type) { ChordType.Diminished -> "°"; ChordType.DiminishedSeventh -> "°7"; ChordType.HalfDiminished -> "ø7"; ChordType.Augmented -> "+"; ChordType.MinorMajorSeventh -> "maj7"; else -> if (minor) type.suffix.removePrefix("m") else type.suffix }
}

/** Chords from outside the scale that sit well in it: those of its major or minor counterpart, and the dominants that lead to its own chords. */
fun Scale.colours(key: Int): List<Chord> {
    val own = chords(key, ChordSize.Triads)
    val other = (if (isMinor) Scale.Major else Scale.Minor).chords(key, ChordSize.Triads).filter { it !in own && it.type != ChordType.Diminished }
    val leading = own.filter { it.type == ChordType.Major || it.type == ChordType.Minor }.map { Chord((it.root + 7) % 12, ChordType.Seventh) }.filter { it.root != (key + 7) % 12 || isMinor }
    return (other + leading + Chord((key + 1) % 12) + Chord((key + 11) % 12, ChordType.DiminishedSeventh)).distinct().filter { it !in own }
}

/** What often follows a chord, the likeliest first: roots that rise a fourth, step up or fall a third, and dominants that resolve. */
fun suggestNext(last: Chord?, key: Int, scale: Scale, size: ChordSize, count: Int = 4): List<Chord> {
    val own = scale.chords(key, size)
    if (last == null) return listOf(0, 5, 3, 4).map { own[it] }.take(count)
    val tense = 4 in last.intervals && 10 in last.intervals
    fun score(c: Chord): Double {
        val shared = c.intervals.map { (it + c.root) % 12 }.toSet() intersect last.intervals.map { (it + last.root) % 12 }.toSet()
        return when (Math.floorMod(c.root - last.root, 12)) { 5 -> if (tense) 6.0 else 3.0; 1, 2 -> 2.0; 8, 9 -> 2.2; 7 -> 1.8; 10 -> 1.5; 0 -> -5.0; else -> 1.0 } +
            0.2 * shared.size + (if (c.root == key) 0.5 else 0.0) + (if (c !in own) -0.9 else 0.0) - if (c.type == ChordType.Diminished) 1.5 else 0.0
    }
    return (own + scale.colours(key)).filter { it != last }.sortedByDescending(::score).distinctBy { it.root }.take(count)
}
