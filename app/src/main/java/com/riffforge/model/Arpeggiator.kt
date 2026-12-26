package com.riffforge.model

import kotlinx.serialization.Serializable
import kotlin.math.floor
import kotlin.math.max

/*
 * An arpeggiator plays the notes held on a track one after another. The regions keep the chords; what is made of
 * them is worked out in [flatten], so the engine, export and other devices all get the same. Keys played by hand
 * are arpeggiated by the same rules in cpp/core/Arp.h.
 */

/** Ordinals are shared with cpp/core/Arp.h, and names are saved in projects. Append only. */
enum class ArpOrder(val label: String) { Up("Up"), Down("Down"), UpDown("Up and down"), Random("Random"), AsPlayed("As played"), Chord("Whole chord") }
enum class ArpRate(val label: String, val beats: Double) {
    Quarter("1/4", 1.0), QuarterT("1/4 T", 2.0 / 3), Eighth("1/8", 0.5), EighthT("1/8 T", 1.0 / 3),
    Sixteenth("1/16", 0.25), SixteenthT("1/16 T", 1.0 / 6), ThirtySecond("1/32", 0.125),
}

@Serializable
data class Arpeggiator(
    val on: Boolean = true, val order: ArpOrder = ArpOrder.Up, val rate: ArpRate = ArpRate.Sixteenth, val octaves: Int = 1,
    /** How much of each step sounds, in percent. */
    val gate: Int = 80,
    /** Where every other step falls between its neighbours, in percent: 50 is even. */
    val swing: Int = 50,
    /** Keys played by hand go on sounding until others are played. */
    val latch: Boolean = false,
) {
    /** As ArpSetting::decode reads it. */
    fun encode() = if (!on) 0 else 1 or (order.ordinal shl 1) or (rate.ordinal shl 4) or ((octaves.coerceIn(1, 4) - 1) shl 7) or (gate.coerceIn(5, 100) shl 9) or (swing.coerceIn(50, 75) shl 16)

    fun at(k: Long) = k * rate.beats + if (k and 1L == 1L) rate.beats * (2 * swing.coerceIn(50, 75) / 100.0 - 1) else 0.0

    /** The first step at or after [beat]. */
    fun next(beat: Double): Long { var k = floor(beat / rate.beats).toLong() - 1; while (at(k) < beat - 1e-9) k++; return k }

    /** Which of [n] notes, counted through the octaves, is played [i] steps after the keys went down, on step [k] of the song. */
    fun pick(n: Int, i: Long, k: Long): Int {
        if (n <= 1) return 0
        val m = (i % n).toInt()
        return when (order) {
            ArpOrder.Down -> n - 1 - m
            ArpOrder.UpDown -> (i % (2 * n - 2)).toInt().let { if (it < n) it else 2 * n - 2 - it }
            ArpOrder.Random -> { var h = k.toInt() * 0x9E3779B1.toInt(); h = h xor (h ushr 15); h *= 0x85EBCA77.toInt(); h = h xor (h ushr 13); (h.toUInt() % n.toUInt()).toInt() }
            else -> m
        }
    }

    /** What sounds on a step: [keys] in the order they went down. */
    fun step(keys: List<Note>, i: Long, k: Long): List<Note> {
        fun up(n: Note, octave: Int) = if (octave == 0 || n.pitch + 12 * octave > 127) n else n.copy(pitch = n.pitch + 12 * octave, string = null)
        if (order == ArpOrder.Chord) return keys.map { up(it, (i % octaves).toInt()) }
        val from = if (order == ArpOrder.AsPlayed) keys else keys.sortedBy { it.pitch }
        val which = pick(keys.size * octaves, i, k)
        return listOf(up(from[which % keys.size], which / keys.size))
    }
}

val Track.arping get() = arp?.takeIf { it.on && instrument.hasNotes }

/** Notes held in song time, as the arpeggiator plays them. A note a little late for a step still counts as held on it. */
fun Arpeggiator.play(written: List<Note>): List<Note> {
    val notes = written.sortedWith(compareBy({ it.start }, { it.pitch }))
    val out = ArrayList<Note>()
    val keys = ArrayList<Note>()
    val late = rate.beats * 0.25
    var coming = 0; var i = 0L; var k = 0L; var until = Double.NEGATIVE_INFINITY
    while (true) {
        if (keys.isEmpty()) { val n = notes.getOrNull(coming) ?: break; k = max(k, next(n.start - late)) }
        while (coming < notes.size && notes[coming].start <= at(k) + late + 1e-9) {
            val n = notes[coming++]
            // All keys were up: it begins again.
            if (n.start >= until - 1e-6) { keys.clear(); i = 0 }
            keys.removeAll { it.pitch == n.pitch }
            keys += n
            until = max(until, n.end)
        }
        keys.removeAll { it.end <= at(k) + 1e-6 }
        if (keys.isNotEmpty()) {
            val start = max(at(k), keys.minOf { it.start })
            val end = max(at(k) + (at(k + 1) - at(k)) * gate / 100, start + 0.02 * rate.beats)
            step(keys, i, k).forEach { out += it.copy(start = start, length = end - start) }
            i++
        }
        k++
    }
    return out
}

/** The track with everything it is heard to play written out as one region, or itself if there is no arpeggiator. */
internal fun Track.arpeggiated(): Track {
    val arp = arping ?: return this
    if (regions.none { it.notes.isNotEmpty() }) return this
    val held = sounding.flatMap { r -> r.notes.filter { !it.muted && it.start < r.length - 1e-6 }.map { it.copy(start = r.start + it.start, length = minOf(it.end, r.length) - it.start) } }
    val played = arp.play(held).mapIndexed { i, n -> n.copy(id = i.toLong()) }
    return copy(regions = listOf(Region(0, 0.0, (played.maxOfOrNull { it.end } ?: 0.0) + 1, played)))
}

/** Replaces the chords in the track's regions with what the arpeggiator makes of them, and turns it off. */
fun Project.writeArpeggio(trackId: Long): Project {
    val t = track(trackId) ?: return this
    val arp = t.arping ?: return this
    val flat = t.regions.filter { it.isFolder }.fold(this) { p, r -> p.flattenTakes(r.id) }
    var next = flat.nextId
    fun Region.written(song: Double) = copy(
        session = null, pattern = null, motion = null,
        notes = arp.play(notes.filter { !it.muted && it.start < length }.map { it.copy(start = it.start + song, length = minOf(it.end, length) - it.start) })
            .map { it.copy(id = next++, start = it.start - song) }.filter { it.start < length - 1e-6 },
    )
    return flat.updateTrack(trackId) { x ->
        x.copy(arp = arp.copy(on = false), regions = x.regions.map { it.written(it.start) }, cells = x.cells.map { c -> if (c.region.isFolder) c else c.copy(region = c.region.written(0.0)) })
    }.copy(nextId = next)
}

/** Decides which keys to let go of when they are to go on sounding by themselves. Safe from any thread. */
class Latch {
    private val down = HashSet<Int>()
    private val kept = LinkedHashSet<Int>()
    /** A key goes down. Returns those that stop now. */
    @Synchronized fun press(pitch: Int): List<Int> {
        val old = if (down.isEmpty()) kept.toList().also { kept.clear() } else emptyList()
        kept -= pitch
        down += pitch
        return old
    }
    /** A key comes up. Returns whether it stops. */
    @Synchronized fun lift(pitch: Int, latched: Boolean): Boolean {
        if (!down.remove(pitch)) return pitch !in kept
        if (latched) kept += pitch
        return !latched
    }
    @Synchronized fun clear(): List<Int> = kept.toList().also { kept.clear() }
}
