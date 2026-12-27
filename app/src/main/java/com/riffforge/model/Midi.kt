package com.riffforge.model

import java.io.ByteArrayOutputStream
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Divides evenly by every snap value, triplets included. */
const val TicksPerQuarter = 480
private const val DrumChannel = 9
/** Semitones either way. Wide enough for a dive plus a bend. */
private const val BendRange = 24
private const val BendStep = 8  // ticks between pitch bend messages

/** Closest General MIDI program, so the file sounds sensible in any player. */
internal val Instrument.program get() = when (this) {
    Instrument.Guitar -> 30  // distortion guitar
    Instrument.Bass -> 34    // picked bass
    Instrument.Drums -> 0
    Instrument.Piano -> 0
    Instrument.ElectricPiano -> 4
    Instrument.Lead -> 81    // saw lead
    Instrument.Pad -> 89     // warm pad
    Instrument.NylonGuitar -> 24; Instrument.UprightBass -> 32; Instrument.UprightPiano -> 1
    Instrument.PipeOrgan -> 19; Instrument.DrawbarOrgan -> 16; Instrument.Harp -> 46
    Instrument.Marimba -> 12; Instrument.Glockenspiel -> 9
    Instrument.Strings -> 48; Instrument.Pizzicato -> 45; Instrument.Violin -> 40
    Instrument.Trumpet -> 56; Instrument.Trombone -> 57; Instrument.Tuba -> 58; Instrument.FrenchHorn -> 60
    Instrument.Oboe -> 68; Instrument.Bassoon -> 70; Instrument.Clarinet -> 71; Instrument.Flute -> 73
    Instrument.SteelGuitar -> 25; Instrument.Ukulele -> 24; Instrument.Banjo -> 105; Instrument.Cello -> 42; Instrument.Erhu -> 110
    Instrument.SopranoSax -> 64; Instrument.AltoSax -> 65; Instrument.TenorSax -> 66; Instrument.BaritoneSax -> 67
    Instrument.Recorder -> 74; Instrument.Harmonica -> 22; Instrument.Accordion -> 21; Instrument.ChoirAah -> 52; Instrument.ChoirOoh -> 53
    Instrument.Harpsichord -> 6; Instrument.DanTranh -> 107; Instrument.Kalimba -> 108; Instrument.SteelDrum, Instrument.Handpan -> 114
    Instrument.JazzKit -> 32; Instrument.DrumMachine -> 25; Instrument.StudioKit -> 8  // on the drum channel, these choose a kit
    Instrument.SynthBass -> 38; Instrument.Pluck -> 84
    Instrument.Synth -> 63   // synth brass
    else -> 0
}

private class TrackWriter {
    private class Event(val tick: Long, val order: Int, val bytes: ByteArray)
    private val events = mutableListOf<Event>()

    /** [order] sorts events on the same tick: set-up, note-offs, bend resets, bends, note-ons. */
    fun add(tick: Long, order: Int, vararg bytes: Int) { events += Event(tick, order, ByteArray(bytes.size) { bytes[it].toByte() }) }
    fun meta(type: Int, data: ByteArray, tick: Long = 0) {
        val head = ByteArrayOutputStream().apply { write(0xFF); write(type); writeVarLen(data.size.toLong()); write(data) }
        events += Event(tick, 0, head.toByteArray())
    }

    fun chunk(): ByteArray {
        val body = ByteArrayOutputStream()
        var last = 0L
        events.sortedWith(compareBy({ it.tick }, { it.order })).forEach { body.writeVarLen(it.tick - last); body.write(it.bytes); last = it.tick }
        body.write(byteArrayOf(0, 0xFF.toByte(), 0x2F, 0))
        return ByteArrayOutputStream().apply { write("MTrk".toByteArray()); writeInt(body.size(), 4); write(body.toByteArray()) }.toByteArray()
    }
}

private fun ByteArrayOutputStream.writeInt(v: Int, bytes: Int) { for (i in bytes - 1 downTo 0) write(v shr (8 * i)) }
private fun ByteArrayOutputStream.writeVarLen(v: Long) {
    var shift = 28
    while (shift > 0 && v shr shift == 0L) shift -= 7
    while (shift >= 0) { write(((v shr shift) and 0x7F).toInt() or (if (shift > 0) 0x80 else 0)); shift -= 7 }
}

