package com.riffforge

import com.riffforge.model.*
import com.riffforge.storage.decodeProject
import com.riffforge.storage.encodeProject
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

class FlexTest {
    /** Four seconds of a file from its first second, which at 120 bpm is eight beats from the second bar. */
    private val start = Project().addTrack(Instrument.Audio).let { it.addClip(it.tracks[0].id, AudioClip("a.wav", 1.0), 4.0, 4.0) }
    private val Project.r get() = tracks[0].regions.first()
    private val Project.flex get() = r.clip!!.flex!!
    private val id = start.r.id
    private val on = start.setFlex(id, FlexMode.Polyphonic)
    private fun Project.plan(i: Int = 0) = tracks[0].regions[i].pieces(tempo).single().plan
    private fun Project.change(f: (Flex) -> Flex) = updateRegion(id) { it.copy(clip = it.clip!!.copy(flex = f(it.clip!!.flex!!))) }

    @Test fun `turning it on changes nothing until something moves`() {
        assertEquals(8.0, start.r.length, 1e-9)
        assertEquals(listOf(FlexMarker(1.0, 0.0), FlexMarker(5.0, 8.0)), on.flex.markers)
        assertNull(on.plan()); assertNull(start.plan())
        assertEquals(on, decodeProject(encodeProject(on)))
        assertEquals("through the tempo changes there are", 3, start.copy(tempoChanges = listOf(TempoChange(8.0, 60))).setFlex(id, FlexMode.Speed).let { assertNull(it.plan()); it.flex.markers.size })
        assertEquals(start, on.setFlex(id, null))
    }

    @Test fun `it follows the tempo, and off again it is as it was`() {
        val slow = on.copy(bpm = 60)
        val plan = slow.plan()!!
        assertEquals(8.0, plan.length, 1e-9); assertEquals(1.0, plan.source(0.0), 1e-9); assertEquals(3.0, plan.source(4.0), 1e-9)
        assertEquals(listOf(2.0, 8.0, 2.0, 0.0, 0.0, 1.0, 8.0, 5.0), plan.encode().toList())
        assertEquals("a region without it does not", 8.0, start.copy(bpm = 60).r.length, 0.0)
        val off = slow.setFlex(id, null)
        assertEquals(4.0, off.r.length, 1e-9); assertEquals(1.0, off.r.clip!!.offset, 1e-9); assertNull(off.r.clip!!.flex)
        // A change of tempo half way is a bend in the map.
        val both = on.copy(tempoChanges = listOf(TempoChange(8.0, 60))).plan()!!
        assertEquals(6.0, both.length, 1e-9); assertEquals(3.0, both.source(2.0), 1e-9); assertEquals(4.0, both.source(4.0), 1e-9)
    }

    @Test fun `the same audio has the same name`() {
        val moved = on.change { it.pin(3.0).move(1, 5.0) }
        val name = moved.plan()!!.name
        assertTrue(name.startsWith("flex:"))
        assertEquals("wherever it is", name, moved.updateRegion(id) { it.copy(start = 101.3) }.plan()!!.name)
        assertEquals("and however loud", name, moved.updateRegion(id) { it.copy(clip = it.clip!!.copy(gain = 0.5f)) }.plan()!!.name)
        assertNotEquals(name, moved.setFlex(id, FlexMode.Slicing).plan()!!.name)
        assertNotEquals(name, moved.change { it.move(1, 5.1) }.plan()!!.name)
        // Notes that were not touched are not part of it.
        val note = PitchNote(1.5, 2.0, 60.3f)
        val sung = moved.setFlex(id, FlexMode.Pitch).change { it.copy(notes = listOf(note)) }
        assertEquals(sung.plan()!!.name, sung.change { it.copy(notes = emptyList()) }.plan()!!.name)
        assertNotEquals(sung.plan()!!.name, sung.changePitch(id, setOf(0)) { it.copy(to = 60f) }.plan()!!.name)
        assertEquals(60.0, sung.changePitch(id, setOf(0)) { it.copy(to = 60f) }.plan()!!.encode().let { it[it.size - 5] }, 0.0)
    }

    @Test fun `markers stay in order`() {
        val f = on.flex.pin(3.0)
        assertEquals(4.0, f.markers[1].beat, 1e-9)
        assertSame(f, f.pin(3.005))
        assertEquals(8 - FlexGap, f.move(1, 99.0).markers[1].beat, 1e-9); assertEquals(FlexGap, f.move(1, -3.0).markers[1].beat, 1e-9)
        val moved = f.move(1, 6.0)
        assertEquals(2.0, moved.source(3.0), 1e-9); assertEquals(4.0, moved.source(7.0), 1e-9); assertEquals(7.0, moved.beat(4.0), 1e-9)
        assertEquals("evenly past the end", 6.0, moved.source(9.0), 1e-9)
        assertEquals(2, moved.unpin(1).markers.size); assertEquals(3, moved.unpin(0).markers.size); assertEquals(3, moved.unpin(2).markers.size)
        // Pulling the end stretches the region.
        assertEquals(12.0, on.r.moveMarker(1, 12.0).length, 1e-9)
        assertEquals("unless it is out of sight", 6.0, on.r.copy(length = 6.0).moveMarker(1, 12.0).length, 1e-9)
    }

