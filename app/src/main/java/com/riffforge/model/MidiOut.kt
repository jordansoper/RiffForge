package com.riffforge.model

import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

/** Where an external MIDI track plays. Numbers count from 0, as MIDI does; people see them from 1. */
@Serializable
data class MidiOut(
    /** The device's name and port as shown, since Android gives it a new number each time it is connected. */
    val device: String? = null,
    val channel: Int = 0,
    /** Sent when the device connects or this changes. Null leaves the device as it is. */
    val program: Int? = null,
    /** Most and least significant halves of the bank, sent before the program. */
    val bankMsb: Int? = null, val bankLsb: Int? = null,
    /** How much sooner to play than the rest of the song, to make up for a device that is slow to sound. */
    val earlyMs: Int = 0,
)

const val MaxEarlyMs = 100

fun MidiOut.selection(): List<ByteArray> = buildList {
    fun control(c: Int, v: Int) = add(byteArrayOf((0xB0 or channel).toByte(), c.toByte(), v.toByte()))
    bankMsb?.let { control(0, it) }
    bankLsb?.let { control(32, it) }
    program?.let { add(byteArrayOf((0xC0 or channel).toByte(), it.toByte())) }
}

/** As MIDI export does, so a file sounds like the song. */
fun volumeCc(gain: Float) = (gain / MaxGain * 127).roundToInt().coerceIn(0, 127)
fun panCc(pan: Float) = (64 + pan * 63).roundToInt().coerceIn(0, 127)

/** General MIDI, which most modules follow for at least one bank. */
val GeneralMidi: List<String> = """
Grand Piano,Bright Piano,Electric Grand,Honky-tonk,Electric Piano 1,Electric Piano 2,Harpsichord,Clavinet
Celesta,Glockenspiel,Music Box,Vibraphone,Marimba,Xylophone,Tubular Bells,Dulcimer
Drawbar Organ,Percussive Organ,Rock Organ,Church Organ,Reed Organ,Accordion,Harmonica,Bandoneon
Nylon Guitar,Steel Guitar,Jazz Guitar,Clean Guitar,Muted Guitar,Overdriven Guitar,Distortion Guitar,Guitar Harmonics
Acoustic Bass,Fingered Bass,Picked Bass,Fretless Bass,Slap Bass 1,Slap Bass 2,Synth Bass 1,Synth Bass 2
Violin,Viola,Cello,Contrabass,Tremolo Strings,Pizzicato Strings,Harp,Timpani
String Ensemble 1,String Ensemble 2,Synth Strings 1,Synth Strings 2,Choir Aahs,Voice Oohs,Synth Voice,Orchestra Hit
Trumpet,Trombone,Tuba,Muted Trumpet,French Horn,Brass Section,Synth Brass 1,Synth Brass 2
Soprano Sax,Alto Sax,Tenor Sax,Baritone Sax,Oboe,English Horn,Bassoon,Clarinet
Piccolo,Flute,Recorder,Pan Flute,Blown Bottle,Shakuhachi,Whistle,Ocarina
Square Lead,Saw Lead,Calliope Lead,Chiff Lead,Charang Lead,Voice Lead,Fifths Lead,Bass and Lead
New Age Pad,Warm Pad,Polysynth Pad,Choir Pad,Bowed Pad,Metallic Pad,Halo Pad,Sweep Pad
Rain,Soundtrack,Crystal,Atmosphere,Brightness,Goblins,Echoes,Sci-fi
Sitar,Banjo,Shamisen,Koto,Kalimba,Bagpipe,Fiddle,Shanai
Tinkle Bell,Agogo,Steel Drums,Woodblock,Taiko Drum,Melodic Tom,Synth Drum,Reverse Cymbal
Fret Noise,Breath Noise,Seashore,Bird Tweet,Telephone,Helicopter,Applause,Gunshot
""".trim().lines().flatMap { it.split(',') }