/**
 * Pitch bend applies to a whole channel, so it is put back where the next note begins; going
 * back at the note-off would be heard in the release.
 */
private fun TrackWriter.writeBend(n: PlayNote, channel: Int, bpm: Int, starts: List<Long>) {
    fun bend(tick: Long, order: Int, value: Int) = add(tick, order, 0xE0 or channel, value and 0x7F, value shr 7)
    val on = (n.start * TicksPerQuarter).roundToLong(); val off = (n.end * TicksPerQuarter).roundToLong()
    var last = -1
    for (tick in on until max(off, on + 1) step BendStep.toLong()) {
        val value = bendValue(n.technique.pitchAt((tick - on) * 60f / (bpm * TicksPerQuarter)), BendRange)
        if (value != last) bend(tick, 3, value)
        last = value
    }
    val next = starts.binarySearch(off).let { if (it >= 0) off else starts.getOrNull(-it - 1) }
    bend(min(next ?: Long.MAX_VALUE, off + TicksPerQuarter), 2, 8192)
}

/** Every pitch bend of a track whose regions have some, together with those that techniques make. */
private fun TrackWriter.writeWheelBend(notes: List<PlayNote>, bend: List<AutomationPoint>, bendRange: Int, channel: Int, range: Int, tempo: TempoMap, starts: List<Long>) {
    val techniques = java.util.TreeMap<Long, Float>()
    notes.filter { it.technique.moves }.sortedBy { it.start }.forEach { n ->
        val on = (n.start * TicksPerQuarter).roundToLong(); val off = max(on + 1, (n.end * TicksPerQuarter).roundToLong())
        techniques.tailMap(on, true).clear()
        for (tick in on until off step BendStep.toLong()) techniques[tick] = n.technique.pitchAt((tick - on) * 60f / (tempo.bpm(n.start) * TicksPerQuarter))
        val next = starts.binarySearch(off).let { if (it >= 0) off else starts.getOrNull(-it - 1) }
        techniques[min(next ?: Long.MAX_VALUE, off + TicksPerQuarter)] = 0f
    }
    var last = 8192
    (techniques.keys + bend.ticks()).toSortedSet().forEach { tick ->
        val value = bendValue((techniques.floorEntry(tick)?.value ?: 0f) + bend.valueAt(tick.toDouble() / TicksPerQuarter + 1e-6) * bendRange, range)
        if (value != last) { val m = wheelMessage(BendWheel, value, channel); add(tick, 3, *m) }
        last = value
    }
}

/** Moments at which a curve has to be sampled. */
private fun List<AutomationPoint>.ticks(): List<Long> = map { (it.beat * TicksPerQuarter).roundToLong() }.let { at ->
    at + indices.drop(1).filter { this[it].value != this[it - 1].value }.flatMap { (at[it - 1] until at[it]).step(BendStep.toLong()) }
}

private fun TrackWriter.writeWheel(w: Wheel, channel: Int) {
    var last = wheelRest(w.number)?.let { (it * 127).roundToInt() }
    w.points.ticks().toSortedSet().forEach { tick ->
        val value = (w.points.valueAt(tick.toDouble() / TicksPerQuarter + 1e-6) * 127).roundToInt().coerceIn(0, 127)
        if (value != last) { val m = wheelMessage(w.number, value, channel); add(tick, 3, *m) }
        last = value
    }
}

/**
 * A Type 1 Standard MIDI File: a tempo track, then one track per instrument that has notes.
 * Bends, slides, vibrato and dives become pitch bend, along with that of the pitch wheel, and other wheels their controllers; tremolo picking, trills and rakes become notes.
 * MIDI has no standard for other techniques. With [splitTechniques], palm mutes, harmonics, scrapes
 * and dead notes get tracks of their own, ready to point at a different sound; otherwise they
 * become ordinary notes.
 */
