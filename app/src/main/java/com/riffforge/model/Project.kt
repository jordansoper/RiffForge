package com.riffforge.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/** Ordinals are shared with cpp/core/Types.h. Append only. */
enum class Instrument(val label: String) {
    Guitar("Electric Guitar"), Bass("Bass Guitar"), Drums("Drum Kit"), Piano("Grand Piano"),
    ElectricPiano("Electric Piano"), Lead("Synth Lead"), Pad("Synth Pad"), Sampler("Sampler"), Audio("Audio"),
    /** Mixer channels rather than instruments. They hold no regions. */
    Bus("Bus"), Master("Stereo Out"),
    NylonGuitar("Classical Guitar"), UprightBass("Upright Bass"), UprightPiano("Upright Piano"), PipeOrgan("Pipe Organ"),
    Harp("Harp"), Marimba("Marimba"), Glockenspiel("Glockenspiel"), Strings("String Section"), Pizzicato("Pizzicato Strings"),
    Violin("Solo Violin"), Trumpet("Trumpet"), Trombone("Trombone"), FrenchHorn("French Horn"), Tuba("Tuba"),
    Flute("Flute"), Clarinet("Clarinet"), Oboe("Oboe"), Bassoon("Bassoon"), JazzKit("Jazz Kit"), DrumMachine("Drum Machine"),
    SynthBass("Synth Bass"), Pluck("Synth Pluck"), DrawbarOrgan("Drawbar Organ"),
    /** Plays another device or app, at [Track.midiOut], and has no sound of its own here. */
    ExternalMidi("External MIDI"),
    Synth("Synthesizer"), StudioKit("Studio Kit"),
    SteelGuitar("Acoustic Guitar"), Ukulele("Ukulele"), Banjo("Banjo"), Cello("Solo Cello"), Erhu("Erhu"),
    SopranoSax("Soprano Saxophone"), AltoSax("Alto Saxophone"), TenorSax("Tenor Saxophone"), BaritoneSax("Baritone Saxophone"),
    Recorder("Recorder"), Harmonica("Harmonica"), Accordion("Accordion"), ChoirAah("Choir Aah"), ChoirOoh("Choir Ooh"),
    Harpsichord("Harpsichord"), DanTranh("Dan Tranh"), Kalimba("Kalimba"), SteelDrum("Steel Drum"), Handpan("Handpan"),
    /** One from another maker plays the notes: the first of the track's plug-ins that does. */
    Plugin("Plug-in Instrument");

    /** Fretted by the player: these have tunings, tab and playing techniques. */
    val isStringed get() = this == Guitar || this == Bass || this == NylonGuitar || this == SteelGuitar || this == UprightBass
    val isBass get() = this == Bass || this == UprightBass || this == SynthBass
    /** Keys are pieces of a kit rather than pitches. */
    val isKit get() = this == Drums || this == JazzKit || this == DrumMachine || this == StudioKit
    /** Made by a patch of [SynthParam]s: from oscillators, or from the player's own samples. */
    val isPatched get() = this == Synth || this == Sampler
    val isTrack get() = this != Bus && this != Master
    val hasNotes get() = isTrack && this != Audio
    /** Makes sound here, so it has plug-ins, sends and an output. */
    val hasAudio get() = this != ExternalMidi

    /** The middle of its natural range: where keyboards and editors open, and what a demonstration is played around. */
    val middle get() = when (this) {
        Glockenspiel -> 84; Flute -> 76; Violin, Oboe -> 74; Trumpet -> 67; Marimba, Clarinet -> 65; FrenchHorn -> 57; Trombone -> 55
        Recorder -> 77; Harmonica -> 74; Erhu -> 72; SopranoSax, SteelDrum -> 70; Kalimba, Ukulele -> 67; Handpan -> 65; AltoSax, Accordion -> 64
        TenorSax -> 58; Banjo -> 55; Cello, BaritoneSax -> 50
        Guitar, NylonGuitar, SteelGuitar -> 52; Bassoon -> 48; Tuba -> 43; Bass, UprightBass, SynthBass -> 36
        else -> 62
    }

