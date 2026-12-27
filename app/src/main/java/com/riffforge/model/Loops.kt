package com.riffforge.model

import kotlin.math.abs
import kotlinx.serialization.Serializable

/**
 * A few bars of music with the sound it is played with, to put in any song. [region] starts at 0. Notes and audio in a [key] are moved to that of
 * the song; without one they stay as they are. An audio loop has Flex, so it follows the tempo as notes do.
 */
@Serializable
data class SongLoop(
    val name: String, val style: String, val region: Region, val instrument: Instrument, val effects: List<EffectSlot> = emptyList(), val synth: Map<SynthParam, Float> = emptyMap(),
    val key: SongKey? = null, val meter: TimeSignature = TimeSignature(4, 4), /** What its sound is called, if it is one of the app's. */ val sound: String? = null,
    val tuning: Tuning? = null, val samples: Map<Int, String> = emptyMap(), val zones: List<SampleZone> = emptyList(), val drums: Map<Int, DrumSound> = emptyMap(),
)

/** What a region is in, and how many semitones it has been moved to get there. It is moved again when the song changes key. */
@Serializable data class InKey(val key: SongKey, val moved: Int = 0)

/** How far to move music in this key for it to fit [to]. Minor music goes to the minor key that has the same notes as a major one, and the other way about. */
fun SongKey.shiftTo(to: SongKey): Int {
    val by = if (scale.isMinor == to.scale.isMinor) to.root - root
    else (0..11).maxWith(compareBy({ s -> scale.steps.count { root + it + s in to } }, { s -> -minOf(s, 12 - s) }))
    return by.mod(12).let { if (it > 6) it - 12 else it }
}

/** Where a note of this key goes in [to], [shift] semitones away: to the same step of the scale, if both are major or both are minor. */
private fun SongKey.move(pitch: Int, to: SongKey, shift: Int): Int {
    if (scale.isMinor != to.scale.isMinor || scale == to.scale) return pitch + shift
    val i = scale.steps.indexOf((pitch - root).mod(12))
    return if (i < 0) pitch + shift else pitch + shift + to.scale.steps[i] - scale.steps[i]
}

/** The key that music in this one is in after [shiftTo]. */
private fun SongKey.movedTo(to: SongKey, shift: Int) = if (scale.isMinor == to.scale.isMinor) to else copy(root = (root + shift).mod(12))

/** The region in the key of the song, or as near to it as it has to be. It never ends up more than half an octave from where it began. */
internal fun Region.inKeyOf(song: SongKey, tempo: TempoMap): Region {
    val now = inKey ?: return this
    var by = now.key.shiftTo(song)
    val total = (now.moved + by).let { if (it > 6) it - 12 else if (it < -5) it + 12 else it }
    by = total - now.moved
    if (session != null || motion != null) return this
    val to = InKey(now.key.movedTo(song, by), total)
    if (to == now) return this
    val moved = { n: Int -> now.key.move(n, song, by).let { if (it > 127) it - 12 else if (it < 0) it + 12 else it } }
    fun List<Note>.moved() = map { it.copy(pitch = moved(it.pitch), string = null) }
    return copy(
        notes = notes.moved(), pattern = pattern?.let { p -> p.copy(rows = p.rows.map { it.copy(pitch = moved(it.pitch)) }.distinctBy { it.pitch }) },
        clip = clip?.transposed(tempo, start, length, by), takes = takes.map { t -> t.copy(notes = t.notes.moved(), clip = t.clip?.transposed(tempo, start + t.start, t.length, by)) }, inKey = to,
    )
}

/** Audio played higher or lower, and as long as before. */
internal fun AudioClip.transposed(tempo: TempoMap, start: Double, length: Double, by: Int): AudioClip =
    if (by == 0) this else flexed(tempo, start, length, FlexMode.Polyphonic).let { c -> c.copy(flex = c.flex!!.copy(transpose = (c.flex.transpose + by).coerceIn(-MaxTranspose, MaxTranspose))) }