fun Project.toMidi(splitTechniques: Boolean = false): ByteArray {
    val chunks = mutableListOf<ByteArray>()
    chunks += TrackWriter().apply {
        meta(0x03, name.toByteArray())
        val tick = { beat: Double -> (beat * TicksPerQuarter).roundToLong() }
        (listOf(TempoChange(0.0, bpm)) + tempoChanges).forEach {
            val micros = (60_000_000.0 / it.bpm).roundToInt()
            meta(0x51, byteArrayOf((micros shr 16).toByte(), (micros shr 8).toByte(), micros.toByte()), tick(it.beat))
        }
        (listOf(MeterChange(0, timeSignature)) + meterChanges).forEach { (bar, ts) ->
            meta(0x58, byteArrayOf(ts.numerator.toByte(), log2(ts.denominator.toDouble()).roundToInt().toByte(), (96 / ts.denominator).coerceAtLeast(1).toByte(), 8), tick(bars.barStart(bar)))
        }
        markers.forEach { meta(0x06, it.name.toByteArray(), tick(it.beat)) }
    }.chunk()

    val byTrack = flatten().groupBy { it.slot }
    val melodic = (0..15).filter { it != DrumChannel }
    var used = 0
    tracks.forEach { t ->
        val notes = byTrack[t.slot] ?: return@forEach
        val moving = notes.any { it.technique.moves }
        val wheels = t.wheelsOfSong(); val bend = wheels.of(BendWheel)
        val range = if (moving) max(BendRange, t.bendRange) else t.bendRange
        val starts = notes.map { (it.start * TicksPerQuarter).roundToLong() }.sorted()
        val parts = if (splitTechniques && t.instrument.isStringed) notes.groupBy { if (it.articulation.isSlur) Articulation.Open else it.articulation }.toSortedMap() else mapOf(null to notes)
        // A track's parts share its channel: same instrument, volume and pan.
        val channel = if (t.instrument.isKit || t.instrument == Instrument.ExternalMidi && t.midiOut.channel == DrumChannel) DrumChannel else melodic[used++ % melodic.size]
        parts.entries.forEachIndexed { i, (technique, part) ->
            chunks += TrackWriter().apply {
                meta(0x03, (if (technique == null || technique == Articulation.Open) t.name else "${t.name} (${technique.label})").toByteArray())
                add(0, 0, 0xC0 or channel, if (t.instrument == Instrument.ExternalMidi) t.midiOut.program ?: 0 else t.instrument.program)
                add(0, 0, 0xB0 or channel, 7, volumeCc(t.gain))
                add(0, 0, 0xB0 or channel, 10, panCc(t.pan))
                // They are the channel's, so one track is enough.
                if (i == 0) wheels.filter { it.number != BendWheel }.forEach { writeWheel(it, channel) }
                if (moving || bend.isNotEmpty()) {
                    // Registered parameter 0 sets the bend range; then deselect it.
                    listOf(101 to 0, 100 to 0, 6 to range, 38 to 0, 101 to 127, 100 to 127).forEach { (c, v) -> add(0, 0, 0xB0 or channel, c, v) }
                    if (bend.isNotEmpty()) { if (i == 0) writeWheelBend(notes, bend, t.bendRange, channel, range, tempo, starts) }
                    else part.filter { it.technique.moves }.forEach { writeBend(it, channel, tempo.bpm(it.start), starts) }
                }
                part.groupBy { it.pitch }.values.forEach { same ->
                    val sorted = same.map { Triple((it.start * TicksPerQuarter).roundToLong(), (it.end * TicksPerQuarter).roundToLong(), it.velocity) }.sortedBy { it.first }
                    sorted.forEachIndexed { i, (on, off, velocity) ->
                        // One key cannot sound twice at once: a late note-off would silence its successor.
                        val next = sorted.getOrNull(i + 1)?.first ?: Long.MAX_VALUE
                        if (next == on) return@forEachIndexed
                        add(on, 4, 0x90 or channel, same[0].pitch, (velocity * 127).roundToInt().coerceIn(1, 127))
                        add(minOf(maxOf(off, on + 1), next), 1, 0x80 or channel, same[0].pitch, 0)
                    }
                }
            }.chunk()
        }
    }
    return ByteArrayOutputStream().apply {
        write("MThd".toByteArray()); writeInt(6, 4); writeInt(1, 2); writeInt(chunks.size, 2); writeInt(TicksPerQuarter, 2)
        chunks.forEach { write(it) }
    }.toByteArray()
}