    @Test fun `cut in two it plays the same, and joins again`() {
        val moved = on.change { it.pin(3.0).move(1, 5.0) }
        val cut = moved.splitRegion(id, 10.0)
        assertEquals(2, cut.tracks[0].regions.size)
        val whole = moved.r.pieces(moved.tempo).single(); val (a, b) = cut.tracks[0].regions.map { it.pieces(cut.tempo).single() }
        for (beat in listOf(4.0, 8.5, 9.9)) assertEquals(whole.source(moved.tempo, beat), a.source(cut.tempo, beat), 1e-9)
        for (beat in listOf(10.0, 11.0, 11.9)) assertEquals(whole.source(moved.tempo, beat), b.source(cut.tempo, beat), 1e-9)
        assertEquals(whole.source(moved.tempo, 10.0), b.plan!!.source(0.0), 1e-9)
        assertEquals(moved, cut.joinRegion(id).copy(nextId = moved.nextId))
        assertNull("not after one side has changed", cut.updateRegion(cut.tracks[0].regions[1].id) { it.copy(clip = it.clip!!.copy(flex = it.clip!!.flex!!.move(2, 7.0))) }.joinable(id))
    }

    @Test fun `takes keep it, and share one rendering`() {
        val moved = on.change { it.pin(3.0).move(1, 5.0) }
        val folder = moved.addPerformances(moved.tracks[0].id, listOf(Performance(4.0, 8.0, clip = AudioClip("b.wav")))).let { p -> p.updateRegion(p.r.id) { it.swipe(it.takes[0].id, 2.0, 4.0).swipe(it.takes[0].id, 6.0, 7.0) } }
        val parts = folder.r.pieces(folder.tempo).filter { it.clip.file == "a.wav" }
        assertEquals(2, parts.size); assertEquals(moved.plan()!!.name, parts[0].plan!!.name); assertEquals(parts[0].plan!!.name, parts[1].plan!!.name)
        val flat = folder.flattenTakes(folder.r.id)
        val whole = moved.r.pieces(moved.tempo).single()
        flat.tracks[0].regions.filter { it.clip!!.file == "a.wav" }.forEach { r -> assertEquals(whole.source(moved.tempo, r.start), r.clip!!.flex!!.source(0.0), 1e-9) }
        // The engine is told what to play and from how far in.
        val song = folder.encodeSong(listOf("a.wav", "b.wav", "flex")) { p -> if (p.plan != null) "flex" to folder.tempo.seconds(p.start) - folder.tempo.seconds(p.origin) else p.clip.file to p.source(folder.tempo, p.start) }
        assertEquals(listOf(0.0, 1.0, 2.0, 3.0, 3.5), (0 until song[2].toInt()).map { song[3 + it * 13 + 4] })
        assertEquals(listOf(1.0, 2.0, 1.0, 2.0, 1.0), (0 until song[2].toInt()).map { song[3 + it * 13 + 6] })
    }

    @Test fun `hits go to the grid`() {
        // Beats 0.1, 1.04, 2.2, 2.9 and 7.98 of the region.
        val hits = listOf(1.05, 1.52, 2.1, 2.45, 4.99)
        val q = on.quantizeAudio(id, hits, 1.0)
        listOf(0.0, 1.0, 2.0, 3.0).zip(hits).forEach { (beat, s) -> assertEquals(beat, q.flex.beat(s), 1e-9) }
        assertEquals(8.0, q.r.length, 0.0); assertEquals(5.0, q.flex.source(8.0), 1e-9)
        assertEquals(1.02, on.quantizeAudio(id, hits, 1.0, 0.5).flex.beat(1.52), 1e-9)
        // Two that want the same line cannot both have it.
        val near = on.quantizeAudio(id, listOf(2.0, 2.1), 1.0).flex
        assertEquals(2.0, near.beat(2.0), 1e-9); assertTrue(near.beat(2.1) > 2.0)
        assertEquals(on.flex, on.quantizeAudio(id, emptyList(), 1.0).flex)
        assertEquals(on, q.resetTiming(id)); assertEquals(start, q.setFlex(id, null))
        // The grid is the song's, not the region's.
        assertEquals(0.7, on.updateRegion(id) { it.copy(start = 4.3) }.quantizeAudio(id, listOf(1.4), 1.0).flex.beat(1.4), 1e-9)
    }