/** Of audio, in semitones. */
const val MaxTranspose = 24

/** Changes the key of the song, and with it every region that follows it. */
fun Project.withKey(k: SongKey?): Project = if (k == null) copy(key = null) else copy(key = k, tracks = tracks.map { t -> if (t.instrument.isKit) t else t.mapMaterial { it.inKeyOf(k, tempo) } })

/** Whether a region is moved when the song changes key. What it is in now is the key of the song. */
fun Project.followKey(id: Long, on: Boolean): Project = updateRegion(id) { it.copy(inKey = if (on) key?.let(::InKey) else null) }

/** The loop as this song would play it: in its key, and where the instrument can reach. */
fun Project.suited(l: SongLoop): Region {
    var r = l.region.copy(id = 0, start = 0.0, name = l.name, inKey = l.key?.let(::InKey))
    if (key != null) r = r.inKeyOf(key, tempo)
    if (l.instrument.isKit || r.notes.isEmpty()) return r
    val range = l.instrument.reach
    val by = if (r.notes.minOf { it.pitch } < range.first && r.notes.maxOf { it.pitch } + 12 <= range.last) 12 else if (r.notes.maxOf { it.pitch } > range.last && r.notes.minOf { it.pitch } - 12 >= range.first) -12 else 0
    return if (by == 0) r else r.copy(notes = r.notes.map { it.copy(pitch = it.pitch + by) })
}

/** What an instrument can play as it is first tuned. */
private val Instrument.reach: IntRange get() = if (isStringed) Track(0, 0, "", this).strings.let { it.min()..it.max() + 20 } else 21..108

/** Whether a loop can go on a track that is there, to be played with the sound the track has. */
fun Track.takes(l: SongLoop) = if (l.region.clip != null) instrument == Instrument.Audio else instrument.hasNotes && instrument.isKit == l.instrument.isKit

/** A track to play a loop on, as [addTrack] makes one. */
private fun Project.addTrackFor(l: SongLoop): Project {
    val with = addTrack(l.instrument, l.name.take(40), l.effects)
    return if (with === this) this else with.updateTrack(with.tracks.last().id) { it.copy(synth = l.synth, customTuning = l.tuning, samples = l.samples, zones = l.zones, drums = l.drums) }
}

/** A song without a key gets one with its first loop: what its notes look like or, without any, the loop's own. */
private fun Project.keyedFor(l: SongLoop) = if (key != null || l.key == null) this else copy(key = likelyKey() ?: l.key)

/** Puts a loop in the song at [start], so many [times], on a track or on a new one. Without room for a track nothing changes. */
fun Project.addLoop(l: SongLoop, start: Double, times: Int, on: Long? = null): Project {
    val before = keyedFor(l)
    val p = if (on == null) before.addTrackFor(l) else before
    if (on == null && p === before) return this
    val t = (if (on == null) p.tracks.last() else p.track(on)) ?: return this
    val r = p.suited(l).fitting(t)
    var next = p.nextId
    val all = List(times) { i -> r.reissued { next++ }.copy(start = start + i * r.length) }
    return p.updateTrack(t.id) { it.copy(regions = it.regions + all) }.copy(nextId = next)
}

/** Drums that the kit does not have go to the nearest it has. */
private fun Region.fitting(t: Track) = if (t.instrument.isKit && pattern != null) copy(pattern = pattern.on(t.instrument)) else this

fun Project.loopToCell(l: SongLoop, trackId: Long, scene: Long): Project = track(trackId)?.takeIf { it.takes(l) }?.let { t -> keyedFor(l).let { it.putCell(trackId, scene, it.suited(l).fitting(t)) } } ?: this

