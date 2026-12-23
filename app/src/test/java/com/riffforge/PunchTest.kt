package com.riffforge

import com.riffforge.model.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class PunchTest {
    private val song = Project(punchOn = true, punchStart = 8.0, punchEnd = 12.0).addTrack(Instrument.Audio).let { p -> p.addClip(p.tracks[0].id, AudioClip("old.wav"), 0.0, 12.0) }

    @Test fun `playback starts ahead of the range`() {
        assertEquals(Punch(0.0, 8.0, 12.0), song.punch(2.5)); assertEquals(Punch(4.0, 8.0, 12.0), song.punch(4.0))
        assertEquals("from past it, a bar before", Punch(4.0, 8.0, 12.0), song.punch(9.0))
        assertEquals(Punch(0.0, 0.0, 4.0), song.copy(punchStart = 0.0, punchEnd = 4.0).punch(30.0))
        assertEquals(Punch(8.0, 9.0, 12.0), song.copy(punchStart = 9.0).punch(20.0))
        val cycle = song.copy(loopOn = true, loopStart = 4.0, loopEnd = 10.0)
        assertEquals(Punch(4.0, 8.0, 10.0), cycle.punch(0.0)); assertNull(cycle.copy(loopEnd = 8.0).punch(0.0))
    }

    @Test fun `only the range is kept, over what was there`() {
        val punch = song.punch(4.0)!!
        // The file starts a beat before the range, and the sound arrives 50 ms late.
        val takes = song.punchesOf("new.wav", 0.05, 3.4, 7.0, punch)
        assertEquals(8.0, takes.single().start, 0.0); assertEquals(4.0, takes[0].length, 1e-9); assertEquals(0.55, takes[0].clip!!.offset, 1e-9)
        val p = song.addPerformances(song.tracks[0].id, takes); val r = p.tracks[0].regions.single()
        assertEquals(0.0 to 24.0, r.start to r.end)
        assertEquals(listOf("old.wav", "new.wav", "old.wav"), r.pieces(p.tempo).map { it.clip.file })
        assertEquals(listOf(0.0, 8.0, 12.0), r.pieces(p.tempo).map { it.start })
        assertEquals("the old recording goes on where it would have been", 6.0, r.pieces(p.tempo)[2].let { it.source(p.tempo, it.start) }, 1e-9)
        assertTrue("stopped too soon", song.punchesOf("new.wav", 0.05, 0.5, 7.0, punch).isEmpty())
        assertEquals("stopped halfway", 2.0, song.punchesOf("new.wav", 0.05, 1.5, 7.0, punch).single().length, 1e-9)
    }

    @Test fun `every pass of a cycle is a take`() {
        // A cycle of two bars is four seconds, and the range its last two beats.
        val p = song.copy(loopOn = true, loopStart = 8.0, loopEnd = 16.0, punchStart = 14.0, punchEnd = 16.0); val punch = p.punch(0.0)!!
        val takes = p.punchesOf("new.wav", 0.0, 0.5 + 1 + 4 + 0.1, 13.0, punch)
        assertEquals(listOf(0.5, 4.5), takes.map { it.clip!!.offset }); assertTrue(takes.all { it.start == 14.0 && it.length == 2.0 })
    }

    @Test fun `the old recording is silent only inside the range`() {
        val q = song.silenced(song.tracks[0].slot, 8.0, 12.0); val (a, b) = q.tracks[0].regions
        assertEquals(listOf(0.0, 8.0, 12.0, 24.0), listOf(a.start, a.end, b.start, b.end)); assertEquals(6.0, b.clip!!.offset, 1e-9); assertNotEquals(a.id, b.id)
        assertTrue(song.silenced(song.tracks[0].slot, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY).tracks[0].regions.isEmpty())
    }

    @Test fun `stems are what the mix is made of`() {
        var p = Project().addTrack(Instrument.Piano).addTrack(Instrument.Bass).addTrack(Instrument.Drums).addTrack(Instrument.Pad)
        p.tracks.take(3).forEach { t -> p = p.addNote(t.id, Note(0, 0.0, 1.0, 60, 0.8f)) }
        p = p.addBus(); val bus = p.buses.single(); val (piano, bass, drums) = p.tracks
        p = p.updateTrack(piano.id) { it.copy(output = bus.slot, name = "Keys/Left") }.updateTrack(drums.id) { it.copy(muted = true) }
        assertEquals(listOf(piano.slot, bass.slot), p.stems(StemKind.Tracks).map { it.slot })
        assertEquals("01 Keys_Left.wav", p.stems(StemKind.Tracks)[0].file)
        assertEquals(listOf(bass.slot, bus.slot), p.stems(StemKind.Outputs).map { it.slot })
        assertEquals("a solo counts", listOf(piano.slot), p.updateTrack(piano.id) { it.copy(soloed = true) }.stems(StemKind.Tracks).map { it.slot })
        assertEquals("Untitled", " ..".fileName())
    }
}
