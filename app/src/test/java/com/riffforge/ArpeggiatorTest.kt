package com.riffforge

import com.riffforge.model.*
import org.junit.Assert.*
import org.junit.Test

class ArpeggiatorTest {
    private fun note(at: Double, length: Double, pitch: Int) = Note(0, at, length, pitch, 1f)
    private fun Arpeggiator.of(vararg notes: Note) = play(notes.toList()).map { it.start to it.pitch }
    private val chord = arrayOf(note(0.0, 2.0, 67), note(0.0, 2.0, 60), note(0.0, 2.0, 64))

    @Test fun ordersAreAsNamed() {
        val pitches = { o: ArpOrder, octaves: Int -> Arpeggiator(order = o, octaves = octaves).of(*chord).map { it.second } }
        assertEquals(listOf(60, 64, 67, 60, 64, 67, 60, 64), pitches(ArpOrder.Up, 1))
        assertEquals(listOf(60, 64, 67, 72, 76, 79, 60, 64), pitches(ArpOrder.Up, 2))
        assertEquals(listOf(67, 64, 60, 67, 64, 60, 67, 64), pitches(ArpOrder.Down, 1))
        assertEquals(listOf(60, 64, 67, 64, 60, 64, 67, 64), pitches(ArpOrder.UpDown, 1))
        assertEquals(24, pitches(ArpOrder.Chord, 1).size)
        val random = Arpeggiator(order = ArpOrder.Random)
        assertEquals(listOf(0, 3, 3, 0, 0, 3, 3, 3, 3, 4, 2, 0), List(12) { random.pick(5, 0, it.toLong()) })  // the same as in engine_tests.cpp
    }

    @Test fun stepsKeepToTheSong() {
        val eighths = Arpeggiator(rate = ArpRate.Eighth, swing = 75, gate = 50)
        val out = eighths.play(listOf(note(1.0, 2.0, 60)))
        assertEquals(listOf(1.0, 1.75, 2.0, 2.75), out.map { it.start })
        assertEquals(listOf(0.375, 0.125, 0.375, 0.125), out.map { it.length })
        // A little late still counts, much later waits. A new chord begins again, though the old one overlaps by nothing.
        assertEquals(listOf(0.05, 0.25, 0.5, 0.75), Arpeggiator().of(note(0.05, 0.9, 60)).map { it.first })
        assertEquals(listOf(0.25, 0.5, 0.75), Arpeggiator().of(note(0.1, 0.9, 60)).map { it.first })
        assertEquals(listOf(60, 64, 60, 64, 62, 65, 62, 65), Arpeggiator().of(note(0.0, 1.0, 60), note(0.0, 1.0, 64), note(1.0, 1.0, 62), note(1.0, 1.0, 65)).map { it.second })
        assertEquals(emptyList<Any>(), Arpeggiator().of())
        assertEquals(127, Arpeggiator(octaves = 4).of(note(0.0, 1.0, 127)).maxOf { it.second })
        assertEquals("a note between two steps is not on either", 0, Arpeggiator(rate = ArpRate.Quarter).of(note(0.4, 0.2, 60)).size)
    }

    private fun song(i: Instrument, arp: Arpeggiator?) = Project().addTrack(i).let { p ->
        chord.fold(p) { q, n -> q.addNote(p.tracks[0].id, n) }.updateTrack(p.tracks[0].id) { it.copy(arp = arp) }
    }

    @Test fun theSongIsHeardArpeggiated() {
        val p = song(Instrument.Lead, Arpeggiator())
        assertEquals(3, p.tracks[0].regions[0].notes.size)
        assertEquals(listOf(60, 64, 67, 60, 64, 67, 60, 64), p.flatten().map { it.pitch })
        assertEquals(3, song(Instrument.Lead, Arpeggiator(on = false)).flatten().size)
        // On strings each note is fingered, higher octaves too.
        val g = song(Instrument.Guitar, Arpeggiator(octaves = 2)).flatten()
        assertEquals(8, g.size); assertTrue(g.all { it.technique.string >= 0 })
        assertEquals(8, p.toMidi().let(::notesIn))
    }
    private fun notesIn(midi: ByteArray) = importMidi(midi, "x").project.tracks[0].regions.sumOf { it.notes.size }

    @Test fun writtenOutItSoundsTheSame() {
        val p = song(Instrument.Lead, Arpeggiator(octaves = 2, swing = 60))
        val q = p.writeArpeggio(p.tracks[0].id)
        assertFalse(q.tracks[0].arp!!.on)
        assertEquals(8, q.tracks[0].regions[0].notes.size)
        assertEquals(8, q.tracks[0].regions[0].notes.map { it.id }.toSet().size)
        assertEquals(p.flatten().map { Triple(it.start, it.end, it.pitch) }, q.flatten().map { Triple(it.start, it.end, it.pitch) })
        assertSame(q, q.writeArpeggio(q.tracks[0].id))
    }

    @Test fun settingsReachTheEngine() {
        assertEquals(0, Arpeggiator(on = false).encode())
        assertEquals(1 or (2 shl 1) or (2 shl 4) or (3 shl 7) or (55 shl 9) or (62 shl 16), Arpeggiator(order = ArpOrder.UpDown, rate = ArpRate.Eighth, octaves = 4, gate = 55, swing = 62).encode())
    }

    @Test fun latchedKeysGoOnUntilTheNextChord() {
        val l = Latch()
        assertTrue(l.press(60).isEmpty()); assertTrue(l.press(64).isEmpty())
        assertFalse(l.lift(60, true)); assertTrue(l.press(67).isEmpty())  // one still down, so it joins
        assertFalse(l.lift(64, true)); assertFalse(l.lift(67, true))
        assertEquals(setOf(60, 64, 67), l.press(62).toSet())
        assertFalse(l.lift(62, true)); assertEquals(listOf(62), l.clear()); assertTrue(l.clear().isEmpty())
        l.press(60); assertTrue("not latched", l.lift(60, false))
        assertTrue("went down before it was on", l.lift(50, true))
    }
}