/** The song while a loop is tried out on beat [at]: with it on a track of its own up to the end, or [alone] and going round. */
fun Project.trying(l: SongLoop, at: Double, alone: Boolean): Project {
    val base = if (alone && tracks.size >= MaxTracks) copy(tracks = emptyList()) else this
    val times = if (alone) 1 else ((maxOf(end, at) + 64 - at) / l.region.length).toInt().coerceIn(1, 400)
    val with = base.addLoop(l, at, times)
    if (with === base) return this
    val new = with.tracks.last().copy(soloed = tracks.any { it.soloed })
    return if (alone) with.copy(tracks = listOf(new), loopOn = true, loopStart = at, loopEnd = at + l.region.length).refreshed() else with.copy(tracks = tracks + new).refreshed(this)
}

/** Makes a loop of a region: what is heard of it, as it sounds on its track. With [follow] it is in the key of the song. */
fun Project.loopOf(id: Long, name: String, style: String, follow: Boolean): SongLoop? {
    val r = regionOf(id) ?: return null
    val t = tracks.find { x -> x.regions.any { it.id == id } || x.cells.any { it.region.id == id } } ?: return null
    val plain = r.copy(
        id = 0, start = 0.0, session = null, motion = null, takes = emptyList(), comp = emptyList(), muted = false, name = null, color = null, inKey = null,
        notes = if (r.pattern != null) emptyList() else r.notes.filter { it.start < r.length }.map { it.copy(id = 0) }, clip = r.clip?.flexed(tempo, r.start, r.length, FlexMode.Polyphonic),
    )
    return SongLoop(
        name, style, plain, t.instrument, t.effects.map { if (it.type.keyed) it.copy(values = it.values - SidechainParam) else it }, t.synth, (r.inKey?.key ?: key).takeIf { follow && !t.instrument.isKit },
        bars.signature(r.start), tuning = t.currentTuning.takeIf { t.instrument.isStringed }, samples = t.samples, zones = t.zones, drums = t.drums,
    )
}

/** Makes a loop of an audio file that lasts so many [beats]. */
fun audioLoop(name: String, style: String, file: String, seconds: Double, beats: Double, mode: FlexMode, key: SongKey?, meter: TimeSignature) =
    SongLoop(name, style, Region(0, 0.0, beats, clip = AudioClip(file, flex = Flex(mode, listOf(FlexMarker(0.0, 0.0), FlexMarker(seconds, beats))))), Instrument.Audio, key = key, meter = meter)

/** How many beats a recording probably lasts: as its name says, or else whole bars at a tempo near that of the song. */
fun guessBeats(name: String, seconds: Double, bpm: Double, bar: Double): Double {
    val told = Regex("(?<![0-9])([4-9][0-9]|1[0-9][0-9]|2[0-4][0-9])[ _-]?bpm", RegexOption.IGNORE_CASE).find(name)?.groupValues?.get(1)?.toDouble()
    val beats = seconds * (told ?: bpm) / 60
    if (told != null && abs(beats - Math.round(beats)) < 0.1) return maxOf(1.0, Math.round(beats).toDouble())
    return listOf(1, 2, 4, 8, 16, 32).minBy { abs(kotlin.math.ln(it * bar / beats)) } * bar
}

/** The key in the name of a file, as in "Bass Am 120bpm" or "piano_F#maj". */
fun guessKey(name: String): SongKey? = Regex("(?:^|[ _-])([A-G])([#b♯♭]?)[ _-]?(major|minor|maj|min|m)?(?=$|[ _.-])").findAll(name).lastOrNull()?.let { m ->
    val (letter, sign, kind) = m.destructured
    // A lone A is more likely a word.
    if (sign.isEmpty() && kind.isEmpty()) return null
    val root = mapOf('C' to 0, 'D' to 2, 'E' to 4, 'F' to 5, 'G' to 7, 'A' to 9, 'B' to 11).getValue(letter[0]) + when (sign) { "" -> 0; "#", "♯" -> 1; else -> -1 }
    SongKey(root.mod(12), if (kind == "m" || kind.startsWith("min")) Scale.Minor else Scale.Major)
}
