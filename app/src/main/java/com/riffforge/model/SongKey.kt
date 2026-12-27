package com.riffforge.model

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** What the song is in. It changes nothing that is played: editors point out its notes, and tools that need a key begin with it. */
@Serializable data class SongKey(val root: Int, val scale: Scale = Scale.Major) {
    operator fun contains(pitch: Int) = (pitch - root).mod(12) in scale.steps
    val name get() = "${PitchNames[root]} ${scale.label.lowercase()}"
    /** For where there is little room. */
    val short get() = PitchNames[root] + when (scale) {
        Scale.Major -> ""; Scale.Minor, Scale.HarmonicMinor, Scale.MelodicMinor -> "m"; Scale.PhrygianDominant -> " phr"; else -> " " + scale.label.take(3).lowercase()
    }
    /** The nearest pitch of the scale, the lower of two. */
    fun nearest(pitch: Int): Int = (0..127).filter { it in this }.minBy { abs(it - pitch) * 2 + if (it > pitch) 1 else 0 }
}

/** The pitches to give a row when only the scale is shown: its own, and those that [used] already have notes. */
fun SongKey.rows(used: Collection<Int>): List<Int> { val have = used.toSet(); return (0..127).filter { it in this || it in have } }

/** Moves notes that are outside the key to the nearest pitch in it. */
fun Project.fitToKey(regionId: Long, ids: Set<Long>): Project = key?.let { k -> mapNotes(regionId, ids) { if (it.pitch in k) it else it.copy(pitch = k.nearest(it.pitch)) } } ?: this

// How well each step above the root suits a major and a minor key, after Krumhansl and Kessler.
private val MajorProfile = doubleArrayOf(6.35, 2.23, 3.48, 2.33, 4.38, 4.09, 2.52, 5.19, 2.39, 3.66, 2.29, 2.88)
private val MinorProfile = doubleArrayOf(6.33, 2.68, 3.52, 5.38, 2.60, 3.53, 2.54, 4.75, 3.98, 2.69, 3.34, 3.17)

/** The major or minor key the notes of the song most look like, by how long each sounds. Null with too few to tell. */
fun Project.likelyKey(): SongKey? {
    val heard = DoubleArray(12); var count = 0
    tracks.filter { !it.instrument.isKit }.forEach { t -> t.regions.forEach { r -> r.notes.forEach { n -> if (!n.muted && n.start < r.length) { heard[n.pitch % 12] += min(4.0, max(0.1, n.length)); count++ } } } }
    if (count < 8 || heard.count { it > 0 } < 4) return null
    fun likeness(profile: DoubleArray, root: Int): Double {
        val a = heard.average(); val b = profile.average(); var ab = 0.0; var aa = 0.0; var bb = 0.0
        for (i in 0..11) { val x = heard[(root + i) % 12] - a; val y = profile[i] - b; ab += x * y; aa += x * x; bb += y * y }
        return ab / sqrt(max(1e-12, aa * bb))
    }
    return (0..11).flatMap { k -> listOf(SongKey(k, Scale.Major) to likeness(MajorProfile, k), SongKey(k, Scale.Minor) to likeness(MinorProfile, k)) }.maxBy { it.second }.first
}