    @Test fun `a note moves without the ones past its neighbours`() {
        val notes = listOf(PitchNote(1.2, 1.6, 60f), PitchNote(1.8, 2.2, 62f), PitchNote(2.4, 2.8, 64f), PitchNote(3.0, 3.4, 65f))
        val f = on.flex.copy(notes = notes)
        val m = f.moveNote(1, 0.25)
        assertEquals(f.beat(1.8) + 0.25, m.beat(1.8), 1e-9); assertEquals(f.beat(2.2) + 0.25, m.beat(2.2), 1e-9)
        listOf(1.2, 2.8, 3.0, 3.4).forEach { assertEquals(f.beat(it), m.beat(it), 1e-9) }
        assertTrue(f.moveNote(1, 50.0).let { it.beat(2.2) < it.beat(2.8) && it.markers.zipWithNext().all { (a, b) -> b.beat > a.beat } })
        assertEquals(m, m.moveNote(1, 0.0))
    }

    @Test fun `notes are tuned to a key`() {
        assertEquals(61f, TuneScale.Chromatic.nearest(60.6f, 0)); assertEquals(60f, TuneScale.Major.nearest(60.6f, 0)); assertEquals(64f, TuneScale.Major.nearest(63.4f, 0)); assertEquals(63f, TuneScale.Minor.nearest(63.4f, 0))
        assertEquals(61f, TuneScale.Major.nearest(60.6f, 2))
        val p = on.setFlex(id, FlexMode.Pitch).change { it.copy(notes = listOf(PitchNote(1.2, 1.6, 60.4f), PitchNote(1.8, 2.2, 63.2f))) }
        assertEquals(listOf(60f, 64f), p.tune(id, emptySet(), TuneScale.Major, 0, 1f).flex.notes.map { it.to })
        assertEquals(listOf(60.4f, 63.6f), p.tune(id, setOf(1), TuneScale.Major, 0, 0.5f).flex.notes.map { it.to })
        val midi = p.tune(id, emptySet(), TuneScale.Major, 0, 1f).flexToMidi(id, Instrument.Piano)!!
        assertEquals(2, midi.tracks.size); assertEquals(listOf(60, 64), midi.tracks[1].regions[0].notes.map { it.pitch })
        assertEquals(0.4, midi.tracks[1].regions[0].notes[0].start, 1e-9); assertEquals(4.0, midi.tracks[1].regions[0].start, 0.0)
        assertNull(on.flexToMidi(id, Instrument.Piano))
    }

    /** What the engine would hear of [pitch], as a MIDI note for each hundredth of a second, or null. */
    private fun heard(frames: Int, hits: List<Double> = emptyList(), level: (Int) -> Float = { 0.2f }, pitch: (Int) -> Double?) =
        Heard(hits.toDoubleArray(), FloatArray(frames * 2) { i -> if (i % 2 == 1) level(i / 2) else pitch(i / 2)?.let { (440 * 2.0.pow((it - 69) / 12)).toFloat() } ?: 0f })

    @Test fun `notes are found`() {
        fun check(h: Heard, vararg want: Triple<Double, Double, Float>) {
            assertEquals(h.notes.toString(), want.size, h.notes.size)
            h.notes.zip(want).forEach { (n, w) -> assertEquals(w.first, n.start, 0.04); assertEquals(w.second, n.end, 0.04); assertEquals(w.third, n.centre, 0.12f) }
        }
        check(heard(300) { k -> if (k in 50 until 120) 60.2 else if (k in 150 until 260) 63.9 else null }, Triple(0.5, 1.2, 60.2f), Triple(1.5, 2.6, 63.9f))
        // Joined by a slide, a scale, and a wide vibrato that is all one note.
        check(heard(200) { k -> if (k < 95) 60.0 else if (k < 105) 60.0 + (k - 95) * 0.4 else 64.0 }, Triple(0.0, 1.0, 60f), Triple(1.0, 2.0, 64f))
        check(heard(160) { k -> listOf(60.0, 62.0, 64.0, 65.0)[k / 40] }, Triple(0.0, 0.4, 60f), Triple(0.4, 0.8, 62f), Triple(0.8, 1.2, 64f), Triple(1.2, 1.6, 65f))
        check(heard(300) { k -> 67 + 0.9 * sin(2 * PI * 5.5 * k / 100) }, Triple(0.0, 3.0, 67f))
        // Struck twice, a short breath, and blips that are not notes.
        check(heard(200, listOf(0.0, 1.0), { k -> 0.3f * 0.97f.pow(k % 100) }) { 57.0 }, Triple(0.0, 1.0, 57f), Triple(1.0, 2.0, 57f))
        check(heard(200, listOf(1.0)) { 57.0 }, Triple(0.0, 2.0, 57f))
        check(heard(200) { k -> if (k in 100..102) null else 57.0 }, Triple(0.0, 2.0, 57f))
        check(heard(200) { k -> if (k % 50 < 4) 57.0 else null })
        assertTrue(heard(0) { null }.notes.isEmpty())
    }
}
