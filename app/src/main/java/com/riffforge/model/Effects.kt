package com.riffforge.model

import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

data class ParamSpec(val name: String, val unit: String = "", val log: Boolean = false, val choices: List<String>? = null,
    /** Has a control of its own instead of a knob. */
    val special: Boolean = false,
    /** Moves in whole steps. */
    val whole: Boolean = false,
) {
    val automatable get() = choices == null && !special

    fun format(v: Float): String = when {
        choices != null -> choices[v.roundToInt().coerceIn(choices.indices)]
        unit == "Hz" && v >= 1000 -> "%.1f kHz".format(v / 1000)
        unit == "ms" && v >= 1000 -> "%.1f s".format(v / 1000)
        unit == "ms" && v < 10 -> "%.1f ms".format(v)
        unit == "dB" -> "%+.1f dB".format(v)
        unit == "oct" -> "%+.1f oct".format(v)
        unit == "note" -> noteName(v.roundToInt())
        unit == "steps" -> if (v.roundToInt() == 0) "Off" else "%+d".format(v.roundToInt())
        unit == "st" -> "%+d st".format(v.roundToInt())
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
    /** What there is besides letting a cut fall at 12 dB. */
    val Slopes = listOf("12 dB", "24 dB", "48 dB")
    val Dry = listOf("Kept", "Faded out")
    val Keys = listOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
    val Scales = listOf("All notes", "Major", "Minor", "Harmonic minor", "Major pentatonic", "Minor pentatonic", "Blues")
    val OffOn = listOf("Off", "On")
    /** Which each plug-in from another maker names in its own way. */
    val Knobs = List(16) { ParamSpec("Knob ${it + 1}") }
    val LfoTargets = listOf("Pitch", "Cutoff", "Volume", "Pulse width", "Osc 2 pitch", "FM", "Pan", "Position")
}

/** What a plug-in is for, as the menus group them. */
enum class EffectKind(val label: String) { Dynamics("Dynamics"), Drive("Amps and drive"), Eq("EQ and filters"), Modulation("Modulation"), Space("Delay and reverb"), Pitch("Pitch"), Tools("Metering and tools"), Hosted("From other makers") }

/** Knobs that belong together. */
class ParamGroup(val name: String, vararg val params: Int)

/** Ordinals and parameter order are shared with cpp/core/Fx.h, which also owns the ranges. Append only. */
enum class EffectType(val label: String, val kind: EffectKind, val params: List<ParamSpec>, val groups: List<ParamGroup> = emptyList()) {
    Gate("Noise Gate", EffectKind.Dynamics, listOf(
        ParamSpec("Threshold", "dB"), ParamSpec("Release", "ms", log = true), ParamSpec("Attack", "ms", log = true), ParamSpec("Hold", "ms"), ParamSpec("Floor", "dB"), ParamSpec("Key low cut", "Hz", log = true),
    ), listOf(ParamGroup("", 0, 2, 3, 1, 4, 5))),
    Compressor("Compressor", EffectKind.Dynamics, listOf(
        ParamSpec("Threshold", "dB"), ParamSpec("Ratio", ":1", log = true), ParamSpec("Attack", "ms", log = true),
        ParamSpec("Release", "ms", log = true), ParamSpec("Make-up", "dB"), ParamSpec("Mix", "%"),
        ParamSpec("Sidechain", special = true), ParamSpec("Key hears", choices = listOf("Everything", "Lows only")),
        ParamSpec("Knee", "dB"), ParamSpec("Detector", choices = listOf("Peak", "RMS")), ParamSpec("Style", choices = listOf("Clean", "Opto", "FET")),
        ParamSpec("Key low cut", "Hz", log = true), ParamSpec("Auto gain", choices = listOf("Off", "On")),
    ), listOf(ParamGroup("", 10, 0, 1, 8, 2, 3, 4, 5, 12), ParamGroup("What it listens to", SidechainParam, 9, 7, 11))),
    Overdrive("Overdrive", EffectKind.Drive, listOf(
        ParamSpec("Drive", "%"), ParamSpec("Tone", "%"), ParamSpec("Level", "dB"), ParamSpec("Pedal", choices = listOf("Screamer", "Blues", "Distortion", "Fuzz", "Big Fuzz")), ParamSpec("Mix", "%"),
    )),
    Amp("Amp", EffectKind.Drive, listOf(
        ParamSpec("Gain"), ParamSpec("Bass"), ParamSpec("Mid"), ParamSpec("Treble"), ParamSpec("Presence"), ParamSpec("Level", "dB"),
        ParamSpec("Channel", choices = listOf("Clean", "Crunch", "Modern", "British", "Bass")), ParamSpec("Cabinet", choices = listOf("Off", "4x12", "2x12", "1x12", "8x10")),
        ParamSpec("Depth", "dB"), ParamSpec("Sag", "%"), ParamSpec("Mic to edge", "%"),
    ), listOf(ParamGroup("Amp", 6, 0, 1, 2, 3, 4, 8, 9, 5), ParamGroup("Cabinet", 7, 10))),
    Eq("Channel EQ", EffectKind.Eq, listOf(
        ParamSpec("Low cut", "Hz", log = true), ParamSpec("Low", "dB"), ParamSpec("Lo-mid freq", "Hz", log = true), ParamSpec("Lo-mid", "dB"),
        ParamSpec("Hi-mid freq", "Hz", log = true), ParamSpec("Hi-mid", "dB"), ParamSpec("High", "dB"), ParamSpec("High cut", "Hz", log = true),
        ParamSpec("Low freq", "Hz", log = true), ParamSpec("High freq", "Hz", log = true), ParamSpec("Lo-mid Q", log = true), ParamSpec("Hi-mid Q", log = true),
        ParamSpec("Low slope", choices = Choices.Slopes), ParamSpec("High slope", choices = Choices.Slopes), ParamSpec("Level", "dB"),
    ), listOf(ParamGroup("Bands", 1, 8, 3, 2, 10, 5, 4, 11, 6, 9), ParamGroup("Cuts and level", 12, 13, 0, 7, 14))),
    Chorus("Chorus", EffectKind.Modulation, listOf(
        ParamSpec("Rate", "Hz", log = true), ParamSpec("Depth", "%"), ParamSpec("Mix", "%"), ParamSpec("Voices", choices = listOf("1", "2", "3")), ParamSpec("Width", "%"), ParamSpec("Low cut", "Hz", log = true), ParamSpec("Delay", "ms", log = true),
    )),
    Delay("Delay", EffectKind.Space, listOf(
        ParamSpec("Time", choices = listOf("1/16", "1/8 T", "1/8", "1/8 .", "1/4", "1/2", "1/16 T", "1/4 T", "1/4 .", "1/1")),
        ParamSpec("Feedback", "%"), ParamSpec("Tone", "%"), ParamSpec("Mix", "%"), ParamSpec("Kind", choices = listOf("Ping-pong", "Stereo", "Mono")), ParamSpec("Sync", choices = listOf("Song", "Free")),
        ParamSpec("Time", "ms", log = true), ParamSpec("Low cut", "Hz", log = true), ParamSpec("Wow", "%"), ParamSpec("Drive", "%"), ParamSpec("Duck", "%"), ParamSpec("Dry sound", choices = Choices.Dry),
    ), listOf(ParamGroup("", 4, 5, 0, 6, 1, 3, 11), ParamGroup("Sound of the echoes", 2, 7, 8, 9, 10))),
    Reverb("Reverb", EffectKind.Space, listOf(
        ParamSpec("Size", "%"), ParamSpec("Damping", "%"), ParamSpec("Pre-delay", "ms"), ParamSpec("Mix", "%"),
        ParamSpec("Kind", choices = listOf("Classic", "Room", "Hall", "Plate", "Spring", "Shimmer")), ParamSpec("Low cut", "Hz", log = true), ParamSpec("Width", "%"), ParamSpec("Movement", "%"),
        ParamSpec("Dry sound", choices = Choices.Dry), ParamSpec("Shimmer", "%"), ParamSpec("Freeze", choices = listOf("Off", "On")),
    ), listOf(ParamGroup("", 4, 0, 1, 2, 9, 3), ParamGroup("Finer", 5, 6, 7, 8, 10))),
    Neural("Neural Amp", EffectKind.Drive, listOf(
        ParamSpec("Input", "dB"), ParamSpec("Bass"), ParamSpec("Mid"), ParamSpec("Treble"), ParamSpec("Presence"), ParamSpec("Level", "dB"),
        ParamSpec("Image", choices = listOf("Mono", "Stereo")), ParamSpec("Cabinet", choices = listOf("Off", "4x12", "IR file", "2x12", "1x12", "8x10")),
    )),
    Limiter("Limiter", EffectKind.Dynamics, listOf(ParamSpec("Gain", "dB"), ParamSpec("Ceiling", "dB"), ParamSpec("Release", "ms", log = true), ParamSpec("Release", choices = listOf("As set", "Automatic")))),
    Multiband("Multiband Comp", EffectKind.Dynamics, listOf(
        ParamSpec("Low thresh.", "dB"), ParamSpec("Mid thresh.", "dB"), ParamSpec("High thresh.", "dB"), ParamSpec("Ratio", ":1", log = true),
        ParamSpec("Low to mid", "Hz", log = true), ParamSpec("Mid to high", "Hz", log = true), ParamSpec("Make-up", "dB"), ParamSpec("Mix", "%"),
        ParamSpec("Low level", "dB"), ParamSpec("Mid level", "dB"), ParamSpec("High level", "dB"), ParamSpec("Attack", "%", log = true), ParamSpec("Release", "%", log = true),
        ParamSpec("Hear", choices = listOf("Everything", "Low", "Mid", "High")),
    ), listOf(ParamGroup("Bands", 13, 0, 1, 2, 8, 9, 10, 4, 5), ParamGroup("All bands", 3, 11, 12, 6, 7))),
    DeEsser("De-esser", EffectKind.Dynamics, listOf(
        ParamSpec("Frequency", "Hz", log = true), ParamSpec("Threshold", "dB"), ParamSpec("Range", "dB"), ParamSpec("Hear", choices = listOf("Result", "What is cut")), ParamSpec("Turns down", choices = listOf("Highs", "Everything")),
    )),
    Phaser("Phaser", EffectKind.Modulation, listOf(
        ParamSpec("Rate", "Hz", log = true), ParamSpec("Depth", "%"), ParamSpec("Feedback", "%"), ParamSpec("Mix", "%"), ParamSpec("Stages", choices = listOf("4", "6", "8", "12")),
        ParamSpec("Sync", choices = Choices.Sweeps), ParamSpec("Centre", "Hz", log = true), ParamSpec("Stereo", "%"),
    )),
    Flanger("Flanger", EffectKind.Modulation, listOf(
        ParamSpec("Rate", "Hz", log = true), ParamSpec("Depth", "%"), ParamSpec("Feedback", "%"), ParamSpec("Mix", "%"), ParamSpec("Sync", choices = Choices.Sweeps), ParamSpec("Delay", "ms", log = true), ParamSpec("Stereo", "%"),
    )),
    Tremolo("Tremolo", EffectKind.Modulation, listOf(
        ParamSpec("Rate", "Hz", log = true), ParamSpec("Depth", "%"), ParamSpec("Sync", choices = Choices.Sweeps),
        ParamSpec("Shape", choices = listOf("Sine", "Triangle", "Square", "Ramp")), ParamSpec("Image", choices = listOf("Together", "Side to side")), ParamSpec("Moves", choices = listOf("Volume", "Lows against highs")),
    )),
    Filter("Auto Filter", EffectKind.Eq, listOf(
        ParamSpec("Cutoff", "Hz", log = true), ParamSpec("Resonance", "%"), ParamSpec("Envelope", "%"), ParamSpec("LFO depth", "%"), ParamSpec("Rate", "Hz", log = true), ParamSpec("Mix", "%"),
        ParamSpec("Sync", choices = Choices.Sweeps), ParamSpec("Type", choices = listOf("Low pass", "Band pass", "High pass", "Notch")),
        ParamSpec("Slope", choices = listOf("12 dB", "24 dB")), ParamSpec("Drive", "dB"), ParamSpec("Stereo", "%"), ParamSpec("Shape", choices = listOf("Sine", "Triangle", "Square", "Ramp")),
    ), listOf(ParamGroup("Filter", 7, 8, 0, 1, 9, 5), ParamGroup("Movement", 6, 11, 2, 3, 4, 10))),
    Crusher("Bitcrusher", EffectKind.Drive, listOf(ParamSpec("Drive", "dB"), ParamSpec("Bits"), ParamSpec("Downsample", "×", log = true), ParamSpec("Mix", "%"), ParamSpec("Tone", "Hz", log = true), ParamSpec("Jitter", "%"))),
    Image("Stereo Image", EffectKind.Tools, listOf(ParamSpec("Width", "%"), ParamSpec("Spread", "%"), ParamSpec("Mono below", "Hz", log = true))),
    Gain("Gain", EffectKind.Tools, listOf(
        ParamSpec("Gain", "dB"), ParamSpec("Balance", "%"), ParamSpec("Channels", choices = listOf("Stereo", "Swapped", "Mono", "Left only", "Right only")), ParamSpec("Invert", choices = listOf("Neither", "Left", "Right", "Both")), ParamSpec("Mute", choices = listOf("Off", "On")),
    )),
    Tuner("Tuner", EffectKind.Tools, listOf(ParamSpec("A4", "Hz"), ParamSpec("Output", choices = listOf("Heard", "Silent")))),
    Loudness("Loudness Meter", EffectKind.Tools, listOf(ParamSpec("Target", "LUFS"))),
    Saturator("Saturator", EffectKind.Drive, listOf(ParamSpec("Drive", "dB"), ParamSpec("Kind", choices = listOf("Tape", "Tube", "Transformer", "Clipper")), ParamSpec("Tone", "dB"), ParamSpec("Level", "dB"), ParamSpec("Mix", "%"))),
    Transient("Transient Shaper", EffectKind.Dynamics, listOf(ParamSpec("Attack", "%"), ParamSpec("Sustain", "%"), ParamSpec("Level", "dB"), ParamSpec("Mix", "%"))),
    Octaver("Octaver", EffectKind.Pitch, listOf(ParamSpec("1 down", "%"), ParamSpec("2 down", "%"), ParamSpec("1 up", "%"), ParamSpec("Dry", "%"), ParamSpec("Tone", "Hz", log = true))),
    PitchShift("Pitch Shifter", EffectKind.Pitch, listOf(
        ParamSpec("Shift", "st", whole = true), ParamSpec("Detune", "ct"), ParamSpec("Mix", "%"), ParamSpec("2nd voice", "st", whole = true), ParamSpec("2nd level", "%"), ParamSpec("Dry sound", choices = Choices.Dry),
    )),
    PitchCorrect("Pitch Correction", EffectKind.Pitch, listOf(
        ParamSpec("Key", choices = Choices.Keys), ParamSpec("Scale", choices = Choices.Scales),
        ParamSpec("Speed", "ms", log = true), ParamSpec("Amount", "%"), ParamSpec("A4", "Hz"),
    )),
    Rotary("Rotary Speaker", EffectKind.Modulation, listOf(ParamSpec("Speed", choices = listOf("Slow", "Fast", "Stopped")), ParamSpec("Drive", "%"), ParamSpec("Drum/horn", "%"), ParamSpec("Width", "%"), ParamSpec("Mix", "%"))),
    RingMod("Ring Modulator", EffectKind.Pitch, listOf(ParamSpec("Frequency", "Hz", log = true), ParamSpec("Kind", choices = listOf("Ring", "Shift up", "Shift down")), ParamSpec("Mix", "%"))),
    Exciter("Exciter", EffectKind.Eq, listOf(ParamSpec("Above", "Hz", log = true), ParamSpec("Amount", "%"), ParamSpec("Level", "%"), ParamSpec("Hear", choices = listOf("Result", "What is added")))),
    GraphicEq("Graphic EQ", EffectKind.Eq, listOf("31", "63", "125", "250", "500", "1k", "2k", "4k", "8k", "16k", "Level").map { ParamSpec(it, "dB") }),
    Convolution("Convolution Reverb", EffectKind.Space, listOf(
        ParamSpec("Mix", "%"), ParamSpec("Pre-delay", "ms"), ParamSpec("Length", "%"), ParamSpec("Low cut", "Hz", log = true), ParamSpec("High cut", "Hz", log = true),
        ParamSpec("Width", "%"), ParamSpec("Level", "dB"), ParamSpec("Dry sound", choices = Choices.Dry),
    )),
    DynamicEq("Dynamic EQ", EffectKind.Eq, listOf("Low", "Mid", "High").flatMap { listOf(
        ParamSpec("$it freq", "Hz", log = true), ParamSpec("$it Q", log = true), ParamSpec("$it thresh.", "dB"), ParamSpec("$it range", "dB"),
    ) } + listOf(ParamSpec("Attack", "ms", log = true), ParamSpec("Release", "ms", log = true), ParamSpec("Hear", choices = listOf("Everything", "Low", "Mid", "High"))),
        listOf(ParamGroup("", 14, 12, 13), ParamGroup("Low band", 0, 1, 2, 3), ParamGroup("Mid band", 4, 5, 6, 7), ParamGroup("High band", 8, 9, 10, 11))),
    MatchEq("Match EQ", EffectKind.Eq, List(MatchBands) { ParamSpec("Band ${it + 1}", "dB", special = true) } + listOf(ParamSpec("Amount", "%"), ParamSpec("Level", "dB"))),
    Spectral("Spectral", EffectKind.Tools, listOf(
        ParamSpec("Kind", choices = listOf("Freeze", "Blur", "Clean", "Whisper")), ParamSpec("Amount", "%"), ParamSpec("Hold", choices = Choices.OffOn), ParamSpec("Threshold", "dB"), ParamSpec("Mix", "%"),
    )),
    BeatRepeat("Beat Repeat", EffectKind.Modulation, listOf(
        ParamSpec("Length", choices = listOf("1/4", "1/8", "1/8 T", "1/16", "1/16 T", "1/32")), ParamSpec("Every", choices = listOf("1 beat", "2 beats", "4 beats", "8 beats", "16 beats")),
        ParamSpec("Starts at", choices = listOf("0/8", "1/8", "2/8", "3/8", "4/8", "5/8", "6/8", "7/8")), ParamSpec("Lasts", choices = listOf("1/8", "2/8", "3/8", "4/8", "5/8", "6/8", "7/8", "8/8")),
        ParamSpec("Chance", "%"), ParamSpec("Fade", "%"), ParamSpec("Pitch step", "st", whole = true), ParamSpec("Direction", choices = listOf("Forwards", "Backwards", "In turn")),
        ParamSpec("The song", choices = listOf("Replaced", "Kept")), ParamSpec("Now", choices = Choices.OffOn),
    ), listOf(ParamGroup("", 9, 0, 1, 2, 3, 4), ParamGroup("What the repeats do", 7, 8, 5, 6))),
    Vocoder("Vocoder", EffectKind.Pitch, listOf(
        ParamSpec("Speaks", choices = listOf("This track", "Saw", "Wide saws", "Whisper")), ParamSpec("Note", "note", whole = true), ParamSpec("Chord", choices = listOf("One", "Octave", "Fifth", "Major", "Minor", "Fourth")),
        ParamSpec("Pitch", choices = listOf("The note", "The voice's")), ParamSpec("Bands", choices = listOf("8", "12", "20", "32")), ParamSpec("Shift", "st"), ParamSpec("Voice from", special = true),
        ParamSpec("Attack", "ms", log = true), ParamSpec("Release", "ms", log = true), ParamSpec("Consonants", "%"), ParamSpec("Mix", "%"), ParamSpec("Level", "dB"),
    ), listOf(ParamGroup("", SidechainParam, 0, 3, 2, 1), ParamGroup("Speech", 4, 5, 7, 8, 9, 10, 11))),
    Harmonizer("Harmonizer", EffectKind.Pitch, listOf(
        ParamSpec("Key", choices = Choices.Keys), ParamSpec("Scale", choices = Choices.Scales), ParamSpec("1st voice", "steps", whole = true), ParamSpec("1st level", "%"), ParamSpec("2nd voice", "steps", whole = true), ParamSpec("2nd level", "%"),
        ParamSpec("3rd voice", "steps", whole = true), ParamSpec("3rd level", "%"), ParamSpec("Width", "%"), ParamSpec("Human", "%"), ParamSpec("Dry", "%"), ParamSpec("A4", "Hz"),
    )),
    /** One each for as many plug-ins from other makers as a channel has room for: see Hosted.kt. */
    Guest1("Plug-in", EffectKind.Hosted, Choices.Knobs), Guest2("Plug-in", EffectKind.Hosted, Choices.Knobs),
    Guest3("Plug-in", EffectKind.Hosted, Choices.Knobs), Guest4("Plug-in", EffectKind.Hosted, Choices.Knobs),
    Guest5("Plug-in", EffectKind.Hosted, Choices.Knobs), Guest6("Plug-in", EffectKind.Hosted, Choices.Knobs),
    Guest7("Plug-in", EffectKind.Hosted, Choices.Knobs), Guest8("Plug-in", EffectKind.Hosted, Choices.Knobs);

    /** Whether it turns the level down, by an amount worth showing. */
    val reduces get() = this == Gate || this == Compressor || this == Limiter || this == Multiband || this == DeEsser || this == DynamicEq
    /** Whether it can listen to another track: see [SidechainParam]. */
    val keyed get() = this == Compressor || this == Vocoder
    /** Whether it has something to tell: see FxRack::reading in cpp/core/Fx.h. */
    val listens get() = this == Tuner || this == Loudness || this == PitchCorrect
    /** Every parameter, in the order to show them. */
    val layout get() = groups.ifEmpty { listOf(ParamGroup("", *params.indices.toList().toIntArray())) }

    /** Whether parameter [p] does anything with the others at [value]. */
    fun uses(p: Int, value: (Int) -> Float): Boolean {
        val at = { i: Int -> value(i).roundToInt() }
        return when (this) {
            Compressor -> p != 7 || at(SidechainParam) > 0
            Amp -> p != 10 || at(7) > 0
            Delay -> if (p == 0) at(5) == 0 else p != 6 || at(5) == 1
            Reverb -> p != 9 || at(4) == 5
            Phaser -> p != 0 || at(5) == 0
            Flanger -> p != 0 || at(4) == 0
            Tremolo -> p != 0 || at(2) == 0
            Filter -> p != 4 || at(6) == 0
            PitchCorrect -> p != 0 || at(1) > 0
            Spectral -> when (p) { 1 -> at(0) != 0; 2 -> at(0) == 0; 3 -> at(0) == 2; else -> true }
            Vocoder -> when (p) { 1 -> at(0) in 1..2 && at(3) == 0; 2, 3 -> at(0) in 1..2; else -> true }
            Harmonizer -> when (p) { 0 -> at(1) > 0; 3, 5, 7 -> at(p - 1) != 0; else -> true }
            else -> true
        }
    }
}

/** The engine packs a chain into 64 bits, one byte per insert. */
const val MaxInserts = 8
const val NeuralCabinet = 7
/** Of a plug-in that is [EffectType.keyed]: 0 listens to its own channel, otherwise to track slot + 1, before that track's effects. */
const val SidechainParam = 6
/** In the folder of rooms. */
const val StarterRoom = "Concert Hall.wav"
const val StarterCapture = "Example High Gain A1.nam"

/** One insert. [values] holds only knobs the user or a preset moved; the rest use engine defaults. */
@Serializable
data class EffectSlot(
    val type: EffectType, val bypassed: Boolean = false, val values: Map<Int, Float> = emptyMap(),
    /** File names in the capture library: of [EffectType.Neural], and [impulse] also of [EffectType.Convolution], where it is a room. */
    val capture: String? = null, val impulse: String? = null,
    /** Of the types that are for plug-ins from other makers. */
    val hosted: Hosted? = null,
) {
    val room get() = impulse.takeIf { type == EffectType.Convolution }
    val cabinet get() = impulse.takeIf { type == EffectType.Neural }
    /** What it is connected to, which stays as it is when its settings change. */
    val connections get() = values.filterKeys { type.keyed && it == SidechainParam }
}

/** Settings of one plug-in to start from. What they do not name is at its default. */
class EffectPreset(val name: String, val values: Map<Int, Float>)

data class ChainPreset(val name: String, val instruments: Set<Instrument>, val effects: List<EffectSlot>)

internal fun fx(type: EffectType, vararg v: Pair<Int, Number>) = EffectSlot(type, values = v.associate { it.first to it.second.toFloat() })
private val Synths = setOf(Instrument.ElectricPiano, Instrument.Lead, Instrument.Pad, Instrument.Pluck, Instrument.DrawbarOrgan, Instrument.Synth, Instrument.Sampler)
private val Pianos = setOf(Instrument.Piano, Instrument.UprightPiano)
private val Orchestra = setOf(
    Instrument.Strings, Instrument.Pizzicato, Instrument.Violin, Instrument.Trumpet, Instrument.Trombone, Instrument.FrenchHorn, Instrument.Tuba,
    Instrument.Flute, Instrument.Clarinet, Instrument.Oboe, Instrument.Bassoon, Instrument.Harp, Instrument.Marimba, Instrument.Glockenspiel,
    Instrument.Cello, Instrument.SopranoSax, Instrument.AltoSax, Instrument.TenorSax, Instrument.BaritoneSax, Instrument.Recorder, Instrument.ChoirAah, Instrument.ChoirOoh,
    Instrument.Harpsichord, Instrument.Ukulele, Instrument.Banjo, Instrument.Accordion, Instrument.Harmonica, Instrument.Erhu, Instrument.DanTranh,
    Instrument.Kalimba, Instrument.SteelDrum, Instrument.Handpan,
)
private val Acoustics = setOf(Instrument.NylonGuitar, Instrument.SteelGuitar)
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
    ChainPreset("Chamber", Orchestra + Pianos + Acoustics + Instrument.UprightBass, listOf(fx(EffectType.Reverb, 0 to 35, 1 to 55, 3 to 14))),
    ChainPreset("Concert Hall", Orchestra + Pianos + Acoustics + Instrument.PipeOrgan, listOf(fx(EffectType.Reverb, 0 to 72, 1 to 45, 2 to 25, 3 to 26))),
    ChainPreset("Close and Warm", Orchestra + Pianos + Acoustics + Instrument.UprightBass, listOf(
        fx(EffectType.Compressor, 0 to -20, 1 to 2.5, 4 to 2), fx(EffectType.Eq, 0 to 40, 1 to 1.5, 6 to -2),
    )),
    ChainPreset("Dusty Tape", Drumming + Pianos + Synths, listOf(
        fx(EffectType.Eq, 0 to 90, 6 to -4, 7 to 6500), fx(EffectType.Overdrive, 0 to 12, 1 to 35, 2 to 0), fx(EffectType.Compressor, 0 to -22, 1 to 4, 4 to 2),
    )),
    ChainPreset("Overdriven Organ", setOf(Instrument.DrawbarOrgan), listOf(
        fx(EffectType.Overdrive, 0 to 35, 1 to 45, 2 to -3), fx(EffectType.Chorus, 0 to 5.5, 1 to 25, 2 to 40), fx(EffectType.Reverb, 0 to 40, 3 to 14),
    )),
    ChainPreset("Echo Pluck", setOf(Instrument.Pluck, Instrument.Lead, Instrument.Marimba, Instrument.Glockenspiel, Instrument.Kalimba, Instrument.SteelDrum, Instrument.Handpan, Instrument.DanTranh), listOf(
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
    ChainPreset("British Rock", setOf(Instrument.Guitar, Instrument.Audio), listOf(
        fx(EffectType.Gate, 0 to -55), fx(EffectType.Amp, 0 to 6, 2 to 6.5, 3 to 6, 4 to 6, 6 to 3, 9 to 25), fx(EffectType.Eq, 0 to 75), fx(EffectType.Reverb, 0 to 35, 3 to 12, 4 to 1),
    )),
    ChainPreset("Surf Spring", setOf(Instrument.Guitar), listOf(fx(EffectType.Amp, 0 to 4, 3 to 6.5, 5 to -2, 6 to 0, 7 to 2), fx(EffectType.Tremolo, 0 to 5.5, 1 to 35, 5 to 1), fx(EffectType.Reverb, 0 to 45, 3 to 38, 4 to 4))),
    ChainPreset("Bass Stack", setOf(Instrument.Bass, Instrument.Audio), listOf(fx(EffectType.Compressor, 0 to -22, 1 to 4, 4 to 4), fx(EffectType.Amp, 0 to 4, 1 to 6, 5 to -3, 6 to 4, 7 to 4))),
    ChainPreset("Rotary Organ", setOf(Instrument.DrawbarOrgan, Instrument.ElectricPiano), listOf(fx(EffectType.Rotary, 0 to 1, 1 to 30), fx(EffectType.Reverb, 0 to 40, 3 to 12, 4 to 1))),
    ChainPreset("Tuned Vocal", setOf(Instrument.Audio), listOf(
        fx(EffectType.PitchCorrect, 2 to 60), fx(EffectType.Eq, 0 to 90, 12 to 1, 4 to 3500, 5 to 2), fx(EffectType.Compressor, 0 to -24, 1 to 3, 3 to 180, 4 to 5, 10 to 1), fx(EffectType.DeEsser),
        fx(EffectType.Delay, 0 to 4, 1 to 25, 3 to 12, 7 to 250, 10 to 70), fx(EffectType.Reverb, 0 to 45, 1 to 25, 2 to 30, 3 to 14, 4 to 3, 5 to 200),
    )),
    ChainPreset("Snappy Kit", Drumming, listOf(fx(EffectType.Transient, 0 to 40, 1 to -15), fx(EffectType.Saturator, 0 to 8), fx(EffectType.Reverb, 0 to 45, 3 to 12, 4 to 1))),
    ChainPreset("Shimmering Pad", Synths + Instrument.Guitar, listOf(fx(EffectType.Chorus, 1 to 65, 2 to 50, 3 to 2), fx(EffectType.Reverb, 0 to 80, 1 to 30, 3 to 45, 4 to 5, 9 to 70))),
    ChainPreset("Streaming Master", setOf(Instrument.Master), listOf(
        fx(EffectType.Eq, 0 to 28), fx(EffectType.Compressor, 0 to -14, 1 to 2, 2 to 30, 3 to 200, 4 to 1, 8 to 12, 9 to 1, 11 to 90), fx(EffectType.Saturator, 0 to 3, 4 to 50), fx(EffectType.Limiter, 0 to 4, 1 to -1, 3 to 1), fx(EffectType.Loudness),
    )),
    ChainPreset("Dark Cinematic", Pianos + Synths + Orchestra, listOf(
        fx(EffectType.Eq, 6 to -8, 7 to 5000), fx(EffectType.Delay, 0 to 4, 3 to 20), fx(EffectType.Reverb, 0 to 80, 3 to 40),
    )),
    ChainPreset("Wide Space", Synths, listOf(fx(EffectType.Chorus, 2 to 45), fx(EffectType.Delay, 3 to 18), fx(EffectType.Reverb, 0 to 65, 3 to 28))),
)

private fun p(name: String, vararg v: Pair<Int, Number>) = EffectPreset(name, v.associate { it.first to it.second.toFloat() })

val EffectPresets: Map<EffectType, List<EffectPreset>> = mapOf(
    EffectType.Gate to listOf(p("Tight Metal", 0 to -42, 1 to 25, 2 to 0.3, 5 to 90), p("Gentle", 0 to -58, 1 to 180, 3 to 60, 4 to -18), p("Drum Mic", 0 to -32, 1 to 90, 2 to 0.2, 3 to 60, 4 to -30)),
    EffectType.Compressor to listOf(
        p("Vocal Level", 0 to -24, 1 to 3, 2 to 6, 3 to 180, 4 to 5, 10 to 1), p("Drum Punch", 0 to -18, 1 to 4, 2 to 25, 3 to 80, 4 to 4, 10 to 2), p("Bass Hold", 0 to -24, 1 to 5, 2 to 12, 3 to 150, 4 to 6, 9 to 1),
        p("Bus Glue", 0 to -14, 1 to 2, 2 to 30, 3 to 200, 4 to 1.5, 8 to 12, 9 to 1, 11 to 90), p("Smash in Parallel", 0 to -38, 1 to 12, 2 to 0.5, 3 to 60, 4 to 14, 5 to 35, 10 to 2),
    ),
    EffectType.Overdrive to listOf(p("Tighten an Amp", 0 to 8, 1 to 62, 2 to 5), p("Blues Edge", 0 to 35, 3 to 1), p("Classic Distortion", 0 to 55, 1 to 60, 3 to 2), p("Velcro Fuzz", 0 to 70, 1 to 55, 3 to 3), p("Wall of Fuzz", 0 to 65, 1 to 45, 3 to 4), p("Bass Grind", 0 to 40, 1 to 45, 3 to 2, 4 to 50)),
    EffectType.Amp to listOf(
        p("Sparkling Clean", 0 to 3, 2 to 4, 3 to 6.5, 5 to 0, 6 to 0, 7 to 2), p("Small Combo", 0 to 6, 1 to 4, 2 to 6, 6 to 1, 7 to 3, 9 to 50), p("British Stack", 0 to 6, 2 to 6.5, 3 to 6, 4 to 6, 6 to 3, 9 to 25),
        p("Modern Rhythm", 0 to 6.5, 1 to 5.5, 2 to 4.5, 3 to 5.5, 6 to 2, 8 to 2), p("Bass Stack", 0 to 4, 1 to 6, 5 to -3, 6 to 4, 7 to 4),
    ),
    EffectType.Eq to listOf(
        p("Vocal Clarity", 0 to 90, 12 to 1, 3 to -2, 2 to 300, 4 to 3500, 5 to 2.5, 6 to 2, 9 to 10000), p("Kick", 1 to 4, 8 to 60, 2 to 350, 3 to -5, 4 to 3500, 5 to 3), p("Snare", 0 to 90, 2 to 200, 3 to 3, 4 to 4500, 5 to 3),
        p("Rhythm Guitar", 0 to 80, 12 to 1, 2 to 400, 3 to -2.5, 4 to 2500, 5 to 1.5, 7 to 9000), p("Telephone", 0 to 400, 12 to 2, 4 to 1500, 5 to 6, 7 to 3200, 13 to 2), p("Air", 6 to 3, 9 to 12000),
    ),
    EffectType.Chorus to listOf(p("Subtle Width", 0 to 0.4, 1 to 30, 2 to 30, 3 to 1), p("Eighties Clean", 0 to 0.7, 1 to 65, 2 to 55, 3 to 1), p("String Ensemble", 0 to 0.55, 1 to 80, 2 to 80, 3 to 2), p("Bass", 1 to 40, 2 to 35, 5 to 250), p("Vibrato", 0 to 5, 1 to 25, 2 to 100)),
    EffectType.Delay to listOf(
        p("Tape Echo", 0 to 3, 1 to 45, 2 to 40, 3 to 28, 4 to 2, 7 to 120, 8 to 40, 9 to 35), p("Slapback", 1 to 10, 3 to 30, 4 to 2, 5 to 1, 6 to 110), p("Vocal Throw", 0 to 4, 1 to 40, 3 to 30, 7 to 250, 10 to 70),
        p("Lead Guitar", 0 to 3, 1 to 40, 3 to 28, 7 to 150), p("Dub", 0 to 3, 1 to 78, 2 to 30, 3 to 40, 7 to 200, 9 to 60, 8 to 25), p("Send Return", 3 to 100, 11 to 1),
    ),
    EffectType.Reverb to listOf(
        p("Small Room", 0 to 30, 3 to 18, 4 to 1), p("Drum Room", 0 to 60, 1 to 30, 3 to 25, 4 to 1, 5 to 80), p("Concert Hall", 0 to 60, 1 to 45, 2 to 25, 3 to 25, 4 to 2, 5 to 120), p("Vocal Plate", 0 to 45, 1 to 25, 2 to 30, 3 to 20, 4 to 3, 5 to 200),
        p("Surf Spring", 0 to 45, 3 to 35, 4 to 4), p("Shimmer Pad", 0 to 80, 1 to 30, 3 to 45, 4 to 5, 9 to 70), p("Send Return", 3 to 100, 4 to 2, 5 to 180, 8 to 1),
    ),
    EffectType.Limiter to listOf(p("Streaming Master", 0 to 4, 1 to -1, 3 to 1), p("Loud Master", 0 to 8, 1 to -0.5, 3 to 1), p("Only Catch Peaks", 1 to -1, 2 to 50)),
    EffectType.Multiband to listOf(p("Gentle Master", 0 to -22, 1 to -20, 2 to -22, 3 to 1.6, 6 to 1), p("Tame the Lows", 0 to -30, 1 to 0, 2 to 0, 3 to 4, 6 to 0), p("Bright and Dense", 0 to -28, 1 to -28, 2 to -34, 3 to 3, 10 to 3, 7 to 60)),
    EffectType.DeEsser to listOf(p("Lower Voice", 0 to 5000), p("Higher Voice", 0 to 7500), p("Hard", 1 to -38, 2 to 16)),
    EffectType.Phaser to listOf(p("Slow Seventies", 0 to 0.25, 2 to 20, 4 to 0), p("Jet", 0 to 0.15, 1 to 100, 2 to 75, 4 to 3), p("One Bar", 5 to 1, 2 to 45)),
    EffectType.Flanger to listOf(p("Slow Jet", 0 to 0.08, 1 to 90, 2 to 70), p("Metallic", 0 to 0.3, 1 to 20, 2 to -80, 5 to 1.5), p("Bass Swirl", 0 to 0.2, 1 to 40, 2 to 20, 3 to 30)),
    EffectType.Tremolo to listOf(p("Old Amp", 0 to 5.5, 1 to 50, 5 to 1), p("Auto-pan", 0 to 0.5, 1 to 70, 4 to 1), p("Chopper", 1 to 100, 2 to 6, 3 to 2), p("Pumping", 1 to 80, 2 to 3, 3 to 3)),
    EffectType.Filter to listOf(p("Auto Wah", 0 to 350, 1 to 65, 2 to 60, 3 to 0, 7 to 1), p("Slow Sweep", 0 to 1200, 1 to 45, 3 to 80, 6 to 1, 8 to 1), p("Pulsing Eighths", 0 to 700, 3 to 60, 6 to 4, 11 to 3, 8 to 1), p("Muffled", 0 to 700, 1 to 0, 3 to 0, 8 to 1)),
    EffectType.Crusher to listOf(p("Old Sampler", 1 to 12, 2 to 2, 4 to 9000), p("Game Console", 1 to 4, 2 to 8), p("Broken", 0 to 12, 1 to 3, 2 to 16, 5 to 60)),
    EffectType.Image to listOf(p("Wider Pad", 0 to 150, 1 to 50), p("Mono Lows Only", 0 to 100, 1 to 0, 2 to 150), p("Narrow", 0 to 50, 1 to 0)),
    EffectType.Loudness to listOf(p("Streaming, -14", 0 to -14), p("Broadcast, -23", 0 to -23), p("Loud, -9", 0 to -9)),
    EffectType.Saturator to listOf(p("Tape Warmth", 0 to 8), p("Tape Pushed", 0 to 18, 2 to 1), p("Tube Vocal", 0 to 10, 1 to 1, 4 to 60), p("Heavy Iron", 0 to 12, 1 to 2), p("Drum Clipper", 0 to 6, 1 to 3)),
    EffectType.Transient to listOf(p("More Attack", 0 to 50), p("Tight Room", 0 to 15, 1 to -60), p("Longer Ring", 1 to 50), p("Softer Pick", 0 to -50)),
    EffectType.Octaver to listOf(p("Sub Bass", 0 to 70, 4 to 250), p("Synth Bass", 0 to 80, 1 to 50, 3 to 30), p("Octave Fuzz", 0 to 0, 2 to 80, 3 to 40)),
    EffectType.PitchShift to listOf(p("Octave Down", 0 to -12), p("Fifth Up", 0 to 7), p("Fourth and Octave", 0 to 5, 3 to 12, 4 to 70), p("Thickened", 0 to 0, 1 to 9, 2 to 45), p("Drop a Tone", 0 to -2, 2 to 100)),
    EffectType.PitchCorrect to listOf(p("Natural", 2 to 120, 3 to 70), p("Firm", 2 to 40), p("Robot", 2 to 1)),
    EffectType.Rotary to listOf(p("Slow Chorale", 0 to 0), p("Fast", 0 to 1), p("Rock Organ", 0 to 1, 1 to 65), p("Guitar", 0 to 0, 1 to 10, 4 to 70)),
    EffectType.RingMod to listOf(p("Bell", 0 to 440, 2 to 60), p("Robot Voice", 0 to 50, 2 to 100), p("Detuned Drift", 0 to 3, 1 to 1, 2 to 50)),
    EffectType.Exciter to listOf(p("Air", 0 to 7000, 1 to 35, 2 to 25), p("Presence", 0 to 3000, 1 to 45, 2 to 25), p("Dull Recording", 0 to 2500, 1 to 65, 2 to 50)),
    EffectType.GraphicEq to listOf(p("Smile", 0 to 4, 1 to 4, 2 to 2, 4 to -3, 5 to -3, 7 to 2, 8 to 4, 9 to 4), p("Mid Boost", 3 to 2, 4 to 5, 5 to 6, 6 to 4, 10 to -2), p("Scooped Metal", 1 to 3, 2 to 2, 4 to -5, 5 to -5, 7 to 3, 8 to 3)),
    EffectType.Convolution to listOf(p("A Little Room", 0 to 15, 2 to 60), p("Vocal", 0 to 20, 1 to 30, 3 to 200, 4 to 9000), p("Far Away", 0 to 70, 7 to 1), p("Send Return", 0 to 100, 3 to 180, 7 to 1)),
    EffectType.DynamicEq to listOf(
        p("Tame a Voice", 0 to 220, 2 to -30, 3 to -5, 4 to 3000, 5 to 2, 6 to -32, 7 to -5, 8 to 7000, 10 to -38, 11 to -7), p("Boomy Guitar", 0 to 180, 1 to 1.5, 2 to -34, 3 to -9, 7 to 0, 11 to 0),
        p("Harsh Cymbals", 3 to 0, 4 to 4000, 6 to -34, 7 to -6, 8 to 9000, 10 to -40, 11 to -8), p("Livelier Drums", 0 to 70, 2 to -24, 3 to 4, 7 to 0, 8 to 6000, 10 to -34, 11 to 4, 12 to 2),
    ),
    EffectType.Spectral to listOf(p("Freeze", 0 to 0, 2 to 1), p("Slow Cloud", 0 to 1, 1 to 60), p("Endless Blur", 0 to 1, 1 to 95), p("Take Away Hiss", 0 to 2, 1 to 80, 3 to -62), p("Only the Loudest", 0 to 2, 1 to 100, 3 to -30), p("Whisper", 0 to 3, 1 to 100)),
    EffectType.BeatRepeat to listOf(
        p("End of the Bar"), p("Fill Every Four Bars", 1 to 4, 2 to 7, 3 to 0, 0 to 1), p("Stutter Up", 0 to 5, 6 to 1), p("Falling Echo", 0 to 3, 5 to 25, 6 to -2, 8 to 1), p("Now and Then", 1 to 1, 2 to 4, 3 to 3, 4 to 30), p("Back and Forth", 0 to 1, 3 to 3, 2 to 4, 7 to 2),
    ),
    EffectType.Vocoder to listOf(p("Robot"), p("Robot Choir", 0 to 2, 2 to 3, 4 to 3), p("Sings Along", 0 to 2, 2 to 1, 3 to 1), p("Whisper", 0 to 3, 4 to 3, 9 to 60), p("Talking Synth", 0 to 0, 4 to 2), p("Old Machine", 0 to 1, 4 to 0, 9 to 20)),
    EffectType.Harmonizer to listOf(p("Third Above"), p("Third and Fifth", 2 to 2, 4 to 4), p("Third Below", 2 to -2), p("Choir", 2 to 2, 4 to 4, 6 to -3, 3 to 55, 5 to 50, 7 to 50, 8 to 100, 9 to 60), p("Octaves", 2 to -7, 4 to 7, 5 to 40)),
)

/** A plug-in with the settings of [preset], or as it was added, keeping what it is connected to. */
fun EffectSlot.with(preset: EffectPreset?) = copy(values = (preset?.values ?: newEffect(type).values) + connections, hosted = hosted?.copy(state = null))

/** A plug-in as it is first added: neutral settings, whatever the engine's own defaults suit. */
fun newEffect(type: EffectType) = when (type) {
    EffectType.Amp -> fx(type, 0 to 5, 6 to 1)
    EffectType.Neural -> fx(type).copy(capture = StarterCapture)
    EffectType.Convolution -> fx(type).copy(impulse = StarterRoom)
    else -> EffectSlot(type)
}

fun chainPreset(name: String) = ChainPresets.first { it.name == name }.effects
