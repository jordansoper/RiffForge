package com.riffforge

import com.riffforge.model.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import javax.sound.midi.MetaMessage
import javax.sound.midi.MidiSystem
import javax.sound.midi.Sequence
import javax.sound.midi.ShortMessage

/** Reads the files back with the JDK's own parser rather than trusting our writer. */
class MidiTest {
    private fun parse(p: Project, split: Boolean = false): Sequence = MidiSystem.getSequence(p.toMidi(split).inputStream())
    private fun javax.sound.midi.Track.short(cmd: Int) = (0 until size()).map { get(it) }.filter { (it.message as? ShortMessage)?.command == cmd }
    private fun javax.sound.midi.Track.meta(type: Int) = (0 until size()).mapNotNull { get(it).message as? MetaMessage }.find { it.type == type }?.data
    private val one = Project(bpm = 140, timeSignature = TimeSignature(7, 8)).addTrack(Instrument.Guitar)

    @Test fun `demo exports as type 1 with every note`() {
        val p = demoProject()
        val seq = parse(p)
        assertEquals(1, MidiSystem.getMidiFileFormat(p.toMidi().inputStream()).type)
        assertEquals(TicksPerQuarter, seq.resolution); assertEquals(p.tracks.size + 1, seq.tracks.size)
        assertEquals(p.flatten().size, seq.tracks.sumOf { it.short(ShortMessage.NOTE_ON).size })
        assertEquals(listOf("Rhythm Guitar", "Bass", "Drums", "Piano", "Pad", "Lead Guitar"), seq.tracks.drop(1).map { String(it.meta(3)!!) })
        assertTrue(seq.tracks[3].short(ShortMessage.NOTE_ON).all { (it.message as ShortMessage).channel == 9 })
        assertTrue(seq.tracks[1].short(ShortMessage.NOTE_ON).none { (it.message as ShortMessage).channel == 9 })
        File("build/demo.mid").writeBytes(p.toMidi(true))  // for checking with other tools
    }

    @Test fun `tempo and meter are written`() {
        val head = parse(one.addNote(one.tracks[0].id, Note(0, 0.0, 1.0, 40))).tracks[0]
        assertArrayEquals(byteArrayOf(7, 3, 12, 8), head.meta(0x58))
        val t = head.meta(0x51)!!.fold(0) { a, b -> (a shl 8) or (b.toInt() and 0xFF) }
        assertEquals(60_000_000 / 140.0, t.toDouble(), 1.0)
    }

    @Test fun `triplets are exact and long gaps survive`() {
        var p = one; val id = p.tracks[0].id
        p = p.addNote(id, Note(0, 1.0 / 3, 1.0 / 3, 40)).addNote(id, Note(0, 2000.0, 1.0, 41))
        assertEquals(listOf(160L, 960_000L), parse(p).tracks[1].short(ShortMessage.NOTE_ON).map { it.tick })
        assertEquals(listOf(320L, 960_480L), parse(p).tracks[1].short(ShortMessage.NOTE_OFF).map { it.tick })
    }

    @Test fun `overlapping repeats of a pitch are trimmed so every note sounds`() {
        val p = one.addRegion(one.tracks[0].id, 0.0, 7.0).let { q -> listOf(0.0 to 2.0, 1.0 to 1.0, 2.0 to 1.0).fold(q) { a, (s, l) -> a.addNote(q.tracks[0].id, Note(0, s, l, 40)) } }
        val t = parse(p).tracks[1]
        assertEquals(listOf(0L, 480L, 960L), t.short(ShortMessage.NOTE_ON).map { it.tick })
        assertEquals(listOf(480L, 960L, 1440L), t.short(ShortMessage.NOTE_OFF).map { it.tick })
        val order = (0 until t.size()).map { t.get(it) }.filter { it.tick == 480L }.map { (it.message as ShortMessage).command }
        assertEquals(listOf(ShortMessage.NOTE_OFF, ShortMessage.NOTE_ON), order)
    }

    @Test fun `techniques split into named tracks on one channel`() {
        val seq = parse(demoProject(), split = true)
        assertEquals("Rhythm Guitar (Palm mute)", String(seq.tracks[2].meta(3)!!))
        assertEquals(demoProject().flatten().size, seq.tracks.sumOf { it.short(ShortMessage.NOTE_ON).size })
        assertEquals(1, listOf(seq.tracks[1], seq.tracks[2]).flatMap { t -> t.short(ShortMessage.NOTE_ON).map { (it.message as ShortMessage).channel } }.toSet().size)
    }

    @Test fun `bends export as pitch bend and are put back`() {
        val id = one.tracks[0].id
        val p = one.addNote(id, Note(0, 0.0, 1.0, 60, expression = Expression(bend = Bend.Up))).addNote(id, Note(0, 1.0, 1.0, 62))
        val t = parse(p).tracks[1]
        val bends = t.short(ShortMessage.PITCH_BEND).map { it.tick to (it.message as ShortMessage).let { m -> m.data1 or (m.data2 shl 7) } }
        assertEquals(bendValue(2f, 24), bends.maxOf { it.second })
        assertEquals(480L to 8192, bends.last())  // where the second note begins
        val at480 = (0 until t.size()).map { t.get(it) }.filter { it.tick == 480L }.map { (it.message as ShortMessage).command }
        assertEquals(listOf(ShortMessage.NOTE_OFF, ShortMessage.PITCH_BEND, ShortMessage.NOTE_ON), at480)
        val setup = t.short(ShortMessage.CONTROL_CHANGE).map { (it.message as ShortMessage).run { data1 to data2 } }
        assertTrue(setup.containsAll(listOf(101 to 0, 100 to 0, 6 to 24)))
        assertTrue(parse(one.addNote(id, Note(0, 0.0, 1.0, 60))).tracks[1].short(ShortMessage.PITCH_BEND).isEmpty())
    }
}