    /** The bundled recordings it plays, in assets/instruments. The rest are synthesised. */
    val pack get() = when (this) {
        Guitar -> "guitar"; Bass -> "bass"; Drums -> "drums"; Piano -> "piano"; ElectricPiano -> "rhodes"
        NylonGuitar -> "nylon"; UprightBass -> "uprightbass"; UprightPiano -> "upright"; PipeOrgan -> "organ"; Harp -> "harp"
        Marimba -> "marimba"; Glockenspiel -> "glockenspiel"; Strings -> "strings"; Pizzicato -> "pizzicato"; Violin -> "violin"
        Trumpet -> "trumpet"; Trombone -> "trombone"; FrenchHorn -> "horn"; Tuba -> "tuba"
        Flute -> "flute"; Clarinet -> "clarinet"; Oboe -> "oboe"; Bassoon -> "bassoon"
        JazzKit -> "jazzkit"; DrumMachine -> "drummachine"; StudioKit -> "studiokit"
        SteelGuitar -> "acoustic"; Ukulele -> "ukulele"; Banjo -> "banjo"; Cello -> "cello"; Erhu -> "erhu"
        SopranoSax -> "sopranosax"; AltoSax -> "altosax"; TenorSax -> "tenorsax"; BaritoneSax -> "baritonesax"
        Recorder -> "recorder"; Harmonica -> "harmonica"; Accordion -> "accordion"; ChoirAah -> "choiraah"; ChoirOoh -> "choirooh"
        Harpsichord -> "harpsichord"; DanTranh -> "dantranh"; Kalimba -> "kalimba"; SteelDrum -> "steeldrum"; Handpan -> "handpan"
        else -> null
    }
}

/** Ordinals are shared with cpp/core/Types.h. Append only. */
enum class Articulation(val tag: String, val label: String) {
    Open("OPEN", "Open"), PalmMute("PM", "Palm mute"), Harmonic("HARM", "Harmonic"), Dead("X", "Dead note"),
    Pinch("PH", "Pinch harmonic"), Legato("H/P", "Hammer-on or pull-off"), Slide("SL", "Slide from the previous note"),
    Tap("TAP", "Tap"), Scrape("SCRAPE", "Pick scrape");

    /** Continues the note before it on the same string instead of picking again. */
    val isSlur get() = this == Legato || this == Slide || this == Tap
}

@Serializable
data class TimeSignature(val numerator: Int, val denominator: Int) {
    /** Bar and beat lengths in quarter notes. */
    val barLength get() = numerator * 4.0 / denominator
    val beatLength get() = 4.0 / denominator
    override fun toString() = "$numerator/$denominator"

    companion object {
        val Presets = listOf(4 to 4, 3 to 4, 6 to 8, 7 to 8, 5 to 4, 9 to 8, 12 to 8, 2 to 4, 6 to 4, 5 to 8, 11 to 8, 13 to 8).map { TimeSignature(it.first, it.second) }
    }
}

/** Times are quarter notes. [start] is relative to the region that owns the note. */
@Serializable
data class Note(
    val id: Long, val start: Double, val length: Double, val pitch: Int,
    val velocity: Float = 0.85f, val articulation: Articulation = Articulation.Open,
    /** Which string to play it on, lowest first. Null lets [fingering] choose. */
    val string: Int? = null,
    /** Guitar and bass only. */
    val expression: Expression = Expression(),
    /** Stays where it is without being played. */
    val muted: Boolean = false,
) {
    val end get() = start + length
}

/** Part of a file in the audio library, playing from [offset] seconds in, at its own speed unless [flex] says otherwise. [levels] make parts of it louder or softer than the rest. */
@Serializable
data class AudioClip(val file: String, val offset: Double = 0.0, val gain: Float = 1f, val flex: Flex? = null, val levels: List<LevelPoint> = emptyList())

/** Holds notes, or on an audio track a [clip], or several [takes] of either. A [session], [pattern] or [motion] is what the notes are made from; see [refreshed]. */
@Serializable
data class Region(
    val id: Long, val start: Double, val length: Double, val notes: List<Note> = emptyList(), val clip: AudioClip? = null,
    val session: Session? = null, val pattern: StepPattern? = null, val motion: Motion? = null,
    /** Several performances of this passage, and which of them is heard when; see Takes.kt. */
    val takes: List<Take> = emptyList(), val comp: List<CompPart> = emptyList(),
    /** For audio; see [heardFades]. */
    val fadeIn: Fade? = null, val fadeOut: Fade? = null,
    /** Pitch bend and controllers played with the notes; see Curves.kt. */
    val wheels: List<Wheel> = emptyList(),
    /** Stays where it is without being played. */
    val muted: Boolean = false,
    /** Null uses the track's name, and its colour. */
    val name: String? = null, val color: Int? = null,
    /** Null if it stays as it is when the song changes key; see Loops.kt. */
    val inKey: InKey? = null,
) {
    val end get() = start + length
}

@Serializable
data class AutomationPoint(val beat: Double, val value: Float)

