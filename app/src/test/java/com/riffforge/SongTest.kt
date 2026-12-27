package com.riffforge

import com.riffforge.model.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class SongTest {
    private val threeFour = TimeSignature(3, 4)
    private fun song() = Project(bpm = 120).setSongPoint(2, "Verse", 60, threeFour).setSongPoint(4, "Chorus", null, TimeSignature(4, 4))
    private fun withNotes(vararg n: Note): Project = Project(nextId = 100).addTrack(Instrument.Piano).let { p ->
        p.updateTrack(p.tracks[0].id) { it.copy(regions = listOf(Region(50, 4.0, 8.0, n.toList()))) }.copy(nextId = 200)
    }
    private fun Project.notes(region: Int = 0) = tracks[0].regions[region].notes.sortedBy { it.start }

    @Test fun `bars follow time signature changes`() {
        val b = song().bars
        assertEquals(listOf(0.0, 4.0, 8.0, 11.0, 14.0, 18.0), (0..5).map(b::barStart))
        for (bar in 0..8) { assertEquals(bar, b.bar(b.barStart(bar))); assertEquals(bar, b.bar(b.barStart(bar + 1) - 0.01)) }
        assertEquals(BarBeat(3, 2, 0.5), b.position(13.5))
        assertEquals(-1, b.bar(-1.0))
        assertEquals(14.0, b.up(11.5), 1e-9); assertEquals(11.0, b.up(11.0), 1e-9)
    }

    @Test fun `tempo map converts both ways`() {
        val t = song().tempo
        assertEquals(4.0, t.seconds(8.0), 1e-9); assertEquals(7.0, t.seconds(11.0), 1e-9)
        for (beat in listOf(0.0, 3.3, 8.0, 9.7, 40.0)) assertEquals(beat, t.beat(t.seconds(beat)), 1e-9)
        assertEquals(120, t.bpm(7.99)); assertEquals(60, t.bpm(8.0))
    }

    @Test fun `song points can be cleared and bar one sets the project itself`() {
        val p = song().setSongPoint(2, null, null, null).setSongPoint(0, null, 90, threeFour)
        assertTrue(p.tempoChanges.isEmpty()); assertEquals(1, p.meterChanges.size)
        assertEquals(listOf("Chorus"), p.markers.map { it.name })
        assertEquals(90, p.bpm); assertEquals(threeFour, p.timeSignature)
    }

    @Test fun `swing delays the second of each pair and can be changed`() {
        val p = withNotes(*Array(4) { Note(it + 1L, it * 0.5, 0.25, 60) })
        val hard = p.swing(50, setOf(1, 2, 3, 4), 0.5, 0.66)
        assertArrayEquals(doubleArrayOf(0.0, 0.66, 1.0, 1.66), hard.notes().map { it.start }.toDoubleArray(), 1e-9)
        val straight = hard.swing(50, setOf(1, 2, 3, 4), 0.5, 0.5)
        assertArrayEquals(doubleArrayOf(0.0, 0.5, 1.0, 1.5), straight.notes().map { it.start }.toDoubleArray(), 1e-9)
    }

    @Test fun `humanize stays in bounds and keeps chords together`() {
        val p = withNotes(Note(1, 0.0, 1.0, 60, 1f), Note(2, 2.0, 1.0, 60, 0.5f), Note(3, 2.0, 1.0, 67, 0.5f)).humanize(50, setOf(1, 2, 3), 0.05, 0.1f, Random(4))
        val (a, b, c) = p.tracks[0].regions[0].notes.sortedBy { it.id }
        assertTrue(a.start in 0.0..0.05 && a.velocity <= 1f)
        assertEquals(b.start, c.start, 0.0); assertEquals(2.0, b.start, 0.05); assertNotEquals(2.0, b.start, 1e-9)
    }

    @Test fun `splitting and joining`() {
        val p = withNotes(Note(1, 0.0, 6.0, 60), Note(2, 5.0, 1.0, 62)).splitRegion(50, 8.0)
        assertEquals(listOf(4.0 to 4.0, 8.0 to 4.0), p.tracks[0].regions.map { it.start to it.length })
        assertEquals(4.0, p.notes()[0].length, 1e-9); assertEquals(1.0, p.notes(1)[0].start, 1e-9)
        val joined = p.joinRegion(50)
        assertEquals(8.0, joined.tracks[0].regions.single().length, 1e-9)
        assertEquals(listOf(0.0, 5.0), joined.notes().map { it.start })
        assertSame(p, p.splitRegion(50, 4.0))
    }

    @Test fun `split audio carries on from the same place`() {
        val start = song().addTrack(Instrument.Audio)
        val p = start.addClip(start.tracks[0].id, AudioClip("a.wav", 0.25), 4.0, 8.0)
        val r = p.tracks[0].regions[0]
        assertEquals(14.0, r.end, 1e-9)  // two seconds at 120, then six at 60
        val cut = p.splitRegion(r.id, 9.0); val second = cut.tracks[0].regions[1]
        assertEquals(3.25, second.clip!!.offset, 1e-9)
        assertEquals(second.id, cut.joinable(r.id)?.id)
        assertEquals(r, cut.joinRegion(r.id).tracks[0].regions.single())
        assertNull(cut.updateRegion(second.id) { it.copy(clip = AudioClip("b.wav", 3.25)) }.joinable(r.id))
    }

    @Test fun `deleting a bus or track cleans up what pointed at it`() {
        var p = Project().addTrack(Instrument.Guitar).addTrack(Instrument.Drums).addBus()
        val (guitar, drums) = p.tracks; val bus = p.buses[0]
        assertEquals(MaxTracks, bus.slot)
        p = p.updateTrack(guitar.id) { it.copy(output = bus.slot, sends = mapOf(bus.slot to 0.5f), effects = listOf(EffectSlot(EffectType.Compressor, values = mapOf(SidechainParam to drums.slot + 1f)))) }
        val clean = p.deleteTrack(bus.id).deleteTrack(drums.id).tracks.single()
        assertNull(clean.output); assertTrue(clean.sends.isEmpty())
        assertEquals(0f, clean.effects[0].values[SidechainParam] ?: 0f)
    }

    @Test fun `automation points are ordered and interpolated`() {
        val t = Project().addTrack(Instrument.Pad).tracks[0].withAutomation(null to VolumeParam, listOf(AutomationPoint(8.0, 1f), AutomationPoint(4.0, 0f)))
        val points = t.automationOf(null to VolumeParam)!!.points
        assertEquals(listOf(0f, 0.25f, 1f), listOf(0.0, 5.0, 99.0).map(points::valueAt))
        assertTrue(t.withAutomation(null to VolumeParam, emptyList()).automation.isEmpty())
    }

    /** The order here is a contract with Arrangement::decodeSong. */
    @Test fun `song encoding`() {
        var p = song().addTrack(Instrument.Audio).addTrack(Instrument.Drums)
        val (audio, drums) = p.tracks
        p = p.addClip(audio.id, AudioClip("b.wav", 0.5, 0.8f), 0.0, 1.0)
            .updateTrack(drums.id) { it.copy(samples = mapOf(36 to "a.wav")).withAutomation(EffectType.Eq to 2, listOf(AutomationPoint(1.0, 3f))) }
        p = p.updateRegion(p.tracks[0].regions[0].id) { it.copy(fadeIn = Fade(1.0, EvenPower)) }
        assertEquals(setOf("a.wav", "b.wav"), p.audioFiles())
        val id = p.tracks[0].regions[0].id.toDouble()
        assertArrayEquals(
            doubleArrayOf(1.0, 8.0, 60.0, 2.0, 8.0, 3.0, 4.0, 14.0, 4.0, 4.0, 1.0, 0.0, 2.0, id, 0.0, 0.5, 0.8f.toDouble(), 1.0, 0.0, 0.5, 0.5, 0.0, 0.0, 1.0, 1.0, 1.0, 36.0, 0.0, -1.0, -1.0, 0.0, 1.0, 1.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.02, 1.0, 1.0, EffectType.Eq.ordinal.toDouble(), 2.0, 1.0, 1.0, 3.0, 0.0),
            p.encodeSong(listOf("a.wav", "b.wav")), 1e-9,
        )
    }
}
