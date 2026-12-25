package com.riffforge.model

import kotlinx.serialization.Serializable

/** What a piece of a kit can be set to. The order and the ranges are shared with cpp/core/Drum.h, and the names are saved in projects: append only. */
enum class DrumParam(val spec: ParamSpec, val min: Float, val max: Float, val default: Float) {
    Volume(ParamSpec("Volume", "dB"), -40f, 12f, 0f), Pan(ParamSpec("Pan"), -100f, 100f, 0f), Tune(ParamSpec("Tune", "st"), -24f, 24f, 0f),
    Length(ParamSpec("Length", "ms", log = true), 20f, 5000f, 5000f), Attack(ParamSpec("Attack", "dB"), -12f, 12f, 0f), Drive(ParamSpec("Drive", "%"), 0f, 100f, 0f),
    Low(ParamSpec("Low", "dB"), -18f, 18f, 0f), MidFreq(ParamSpec("Mid freq", "Hz", log = true), 150f, 8000f, 700f), Mid(ParamSpec("Mid", "dB"), -18f, 18f, 0f), High(ParamSpec("High", "dB"), -18f, 18f, 0f);

    fun format(v: Float) = when {
        this == Length && v >= max -> "Full"
        this == Pan -> v.toInt().let { if (it == 0) "Centre" else if (it < 0) "${-it} L" else "$it R" }
        this == Tune -> "%+.1f st".format(v)
        else -> spec.format(v)
    }
}

/** How the player has set one piece of a kit. */
@Serializable
data class DrumSound(
    /** Where its recording comes from. Null for the track's own kit. */
    val kit: Instrument? = null,
    /** Which piece of that kit it plays. Null for the one it is. */
    val piece: Int? = null,
    /** Only what is not at its default. */
    val values: Map<DrumParam, Float> = emptyMap(),
    val muted: Boolean = false,
) {
    operator fun get(p: DrumParam) = values[p] ?: p.default
    fun with(p: DrumParam, v: Float) = copy(values = if (v == p.default) values - p else values + (p to v.coerceIn(p.min, p.max)))
}

val Kits: List<Instrument> get() = Instrument.entries.filter { it.isKit }

/** The pieces a kit has recordings of. */
val Instrument.pieces: List<Int> get() = DrumNames.keys.filter { this == Instrument.DrumMachine || it !in MachineOnly }.sorted()
private val MachineOnly = setOf(39, 56)

val PadCounts = listOf(12, 16)
private val KitPads = listOf(49, 57, 52, 51, 42, 46, 48, 45, 36, 38, 41, 37, 44, 53, 47, 35)
private val MachinePads = listOf(49, 51, 56, 37, 42, 46, 50, 45, 36, 38, 39, 41, 44, 40, 47, 35)

/** The piece on each pad, from the top left. */
val Track.drumPads: List<Int> get() = pads.ifEmpty { standardPads.take(PadCounts.first()) }
private val Track.standardPads get() = if (instrument == Instrument.DrumMachine) MachinePads else KitPads

fun Track.withPad(index: Int, note: Int) = drumPads.let { all -> if (index in all.indices) copy(pads = all.mapIndexed { i, n -> if (i == index) note else n }) else this }
/** More pads bring pieces that are not on one yet. */
fun Track.withPadCount(count: Int): Track {
    val now = drumPads
    val more = (standardPads + instrument.pieces).filter { it !in now }.distinct().take((count - now.size).coerceAtLeast(0))
    return copy(pads = (now + more).take(count))
}

fun Track.drum(note: Int) = drums[note] ?: DrumSound()
fun Track.withDrum(note: Int, f: (DrumSound) -> DrumSound): Track = f(drum(note)).let { copy(drums = if (it == DrumSound()) drums - note else drums + (note to it)) }
/** Gives a piece another recording: one of a kit's, or a file. What else it is set to stays. */
fun Track.withRecording(note: Int, kit: Instrument, piece: Int): Track =
    copy(samples = samples - note).withDrum(note) { it.copy(kit = kit.takeIf { k -> k != instrument }, piece = piece.takeIf { kit != instrument || piece != note }) }
fun Track.withRecording(note: Int, file: String): Track = copy(samples = samples + (note to file)).withDrum(note) { it.copy(kit = null, piece = null) }
/** Back to how the kit has it. */
fun Track.withoutChanges(note: Int): Track = copy(samples = samples - note, drums = drums - note)

fun Track.changed(note: Int) = note in drums || note in samples

/** What a key of a kit is called: the sound the player gave it, or else the piece it is. */
fun Track.drumName(note: Int): String? = samples[note]?.removeSuffix(".wav") ?: DrumNames[drums[note]?.piece ?: note]

/** Every instrument whose recordings a track plays. */
val Track.sources: Set<Instrument> get() = setOf(instrument) + if (instrument.isKit) drums.values.mapNotNull { it.kit } else emptyList()
