package com.riffforge.model

import kotlin.math.max
import kotlinx.serialization.Serializable

/** What a frozen track plays: [seconds] of audio from beat [start], in a file of the audio library that is not listed there. */
@Serializable
data class Frozen(val file: String, val start: Double, val seconds: Double)

/** What files of frozen tracks end in. */
const val FrozenEnding = ".frozen.wav"

/** The regions that are heard when a track is frozen. */
fun Track.toFreeze(): List<Region> = if (instrument.isTrack && instrument.hasAudio) regions.filter { !it.muted } else emptyList()

fun Project.freeze(id: Long, frozen: Frozen): Project = updateTrack(id) { it.copy(frozen = frozen) }
fun Project.unfreeze(ids: Collection<Long>): Project = copy(tracks = tracks.map { if (it.id in ids && it.frozen != null) it.copy(frozen = null) else it })
/** Without the files, which can always be made again. */
fun Project.unfrozen(): Project = if (tracks.none { it.frozen != null }) this else unfreeze(tracks.map { it.id })

/** The project as it is played: frozen tracks are a recording, with only their fader, pan, sends and output left to do. */
fun Project.withFrozen(): Project = if (tracks.none { it.frozen != null }) this else copy(tracks = tracks.map { t ->
    val f = t.frozen ?: return@map t
    val length = max(MinNoteLength, tempo.beat(tempo.seconds(f.start) + f.seconds) - f.start)
    Track(
        t.id, t.slot, t.name, Instrument.Audio, t.gain, t.pan, t.muted, t.soloed, output = t.output, sends = t.sends, preSends = t.preSends, stack = t.stack, autoMode = t.autoMode,
        regions = listOf(Region(-t.id, f.start, length, clip = AudioClip(f.file))), automation = t.automation.filter { it.isMix },
    )
})

/** The channels that the compressors of a track listen to. */
internal fun Track.listened(): List<Int> = effects.mapNotNull { e -> e.values[SidechainParam]?.takeIf { e.type == EffectType.Compressor }?.let { it.toInt() - 1 } }

/** Everything about a track that is in its file. */
private fun Track.sounding() = copy(
    frozen = null, name = "", color = null, gain = 1f, pan = 0f, muted = false, soloed = false, output = null, sends = emptyMap(), preSends = emptySet(), stack = null, cells = emptyList(), input = AudioInput(),
    autoMode = AutoMode.Read, regionKind = RegionKind.Midi, automation = automation.filter { !it.isMix }, regions = regions.filter { !it.muted }.map { it.copy(name = null, color = null) },
)
private fun Project.behind(t: Track): List<Any?> = listOf(bpm, timeSignature, tempoChanges, meterChanges, t.sounding()) +
    t.listened().map { slot -> tracks.find { it.slot == slot }?.copy(frozen = null, name = "", color = null, cells = emptyList()) }

/** Whether a track would still sound as it did in [old], up to its fader. */
fun Project.soundsAs(old: Project, id: Long): Boolean {
    val now = track(id) ?: return false; val then = old.track(id) ?: return false
    return behind(now) == old.behind(then)
}

/** After an edit: tracks whose files no longer say what they would play are not frozen any more. */
fun Project.thawed(old: Project): Project {
    val stale = tracks.filter { t -> t.frozen != null && old.track(t.id)?.frozen == t.frozen && !soundsAs(old, t.id) }.map { it.id }
    return if (stale.isEmpty()) this else unfreeze(stale)
}