/**
 * A control that moves with the song, taking over from its knob or fader. [effect] is null for
 * the channel's own controls: parameter 0 is volume, 1 is pan, and from [SynthControls] on they are [SynthParam]s.
 */
@Serializable
data class Automation(val effect: EffectType?, val param: Int, val points: List<AutomationPoint> = emptyList()) {
    val target get() = effect to param
}

const val VolumeParam = 0
const val PanParam = 1

/** An input of the audio device, counted from 0, or with [stereo] the pair from it on. */
@Serializable
data class AudioInput(val first: Int = 0, val stereo: Boolean = false) {
    val last get() = if (stereo) first + 1 else first
    val label get() = if (stereo) "Inputs ${first + 1}–${first + 2}" else "Input ${first + 1}"
}

@Serializable
data class Track(
    val id: Long,
    /** Engine mixer channel: 0 until [MaxTracks], then buses, then the master. Never changes. */
    val slot: Int,
    val name: String,
    val instrument: Instrument,
    val gain: Float = 0.7f,
    val pan: Float = 0f,
    val muted: Boolean = false,
    val soloed: Boolean = false,
    val effects: List<EffectSlot> = emptyList(),
    val regions: List<Region> = emptyList(),
    /** Name of a preset in [tunings]. Null is the first one. */
    val tuning: String? = null,
    /** The [slot] of the bus this plays into. Null is the stereo output. */
    val output: Int? = null,
    /** Levels to buses, by [slot]. */
    val sends: Map<Int, Float> = emptyMap(),
    /** Those of [sends] that leave before the fader. */
    val preSends: Set<Int> = emptySet(),
    val automation: List<Automation> = emptyList(),
    /** Files in the audio library that replace pieces of a kit, by key. See [sampleZones] for a sampler's. */
    val samples: Map<Int, String> = emptyMap(),
    /** The player's own, used instead of [tuning]. */
    val customTuning: Tuning? = null,
    /** What new regions are. */
    val regionKind: RegionKind = RegionKind.Midi,
    /** The [Stack] it belongs to. */
    val stack: Long? = null,
    /** For external MIDI tracks. */
    val midiOut: MidiOut = MidiOut(),
    /** Its row of the Live Loops grid, at most one for each scene. */
    val cells: List<Cell> = emptyList(),
    val autoMode: AutoMode = AutoMode.Read,
    /** How far the pitch wheel goes, in semitones either way. */
    val bendRange: Int = 2,
    /** Null if the track has none. */
    val arp: Arpeggiator? = null,
    /** For a synthesizer or sampler: only what is not at its default. */
    val synth: Map<SynthParam, Float> = emptyMap(),
    val zones: List<SampleZone> = emptyList(),
    /** For a kit: the piece on each pad, or empty for the usual ones. See [drumPads]. */
    val pads: List<Int> = emptyList(),
    /** The pieces of a kit that were changed, by key. */
    val drums: Map<Int, DrumSound> = emptyMap(),
    /** One of the colours in Studio.colors, or null for the usual one of its [slot]. */
    val color: Int? = null,
    /** Set while the track plays from a file instead of working out its sound; see Freeze.kt. */
    val frozen: Frozen? = null,
    /** For an audio track: what it is recorded from. */
    val input: AudioInput = AudioInput(),
) {
    val tunings get() = instrument.tunings
    val currentTuning get() = customTuning ?: tunings.find { it.name == tuning } ?: tunings.first()
    val strings get() = currentTuning.strings
}

const val MaxTracks = 64
const val MaxBuses = 16
const val MasterSlot = MaxTracks + MaxBuses

/** Up to version 0.10 there was room for 16 tracks, and the numbers of buses began there. The master came after them, wherever that was. */
fun Project.renumbered(): Project {
    if (master.slot >= MaxTracks) return if (master.slot == MasterSlot) this else copy(master = master.copy(slot = MasterSlot))
    fun Int.moved() = if (this in 16 until MaxTracks) this + MaxTracks - 16 else this
    return copy(
        tracks = tracks.map { t -> t.copy(output = t.output?.moved(), sends = t.sends.mapKeys { it.key.moved() }, preSends = t.preSends.mapTo(HashSet()) { it.moved() }) },
        buses = buses.map { it.copy(slot = it.slot.moved()) }, stacks = stacks.map { it.copy(bus = it.bus?.moved()) }, master = master.copy(slot = MasterSlot),
    )
}

/** The master channel is part of every project, so its id is fixed. */
const val MasterId = 0L

