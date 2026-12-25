package com.riffforge.model

import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

data class ParamSpec(val name: String, val unit: String = "", val log: Boolean = false, val choices: List<String>? = null,
    /** Has a control of its own instead of a knob. */
    val special: Boolean = false,
) {
    val automatable get() = choices == null && !special

    fun format(v: Float): String = when {
        choices != null -> choices[v.roundToInt().coerceIn(choices.indices)]
        unit == "Hz" && v >= 1000 -> "%.1f kHz".format(v / 1000)
        unit == "ms" && v >= 1000 -> "%.1f s".format(v / 1000)
        unit == "ms" && v < 10 -> "%.1f ms".format(v)
        unit == "dB" -> "%+.1f dB".format(v)
        unit == "oct" -> "%+.1f oct".format(v)
        unit == ":1" -> "%.1f:1".format(v)
        unit == "" -> "%.1f".format(v)
        unit == "Hz" && v < 20 -> "%.2f Hz".format(v)
        else -> "${v.roundToInt()} $unit"
    }
}

/**
 * Lists that the enums of settings need. They cannot be at the top level of a file that also uses those enums: whichever
 * of the two was loaded first would find the other half made, and a saved project may well load the enum first.
 */
internal object Choices {
    /** How long a sweep takes; the knob is used if it is free. */
    val Sweeps = listOf("Free", "1/1", "1/2", "1/4", "1/8", "1/8 T", "1/16")
    val Waves = listOf("Sine", "Triangle", "Saw", "Square")
    val LfoWaves = listOf("Sine", "Triangle", "Square", "Ramp", "Random")
    val LfoTargets = listOf("Pitch", "Cutoff", "Volume", "Pulse width", "Osc 2 pitch", "FM", "Pan")
}

/** Ordinals and parameter order are shared with cpp/core/Fx.h, which also owns the ranges. Append only. */
enum class EffectType(val label: String, val params: List<ParamSpec>) {
    Gate("Noise Gate", listOf(ParamSpec("Threshold", "dB"), ParamSpec("Release", "ms", log = true))),
    Compressor("Compressor", listOf(
        ParamSpec("Threshold", "dB"), ParamSpec("Ratio", ":1", log = true), ParamSpec("Attack", "ms", log = true),
        ParamSpec("Release", "ms", log = true), ParamSpec("Make-up", "dB"), ParamSpec("Mix", "%"),
        ParamSpec("Sidechain", special = true), ParamSpec("Sidechain hears", choices = listOf("Everything", "Lows only")),
    )),
    Overdrive("Overdrive", listOf(ParamSpec("Drive", "%"), ParamSpec("Tone", "%"), ParamSpec("Level", "dB"))),
    Amp("Amp", listOf(
        ParamSpec("Gain"), ParamSpec("Bass"), ParamSpec("Mid"), ParamSpec("Treble"), ParamSpec("Presence"), ParamSpec("Level", "dB"),
        ParamSpec("Channel", choices = listOf("Clean", "Crunch", "Modern")), ParamSpec("Cabinet", choices = listOf("Off", "4x12")),
    )),
    Eq("Channel EQ", listOf(
        ParamSpec("Low cut", "Hz", log = true), ParamSpec("Low", "dB"), ParamSpec("Lo-mid freq", "Hz", log = true), ParamSpec("Lo-mid", "dB"),
        ParamSpec("Hi-mid freq", "Hz", log = true), ParamSpec("Hi-mid", "dB"), ParamSpec("High", "dB"), ParamSpec("High cut", "Hz", log = true),
    )),
    Chorus("Chorus", listOf(ParamSpec("Rate", "Hz", log = true), ParamSpec("Depth", "%"), ParamSpec("Mix", "%"))),
    Delay("Tape Delay", listOf(
        ParamSpec("Time", choices = listOf("1/16", "1/8 T", "1/8", "1/8 .", "1/4", "1/2")),
        ParamSpec("Feedback", "%"), ParamSpec("Tone", "%"), ParamSpec("Mix", "%"),
    )),
    Reverb("Reverb", listOf(ParamSpec("Size", "%"), ParamSpec("Damping", "%"), ParamSpec("Pre-delay", "ms"), ParamSpec("Mix", "%"))),
    Neural("Neural Amp", listOf(
        ParamSpec("Input", "dB"), ParamSpec("Bass"), ParamSpec("Mid"), ParamSpec("Treble"), ParamSpec("Presence"), ParamSpec("Level", "dB"),
        ParamSpec("Image", choices = listOf("Mono", "Stereo")), ParamSpec("Cabinet", choices = listOf("Off", "4x12", "IR file")),
    )),
    Limiter("Limiter", listOf(ParamSpec("Gain", "dB"), ParamSpec("Ceiling", "dB"), ParamSpec("Release", "ms", log = true))),
    Multiband("Multiband Comp", listOf(
        ParamSpec("Low thresh.", "dB"), ParamSpec("Mid thresh.", "dB"), ParamSpec("High thresh.", "dB"), ParamSpec("Ratio", ":1", log = true),
        ParamSpec("Low to mid", "Hz", log = true), ParamSpec("Mid to high", "Hz", log = true), ParamSpec("Make-up", "dB"), ParamSpec("Mix", "%"),
    )),
    DeEsser("De-esser", listOf(ParamSpec("Frequency", "Hz", log = true), ParamSpec("Threshold", "dB"), ParamSpec("Range", "dB"), ParamSpec("Hear", choices = listOf("Result", "What is cut")))),
    Phaser("Phaser", listOf(ParamSpec("Rate", "Hz", log = true), ParamSpec("Depth", "%"), ParamSpec("Feedback", "%"), ParamSpec("Mix", "%"), ParamSpec("Stages", choices = listOf("4", "6", "8", "12")))),
    Flanger("Flanger", listOf(ParamSpec("Rate", "Hz", log = true), ParamSpec("Depth", "%"), ParamSpec("Feedback", "%"), ParamSpec("Mix", "%"))),
    Tremolo("Tremolo", listOf(
        ParamSpec("Rate", "Hz", log = true), ParamSpec("Depth", "%"), ParamSpec("Sync", choices = Choices.Sweeps),
        ParamSpec("Shape", choices = listOf("Sine", "Triangle", "Square", "Ramp")), ParamSpec("Image", choices = listOf("Together", "Side to side")),
    )),
    Filter("Auto Filter", listOf(
        ParamSpec("Cutoff", "Hz", log = true), ParamSpec("Resonance", "%"), ParamSpec("Envelope", "%"), ParamSpec("LFO depth", "%"), ParamSpec("Rate", "Hz", log = true), ParamSpec("Mix", "%"),
        ParamSpec("Sync", choices = Choices.Sweeps), ParamSpec("Type", choices = listOf("Low pass", "Band pass", "High pass")),
    )),
    Crusher("Bitcrusher", listOf(ParamSpec("Drive", "dB"), ParamSpec("Bits"), ParamSpec("Downsample", "×", log = true), ParamSpec("Mix", "%"))),
    Image("Stereo Image", listOf(ParamSpec("Width", "%"), ParamSpec("Spread", "%"), ParamSpec("Mono below", "Hz", log = true)));

