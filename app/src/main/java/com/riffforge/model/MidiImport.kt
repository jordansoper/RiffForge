package com.riffforge.model

import kotlin.math.max
import kotlin.math.roundToInt

/** Thrown with a message for the user. */
class MidiFormatException(message: String) : Exception(message)

private class Reader(val data: ByteArray, var at: Int, val end: Int) {
    fun byte(): Int { if (at >= end) throw MidiFormatException("The MIDI file ends early."); return data[at++].toInt() and 0xFF }
    fun int(bytes: Int): Int { var v = 0; repeat(bytes) { v = (v shl 8) or byte() }; return v }
    fun varLen(): Int { var v = 0; repeat(4) { val b = byte(); v = (v shl 7) or (b and 0x7F); if (b < 0x80) return v }; throw MidiFormatException("The MIDI file is damaged.") }
    fun take(n: Int): ByteArray { if (n < 0 || n > end - at) throw MidiFormatException("The MIDI file ends early."); return data.copyOfRange(at, at + n).also { at += n } }
}

private class RawNote(val on: Long, val off: Long, val pitch: Int, val velocity: Int)
private class RawTrack(val name: String?, val channel: Int, val program: Int, val notes: List<RawNote>, val wheels: Map<Int, List<Pair<Long, Float>>>, val bendRange: Int)

private fun instrumentFor(channel: Int, program: Int) = when {
    channel == 9 -> when (program) { 24, 25 -> Instrument.DrumMachine; 32, 40 -> Instrument.JazzKit; 8, 16 -> Instrument.StudioKit; else -> Instrument.Drums }
    program == 1 || program == 3 -> Instrument.UprightPiano
    program == 6 -> Instrument.Harpsichord
    program in 4..7 -> Instrument.ElectricPiano
    program in 8..11 || program == 14 -> Instrument.Glockenspiel
    program in 12..13 -> Instrument.Marimba
    program == 19 -> Instrument.PipeOrgan
    program == 22 -> Instrument.Harmonica
    program == 21 || program == 23 -> Instrument.Accordion
    program in 16..23 -> Instrument.DrawbarOrgan
    program == 24 -> Instrument.NylonGuitar
    program == 25 -> Instrument.SteelGuitar
    program in 26..31 -> Instrument.Guitar
    program == 32 -> Instrument.UprightBass
    program in 33..37 -> Instrument.Bass
    program in 38..39 -> Instrument.SynthBass
    program == 40 || program == 110 -> Instrument.Violin
    program == 45 -> Instrument.Pizzicato
    program == 46 -> Instrument.Harp
    program == 42 -> Instrument.Cello
    program in 41..51 -> Instrument.Strings
    program == 52 || program == 54 -> Instrument.ChoirAah
    program == 53 -> Instrument.ChoirOoh
    program in 88..103 -> Instrument.Pad
    program == 56 || program == 59 -> Instrument.Trumpet
    program == 57 || program == 61 -> Instrument.Trombone
    program == 58 -> Instrument.Tuba
    program == 60 -> Instrument.FrenchHorn
    program == 68 || program == 69 -> Instrument.Oboe
    program == 70 -> Instrument.Bassoon
    program == 64 -> Instrument.SopranoSax
    program == 65 -> Instrument.AltoSax
    program == 66 -> Instrument.TenorSax
    program == 67 -> Instrument.BaritoneSax
    program == 74 -> Instrument.Recorder
    program == 105 -> Instrument.Banjo
    program == 107 -> Instrument.DanTranh
    program == 108 -> Instrument.Kalimba
    program == 114 -> Instrument.SteelDrum
    program == 71 -> Instrument.Clarinet
    program in 72..79 -> Instrument.Flute
    program == 84 || program in 104..108 -> Instrument.Pluck
    program == 63 -> Instrument.Synth
    program in 55..87 -> Instrument.Lead
    else -> Instrument.Piano
}

/** Standard tuning, or for music written below it the first one that reaches [low]. */
internal fun Instrument.tuningFor(low: Int): String? =
    if (isStringed) tunings.sortedBy { if (it.name == StandardTuning) 0 else 1 }.firstOrNull { it.strings[0] <= low }?.name else null