@Serializable
data class Project(
    val name: String = "Untitled",
    val bpm: Int = 120,
    val timeSignature: TimeSignature = TimeSignature(4, 4),
    val loopOn: Boolean = false,
    val loopStart: Double = 0.0,
    val loopEnd: Double = 16.0,
    /** Whether recording keeps only what is played from [punchStart] to [punchEnd]. */
    val punchOn: Boolean = false,
    val punchStart: Double = 4.0,
    val punchEnd: Double = 8.0,
    val masterGain: Float = 0.9f,
    val tracks: List<Track> = emptyList(),
    val nextId: Long = 1,
    val tempoChanges: List<TempoChange> = emptyList(),
    val meterChanges: List<MeterChange> = emptyList(),
    val markers: List<Marker> = emptyList(),
    val chords: List<ChordChange> = emptyList(),
    val buses: List<Track> = emptyList(),
    val stacks: List<Stack> = emptyList(),
    /** The columns of the Live Loops grid, and when what is launched there starts. */
    val scenes: List<Scene> = DefaultScenes,
    val grid: LaunchGrid = LaunchGrid.Bar,
    /** Null if it has not been said. */
    val key: SongKey? = null,
    val groups: List<ChannelGroup> = emptyList(),
    /** What a MIDI controller moves in this project. */
    val midi: List<MidiLink> = emptyList(),
    /** Its effects and automation. Its level is [masterGain]. */
    val master: Track = Track(MasterId, MasterSlot, "Stereo Out", Instrument.Master, gain = 1f),
) {
    @Transient val tempo = TempoMap(bpm, tempoChanges)
    @Transient val bars = BarMap(timeSignature, meterChanges)
    val channels get() = tracks + buses + master
    fun track(id: Long?) = channels.find { it.id == id }
    val end get() = tracks.maxOfOrNull { t -> t.regions.maxOfOrNull { it.end } ?: 0.0 } ?: 0.0
}

internal val PitchNames = listOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

/** Middle C (60) is C4. */
fun noteName(note: Int) = PitchNames[note % 12] + (note / 12 - 1)
fun isBlackKey(note: Int) = note % 12 in setOf(1, 3, 6, 8, 10)

/** General MIDI names for the pieces the built-in kit plays. */
val DrumNames = mapOf(
    35 to "Kick 2", 36 to "Kick", 37 to "Rim", 38 to "Snare", 39 to "Clap", 40 to "Snare 2", 41 to "Floor tom", 42 to "Hat closed",
    43 to "Floor tom 2", 44 to "Hat pedal", 45 to "Low tom", 46 to "Hat open", 47 to "Mid tom", 48 to "Hi-mid tom",
    49 to "Crash L", 50 to "High tom", 51 to "Ride", 52 to "China", 53 to "Ride bell", 55 to "Splash", 56 to "Cowbell", 57 to "Crash R", 59 to "Ride 2",
)

/** Open-string pitches, lowest string first. */
@Serializable
data class Tuning(val name: String, val strings: List<Int>)

/** What new guitar and bass tracks get. The first of each list is only what a track saved without a tuning means. */
const val StandardTuning = "Standard E"

val GuitarTunings = listOf(
    Tuning("Drop C", listOf(36, 43, 48, 53, 57, 62)),
    Tuning("Standard E", listOf(40, 45, 50, 55, 59, 64)),
    Tuning("Drop D", listOf(38, 45, 50, 55, 59, 64)),
    Tuning("Drop B", listOf(35, 42, 47, 52, 56, 61)),
    Tuning("Drop A", listOf(33, 40, 45, 50, 54, 59)),
    Tuning("7-string Drop A", listOf(33, 40, 45, 50, 55, 59, 64)),
    Tuning("8-string Drop E", listOf(28, 35, 40, 45, 50, 55, 59, 64)),
    Tuning("E flat", listOf(39, 44, 49, 54, 58, 63)),
    Tuning("D standard", listOf(38, 43, 48, 53, 57, 62)),
    Tuning("DADGAD", listOf(38, 45, 50, 55, 57, 62)),
    Tuning("Open G", listOf(38, 43, 50, 55, 59, 62)),
    Tuning("Open D", listOf(38, 45, 50, 54, 57, 62)),
)
val BassTunings = listOf(
    Tuning("Drop C", listOf(24, 31, 36, 41)),
    Tuning("Standard E", listOf(28, 33, 38, 43)),
    Tuning("Drop D", listOf(26, 33, 38, 43)),
    Tuning("5-string B", listOf(23, 28, 33, 38, 43)),
)

val Instrument.tunings get() = if (isBass) BassTunings else GuitarTunings
val Instrument.standardTuning get() = tunings.first { it.name == StandardTuning }