    /** Whether it turns the level down, by an amount worth showing. */
    val reduces get() = this == Compressor || this == Limiter || this == Multiband || this == DeEsser
}

/** The engine packs a chain into 64 bits, one byte per insert. */
const val MaxInserts = 8
const val NeuralCabinet = 7
/** [EffectType.Compressor]: 0 listens to its own channel, otherwise to track slot + 1, before that track's effects. */
const val SidechainParam = 6
const val StarterCapture = "Example High Gain A1.nam"

/** One insert. [values] holds only knobs the user or a preset moved; the rest use engine defaults. */
@Serializable
data class EffectSlot(
    val type: EffectType, val bypassed: Boolean = false, val values: Map<Int, Float> = emptyMap(),
    /** [EffectType.Neural] only: file names in the capture library. */
    val capture: String? = null, val impulse: String? = null,
)

data class ChainPreset(val name: String, val instruments: Set<Instrument>, val effects: List<EffectSlot>)

internal fun fx(type: EffectType, vararg v: Pair<Int, Number>) = EffectSlot(type, values = v.associate { it.first to it.second.toFloat() })
private val Synths = setOf(Instrument.ElectricPiano, Instrument.Lead, Instrument.Pad, Instrument.Pluck, Instrument.DrawbarOrgan, Instrument.Synth, Instrument.Sampler)
private val Pianos = setOf(Instrument.Piano, Instrument.UprightPiano)
private val Orchestra = setOf(
    Instrument.Strings, Instrument.Pizzicato, Instrument.Violin, Instrument.Trumpet, Instrument.Trombone, Instrument.FrenchHorn, Instrument.Tuba,
    Instrument.Flute, Instrument.Clarinet, Instrument.Oboe, Instrument.Bassoon, Instrument.Harp, Instrument.Marimba, Instrument.Glockenspiel,
)
private val Drumming = Instrument.entries.filter { it.isKit }.toSet()
private val Basses = Instrument.entries.filter { it.isBass }.toSet()
private val Mixing = setOf(Instrument.Bus, Instrument.Master)