data class MidiImport(val project: Project, val skippedTracks: Int)

/**
 * Reads a Standard MIDI File of type 0 or 1 into a new project: notes, track names, tempo and time signature
 * changes, markers, and the wheels in [PlayedWheels]. Other controllers are left out.
 */
fun importMidi(data: ByteArray, name: String): MidiImport {
    val file = Reader(data, 0, data.size)
    if (data.size < 14 || file.take(4).decodeToString() != "MThd") throw MidiFormatException("This is not a MIDI file.")
    val header = Reader(data, 8, 8 + file.int(4).coerceIn(6, data.size - 8))
    if (header.int(2) > 1) throw MidiFormatException("MIDI files of type 2 are not supported.")
    header.int(2)
    val division = header.int(2)
    if (division and 0x8000 != 0 || division == 0) throw MidiFormatException("MIDI files timed in video frames are not supported.")
    file.at = header.end
    fun beat(tick: Long) = tick.toDouble() / division

    val tempos = sortedMapOf<Long, Int>(); val meters = sortedMapOf<Long, TimeSignature>(); val markers = sortedMapOf<Long, String>()
    val found = mutableListOf<RawTrack>()
    while (file.end - file.at >= 8) {
        val kind = file.take(4).decodeToString(); val size = file.int(4)
        val body = Reader(data, file.at, (file.at.toLong() + max(0, size)).coerceAtMost(data.size.toLong()).toInt())
        file.at = body.end
        if (kind != "MTrk") continue

        var tick = 0L; var status = 0; var trackName: String? = null
        val programs = HashMap<Int, Int>()
        val sounding = HashMap<Pair<Int, Int>, ArrayDeque<Pair<Long, Int>>>()
        val notes = sortedMapOf<Int, MutableList<RawNote>>()
        val wheels = HashMap<Pair<Int, Int>, MutableList<Pair<Long, Float>>>(); val parameter = HashMap<Int, Int>(); val ranges = HashMap<Int, Int>()
        fun turn(channel: Int, number: Int, value: Float) { wheels.getOrPut(channel to number) { mutableListOf() } += tick to value }
        fun control(channel: Int, number: Int, value: Int) = when (number) {
            101 -> parameter[channel] = value shl 7 or (parameter[channel] ?: 0).and(0x7F)
            100 -> parameter[channel] = (parameter[channel] ?: 0).and(0x3F80) or value
            6 -> if (parameter[channel] == 0) ranges[channel] = value.coerceIn(1, MaxBendRange) else Unit
            ModWheel, ExpressionPedal -> turn(channel, number, value / 127f)
            else -> Unit
        }
        fun off(channel: Int, pitch: Int) {
            val (on, velocity) = sounding[channel to pitch]?.removeFirstOrNull() ?: return
            if (tick > on) notes.getOrPut(channel) { mutableListOf() } += RawNote(on, tick, pitch, velocity)
        }
        // A damaged ending should not lose what came before it.
        try {
            while (body.at < body.end) {
                tick += body.varLen()
                val first = body.byte()
                if (first == 0xFF) {
                    val type = body.byte(); val bytes = body.take(body.varLen())
                    when (type) {
                        0x03 -> trackName = trackName ?: bytes.decodeToString().trim().take(40).ifEmpty { null }
                        0x06 -> bytes.decodeToString().trim().take(40).ifEmpty { null }?.let { markers[tick] = it }
                        0x51 -> if (bytes.size == 3) Reader(bytes, 0, 3).int(3).let { if (it > 0) tempos[tick] = (60_000_000.0 / it).roundToInt().coerceIn(20, 400) }
                        0x58 -> if (bytes.size >= 2 && bytes[0] in 1..32 && bytes[1] in 0..5) meters[tick] = TimeSignature(bytes[0].toInt(), 1 shl bytes[1].toInt())
                        0x2F -> break
                    }
                    continue
                }
                if (first == 0xF0 || first == 0xF7) { body.take(body.varLen()); continue }
                if (first >= 0x80) status = first else { if (status == 0) throw MidiFormatException("The MIDI file is damaged."); body.at-- }
                val channel = status and 0x0F; val a = body.byte()
                when (status shr 4) {
                    0x9 -> { val v = body.byte(); if (v == 0) off(channel, a and 0x7F) else sounding.getOrPut(channel to (a and 0x7F)) { ArrayDeque() }.addLast(tick to (v and 0x7F)) }
                    0x8 -> { body.byte(); off(channel, a and 0x7F) }
                    0xC -> programs.putIfAbsent(channel, a and 0x7F)
                    0xD -> turn(channel, PressureWheel, (a and 0x7F) / 127f)
                    0xB -> control(channel, a and 0x7F, body.byte() and 0x7F)
                    0xE -> turn(channel, BendWheel, bendOf(a and 0x7F, body.byte() and 0x7F))
                    else -> body.byte()
                }
            }
        } catch (e: MidiFormatException) { if (notes.isEmpty() && sounding.isEmpty() && found.isEmpty()) throw e }
        sounding.keys.toList().forEach { (c, p) -> while (sounding[c to p]!!.isNotEmpty()) off(c, p) }  // never released
        notes.forEach { (channel, list) -> found += RawTrack(trackName, channel, programs[channel] ?: 0, list, wheels.filterKeys { it.first == channel }.mapKeys { it.key.second }, ranges[channel] ?: 2) }
    }
    if (found.isEmpty()) throw MidiFormatException("The MIDI file has no notes.")

    val start = TimeSignature(4, 4)
    // A time signature belongs to a bar line; a file may put one elsewhere, so it goes to the nearest.
    var bars = BarMap(meters[0L] ?: start, emptyList())
    val changes = mutableListOf<MeterChange>()
    meters.filterKeys { it > 0 }.forEach { (tick, ts) ->
        val bar = bars.bar(beat(tick) + bars.barLength(beat(tick)) / 2)
        changes.removeAll { it.bar == bar }
        if (bar > 0) changes += MeterChange(bar, ts)
        bars = BarMap(meters[0L] ?: start, changes)
    }

    var id = 1L
    val names = HashMap<String, Int>()
    val tracks = found.take(MaxTracks).mapIndexed { slot, raw ->
        // Where General MIDI has one program for several of ours, the name that a track was exported with tells which.
        val named = Instrument.entries.find { it.hasNotes && !it.isKit && it.program == raw.program && it.label == raw.name?.trim() }
        val instrument = named?.takeIf { raw.channel != 9 } ?: instrumentFor(raw.channel, raw.program)
        val base = raw.name ?: instrument.label
        val count = names.merge(base, 1, Int::plus)!!
        val from = bars.down(beat(raw.notes.minOf { it.on })); val to = bars.up(beat(raw.notes.maxOf { it.off }))
        val notes = raw.notes.sortedBy { it.on }.map { Note(id++, beat(it.on) - from, max(MinNoteLength, beat(it.off - it.on)), it.pitch, (it.velocity / 127f).coerceAtLeast(0.05f)) }
        val wheels = raw.wheels.mapNotNull { (n, moves) ->
            val points = mutableListOf(AutomationPoint(from, wheelRest(n)!!))
            moves.forEach { (tick, v) -> beat(tick).let { if (it < to) points.move(max(from, it), v) } }
            points.thinned().takeIf { p -> p.any { it.value != wheelRest(n) } }?.let { p -> Wheel(n, p.map { it.copy(beat = it.beat - from) }) }
        }
        val tuning = instrument.tuningFor(notes.minOf { it.pitch })
        Track(id++, slot, if (count == 1) base else "$base $count", instrument, gain = 0.5f, regions = listOf(Region(id++, from, to - from, notes, wheels = wheels)), tuning = tuning, bendRange = raw.bendRange)
    }
    val project = Project(
        name, bpm = tempos[0L] ?: 120, timeSignature = meters[0L] ?: start, tracks = tracks, nextId = id,
        tempoChanges = tempos.filterKeys { it > 0 }.map { (t, bpm) -> TempoChange(beat(t), bpm) }, meterChanges = changes,
        markers = markers.map { (t, n) -> Marker(beat(t), n) },
    )
    return MidiImport(project.copy(loopEnd = max(4.0, project.end)), found.size - tracks.size)
}
