package com.riffforge.model

import kotlinx.serialization.Serializable
import kotlin.math.abs

/** Names are saved in projects: append, never rename. */
enum class ChordType(val suffix: String, val label: String, val intervals: List<Int>) {
    Major("", "Major", listOf(0, 4, 7)), Minor("m", "Minor", listOf(0, 3, 7)), Seventh("7", "7", listOf(0, 4, 7, 10)),
    MajorSeventh("maj7", "maj7", listOf(0, 4, 7, 11)), MinorSeventh("m7", "m7", listOf(0, 3, 7, 10)), AddNine("add9", "add9", listOf(0, 4, 7, 14)),
    Sixth("6", "6", listOf(0, 4, 7, 9)), Sus2("sus2", "sus2", listOf(0, 2, 7)), Sus4("sus4", "sus4", listOf(0, 5, 7)),
    Diminished("dim", "dim", listOf(0, 3, 6)), HalfDiminished("m7b5", "m7♭5", listOf(0, 3, 6, 10)), Augmented("aug", "aug", listOf(0, 4, 8)), Power("5", "5", listOf(0, 7)),
}

/** Pitch classes count from C. [bass] is the note under a slash chord, such as the E of C/E. */
@Serializable
data class Chord(val root: Int, val type: ChordType = ChordType.Major, val bass: Int? = null) {
    val name get() = PitchNames[root] + type.suffix + (bass?.let { "/" + PitchNames[it] } ?: "")
    val lowest get() = bass ?: root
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
    Progression("One chord, major", 0 to ChordType.Major), Progression("One chord, minor", 0 to ChordType.Minor),
)

/** Writes a chord a bar, repeating, over [count] bars and replaces what was there. What follows keeps its chord. */
fun Project.writeProgression(progression: Progression, key: Int, bar: Int, count: Int): Project {
    val from = bars.barStart(bar); val to = bars.barStart(bar + count)
    val after = chords.findLast { it.beat <= to + Eps }?.takeIf { chords.any { c -> c.beat > to + Eps } || it.beat > to - Eps }
    val new = (0 until count).map { i -> progression.chords[i % progression.chords.size].let { (up, type) -> ChordChange(bars.barStart(bar + i), Chord((key + up) % 12, type)) } }
    val kept = chords.filter { it.beat < from - Eps || it.beat > to - Eps }
    val resumed = if (after == null || kept.any { abs(it.beat - to) < Eps }) emptyList() else listOf(ChordChange(to, after.chord))
    return copy(chords = (kept + new.filterIndexed { i, c -> i == 0 || c.chord != new[i - 1].chord } + resumed).sortedBy { it.beat })
}