val ChainPresets = listOf(
    ChainPreset("Modern Metal Rhythm", setOf(Instrument.Guitar, Instrument.Audio), listOf(
        fx(EffectType.Gate, 0 to -50), fx(EffectType.Overdrive, 0 to 20, 1 to 60, 2 to 4),
        fx(EffectType.Amp, 0 to 6.5, 1 to 5.5, 2 to 4.5, 3 to 5.5, 4 to 5.5), fx(EffectType.Eq, 0 to 70, 2 to 350, 3 to -2),
    )),
    ChainPreset("Neural High Gain", setOf(Instrument.Guitar, Instrument.Audio), listOf(
        fx(EffectType.Gate, 0 to -50), fx(EffectType.Overdrive, 0 to 15, 1 to 60, 2 to 0),
        fx(EffectType.Neural).copy(capture = StarterCapture), fx(EffectType.Eq, 0 to 70, 2 to 350, 3 to -2),
    )),
    ChainPreset("Doom Wall", setOf(Instrument.Guitar), listOf(
        fx(EffectType.Amp, 0 to 9, 1 to 7.5, 2 to 6, 3 to 3.5, 4 to 4), fx(EffectType.Reverb, 0 to 60, 3 to 14),
    )),
    ChainPreset("Soaring Lead", setOf(Instrument.Guitar, Instrument.Lead), listOf(
        fx(EffectType.Compressor, 0 to -24), fx(EffectType.Overdrive, 0 to 35), fx(EffectType.Amp, 0 to 6, 2 to 7, 3 to 5),
        fx(EffectType.Delay, 0 to 3, 1 to 40, 3 to 28), fx(EffectType.Reverb, 0 to 55, 3 to 22),
    )),
    ChainPreset("Crunch", setOf(Instrument.Guitar), listOf(fx(EffectType.Amp, 0 to 5, 6 to 1), fx(EffectType.Reverb, 0 to 30, 3 to 10))),
    ChainPreset("Glass Clean", setOf(Instrument.Guitar, Instrument.Audio), listOf(
        fx(EffectType.Compressor, 0 to -26, 1 to 3, 4 to 5), fx(EffectType.Amp, 0 to 3, 2 to 4, 3 to 6.5, 6 to 0, 5 to 0),
        fx(EffectType.Chorus, 0 to 0.6, 2 to 45), fx(EffectType.Reverb, 0 to 65, 3 to 30),
    )),
    ChainPreset("Growl Bass", setOf(Instrument.Bass, Instrument.SynthBass), listOf(
        fx(EffectType.Compressor, 0 to -22, 1 to 5, 4 to 4), fx(EffectType.Overdrive, 0 to 30, 1 to 45, 2 to 0),
        fx(EffectType.Eq, 1 to 3, 2 to 500, 3 to -3, 7 to 6000),
    )),
    ChainPreset("Clean Bass", Basses, listOf(fx(EffectType.Compressor, 0 to -20, 4 to 4), fx(EffectType.Eq, 1 to 2, 7 to 5000))),
    ChainPreset("Natural Kit", Drumming, listOf(
        fx(EffectType.Compressor, 0 to -12, 1 to 2, 2 to 20, 3 to 120, 4 to 1), fx(EffectType.Reverb, 0 to 35, 1 to 50, 3 to 8),
    )),
    ChainPreset("Punchy Metal Kit", Drumming, listOf(
        fx(EffectType.Compressor, 0 to -14, 1 to 4, 2 to 12, 3 to 90, 4 to 2), fx(EffectType.Eq, 2 to 380, 3 to -2, 4 to 3500, 5 to 1.5, 6 to 1),
        fx(EffectType.Reverb, 0 to 30, 1 to 45, 3 to 10),
    )),
    ChainPreset("Huge Room Kit", Drumming, listOf(
        fx(EffectType.Reverb, 0 to 58, 1 to 25, 3 to 28), fx(EffectType.Compressor, 0 to -22, 1 to 6, 2 to 20, 4 to 5),
    )),
    ChainPreset("Concert Grand", Pianos, listOf(fx(EffectType.Eq, 0 to 40, 6 to 2), fx(EffectType.Reverb, 0 to 55, 3 to 18))),
    ChainPreset("Chamber", Orchestra + Pianos + Instrument.NylonGuitar + Instrument.UprightBass, listOf(fx(EffectType.Reverb, 0 to 35, 1 to 55, 3 to 14))),
    ChainPreset("Concert Hall", Orchestra + Pianos + Instrument.NylonGuitar + Instrument.PipeOrgan, listOf(fx(EffectType.Reverb, 0 to 72, 1 to 45, 2 to 25, 3 to 26))),
    ChainPreset("Close and Warm", Orchestra + Pianos + Instrument.NylonGuitar + Instrument.UprightBass, listOf(
        fx(EffectType.Compressor, 0 to -20, 1 to 2.5, 4 to 2), fx(EffectType.Eq, 0 to 40, 1 to 1.5, 6 to -2),
    )),
    ChainPreset("Dusty Tape", Drumming + Pianos + Synths, listOf(
        fx(EffectType.Eq, 0 to 90, 6 to -4, 7 to 6500), fx(EffectType.Overdrive, 0 to 12, 1 to 35, 2 to 0), fx(EffectType.Compressor, 0 to -22, 1 to 4, 4 to 2),
    )),
    ChainPreset("Overdriven Organ", setOf(Instrument.DrawbarOrgan), listOf(
        fx(EffectType.Overdrive, 0 to 35, 1 to 45, 2 to -3), fx(EffectType.Chorus, 0 to 5.5, 1 to 25, 2 to 40), fx(EffectType.Reverb, 0 to 40, 3 to 14),
    )),
    ChainPreset("Echo Pluck", setOf(Instrument.Pluck, Instrument.Lead, Instrument.Marimba, Instrument.Glockenspiel), listOf(
        fx(EffectType.Delay, 0 to 3, 1 to 45, 3 to 30), fx(EffectType.Reverb, 0 to 60, 3 to 20),
    )),
    ChainPreset("Shared Reverb", Mixing, listOf(fx(EffectType.Eq, 0 to 200, 7 to 9000), fx(EffectType.Reverb, 0 to 60, 3 to 100))),
    ChainPreset("Parallel Crush", Mixing, listOf(fx(EffectType.Compressor, 0 to -34, 1 to 10, 2 to 2, 3 to 80, 4 to 10))),
    ChainPreset("Mix Glue", Mixing, listOf(fx(EffectType.Compressor, 0 to -14, 1 to 2, 2 to 30, 3 to 150, 4 to 1.5), fx(EffectType.Eq, 0 to 28, 6 to 1))),
    ChainPreset("Loud and Clean", setOf(Instrument.Master), listOf(
        fx(EffectType.Eq, 0 to 28), fx(EffectType.Multiband, 0 to -22, 1 to -20, 2 to -22, 3 to 1.8, 6 to 1), fx(EffectType.Limiter, 0 to 5, 1 to -1),
    )),
    ChainPreset("Safety Limiter", Mixing, listOf(fx(EffectType.Limiter))),
    ChainPreset("Clear Vocal", setOf(Instrument.Audio), listOf(
        fx(EffectType.Eq, 0 to 90, 4 to 3500, 5 to 1.5, 6 to 1.5), fx(EffectType.Compressor, 0 to -24, 1 to 3, 2 to 8, 4 to 4), fx(EffectType.DeEsser), fx(EffectType.Reverb, 0 to 45, 2 to 25, 3 to 12),
    )),
    ChainPreset("Lo-fi", Drumming + Pianos + Synths, listOf(fx(EffectType.Crusher, 1 to 10, 2 to 3, 3 to 60), fx(EffectType.Filter, 0 to 4500, 1 to 10, 3 to 0), fx(EffectType.Compressor, 0 to -22, 1 to 4, 4 to 2))),
    ChainPreset("Pulsing Synth", Synths, listOf(fx(EffectType.Filter, 0 to 900, 3 to 55, 6 to 4), fx(EffectType.Tremolo, 1 to 45, 2 to 4), fx(EffectType.Delay, 0 to 3, 3 to 22), fx(EffectType.Image))),
    ChainPreset("Auto Wah", setOf(Instrument.Guitar, Instrument.ElectricPiano, Instrument.Bass, Instrument.SynthBass), listOf(
        fx(EffectType.Filter, 0 to 350, 1 to 65, 2 to 60, 3 to 0, 7 to 1), fx(EffectType.Compressor, 4 to 4),
    )),
    ChainPreset("Seventies Phase", setOf(Instrument.Guitar, Instrument.ElectricPiano, Instrument.DrawbarOrgan), listOf(fx(EffectType.Phaser), fx(EffectType.Reverb, 0 to 45, 3 to 16))),
    ChainPreset("Dark Cinematic", Pianos + Synths + Orchestra, listOf(
        fx(EffectType.Eq, 6 to -8, 7 to 5000), fx(EffectType.Delay, 0 to 4, 3 to 20), fx(EffectType.Reverb, 0 to 80, 3 to 40),
    )),
    ChainPreset("Wide Space", Synths, listOf(fx(EffectType.Chorus, 2 to 45), fx(EffectType.Delay, 3 to 18), fx(EffectType.Reverb, 0 to 65, 3 to 28))),
)

/** A plug-in as it is first added: neutral settings, whatever the engine's own defaults suit. */
fun newEffect(type: EffectType) = when (type) {
    EffectType.Amp -> fx(type, 0 to 5, 6 to 1)
    EffectType.Neural -> fx(type).copy(capture = StarterCapture)
    else -> EffectSlot(type)
}

fun chainPreset(name: String) = ChainPresets.first { it.name == name }.effects
