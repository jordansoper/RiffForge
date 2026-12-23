package com.riffforge

import com.riffforge.model.*
import com.riffforge.storage.decodeProject
import com.riffforge.storage.encodeProject
import org.junit.Assert.*
import org.junit.Test

class TakesTest {
    private fun midi(pitch: Int, beats: Int = 8) = Performance(4.0, beats.toDouble(), (0 until beats).map { Note(0, it.toDouble(), 0.9, pitch) })
    private val start = Project().addTrack(Instrument.Piano)
    private val track = start.tracks[0].id
    /** Three takes of eight beats from the second bar, each of one pitch. */
    private val folder = start.addPerformances(track, listOf(midi(60), midi(62), midi(64)))
    private val Project.r get() = tracks[0].regions.first()
    private fun Project.edited(f: (Project) -> Project) = f(this).refreshed(this)
    private fun Region.pitches() = notes.sortedBy { it.start }.map { it.pitch }
    private fun Project.swiped(take: Int, a: Double, b: Double) = edited { p -> p.updateRegion(r.id) { it.swipe(it.takes[take].id, a, b) } }
    private fun Project.idsAreUnique() = tracks.flatMap { t -> t.regions.flatMap { r -> listOf(r.id) + r.takes.map { it.id } + (if (r.isFolder) r.takes.flatMap { it.notes } else r.notes).map { it.id } } }.let { assertEquals(it.size, it.toSet().size); assertTrue(it.max() < nextId) }

    @Test fun `one recording is a region, several are takes with the last heard`() {
        val one = start.addPerformances(track, listOf(midi(60)))
        assertFalse(one.r.isFolder); assertEquals(8, one.r.notes.size)
        assertEquals(listOf("Take 1", "Take 2", "Take 3"), folder.r.takes.map { it.name })
        assertEquals(List(8) { 64 }, folder.r.pitches())
        folder.idsAreUnique()
        val over = one.addPerformances(track, listOf(midi(72, 4)))
        assertEquals(1, over.tracks[0].regions.size)
        assertEquals(List(4) { 72 } + List(4) { 60 }, over.r.pitches())
        // A few beats of one more pass do not replace a whole one.
        assertEquals(List(8) { 62 }, start.addPerformances(track, listOf(midi(60), midi(62), midi(64, 3))).r.pitches())
    }

    @Test fun `swiping makes a comp`() {
        val p = folder.swiped(0, 2.0, 5.0).swiped(1, 4.0, 6.0)
        assertEquals(listOf(64, 64, 60, 60, 62, 62, 64, 64), p.r.pitches())
        assertEquals(4, p.r.comp.size)
        assertEquals(1, p.swiped(1, -3.0, 99.0).r.comp.size)
        assertEquals(listOf(64, 64, 60, 60, 60, 62, 64, 64), p.updateRegion(p.r.id) { it.moveJoin(2, 5.0) }.r.pitches())
        assertEquals(List(8) { 60 }, p.r.solo(p.r.takes[0].id).pitches())
        assertEquals(listOf(62, 62, 60, 60, 62, 62, 64, 64), p.r.choose(p.r.takes[1].id, 1.0).pitches())
        // Notes stop where the next take takes over.
        val cut = folder.swiped(0, 0.0, 2.5)
        assertEquals(0.5, cut.r.notes.first { it.start == 2.0 }.length, 1e-9)
        assertEquals(p, decodeProject(encodeProject(p)))
    }

    @Test fun `editing the comp edits the takes it came from`() {
        val p = folder.swiped(0, 0.0, 2.5)
        val first = p.r.notes.first { it.start == 0.0 }; val short = p.r.notes.first { it.start == 2.0 }
        val q = p.edited { it.mapNotes(it.r.id, setOf(first.id, short.id)) { n -> n.copy(pitch = 48) } }
        assertEquals(listOf(48, 60, 48), q.r.takes[0].notes.take(3).map { it.pitch })
        assertEquals("cut only in the comp", 0.9, q.r.takes[0].notes[2].length, 1e-9)
        assertEquals(p.r.takes[2], q.r.takes[2])
        val fewer = q.edited { it.deleteNotes(it.r.id, setOf(first.id)) }
        assertEquals(7, fewer.r.takes[0].notes.size)
        val more = q.edited { it.addNote(track, Note(0, 4.0 + 5.5, 0.25, 80)) }
        assertEquals(9, more.r.takes[2].notes.size); assertTrue(more.r.notes.any { it.pitch == 80 && it.start == 5.5 })
        // Moving a note into another take's part keeps it in its own, and heard.
        val moved = q.edited { it.mapNotes(it.r.id, setOf(first.id)) { n -> n.copy(start = 6.25) } }
        assertTrue(moved.r.notes.any { it.id == first.id && it.start == 6.25 }); assertTrue(moved.r.takes[0].notes.any { it.id == first.id })
    }

    @Test fun `folders can be split, copied, flattened and unpacked`() {
        val p = folder.swiped(0, 2.0, 5.0)
        val split = p.edited { it.splitRegion(it.r.id, 7.0) }
        assertEquals(listOf(3.0, 5.0), split.tracks[0].regions.map { it.length })
        assertEquals(p.r.pitches(), split.tracks[0].regions.flatMap { it.pitches() })
        split.idsAreUnique()
        assertEquals(List(5) { 62 }, split.tracks[0].regions[1].let { it.solo(it.takes[1].id) }.pitches())
        val twice = p.edited { it.duplicateRegion(it.r.id) }
        twice.idsAreUnique(); assertEquals(p.r.pitches(), twice.tracks[0].regions[1].pitches())
        p.duplicateTrack(track).idsAreUnique()
        val flat = p.edited { it.flattenTakes(it.r.id) }
        assertFalse(flat.r.isFolder); assertEquals(p.r.notes, flat.r.notes)
        val apart = p.edited { it.unpackTakes(it.r.id)!! }
        assertEquals(listOf(false, true, true, true), apart.tracks.map { it.muted }); assertEquals(4, apart.tracks.map { it.slot }.toSet().size)
        assertEquals(List(8) { 62 }, apart.tracks[2].regions[0].pitches()); apart.idsAreUnique()
        val joined = split.edited { it.joinRegion(it.r.id) }
        assertEquals(p.r.pitches(), joined.r.pitches()); assertFalse(joined.r.isFolder)
    }

    @Test fun `deleting a take leaves no hole, and one take left is a region`() {
        val p = folder.swiped(0, 2.0, 5.0)
        val q = p.deleteTake(p.r.id, p.r.takes[2].id)
        assertEquals(listOf(62, 62, 60, 60, 60, 62, 62, 62), q.r.pitches())
        val last = q.deleteTake(q.r.id, q.r.takes[1].id)
        assertFalse(last.r.isFolder); assertEquals(List(8) { 60 }, last.r.pitches())
    }

    @Test fun `overlapping regions can be packed`() {
        val p = start.addRegion(track, 0.0, 8.0).addRegion(track, 4.0, 8.0).addRegion(track, 20.0, 4.0)
        val q = p.packRegions(p.tracks[0].regions[0].id)
        assertEquals(listOf(20.0, 0.0), q.tracks[0].regions.map { it.start }); assertEquals(12.0, q.tracks[0].regions[1].length, 0.0)
        assertEquals(listOf(0.0 to 4.0, 4.0 to 12.0), q.tracks[0].regions[1].compParts().map { it.first to it.second })
    }

    @Test fun `audio round the cycle becomes takes of one file`() {
        // 120 bpm: a cycle of eight beats is four seconds.
        val p = Project(loopOn = true, loopStart = 8.0, loopEnd = 16.0).addTrack(Instrument.Audio).let { p ->
            p.addPerformances(p.tracks[0].id, p.passesOf("a.wav", 0.05, 10.5, 8.0))
        }
        assertEquals(listOf(0.05, 4.05, 8.05), p.r.takes.map { it.clip!!.offset }); assertEquals(listOf(8.0, 8.0, 5.0), p.r.takes.map { it.length })
        assertEquals(2, p.passesOf("a.wav", 0.0, 8.4, 8.0).size); assertEquals(1, p.passesOf("a.wav", 0.0, 3.0, 8.0).size)
        val q = p.updateRegion(p.r.id) { it.solo(it.takes[0].id).swipe(it.takes[2].id, 2.0, 99.0) }
        val pieces = q.r.pieces(q.tempo)
        assertEquals(listOf(8.0 to 10.0, 10.0 to 13.0, 13.0 to 16.0), pieces.map { it.start to it.end })
        // Each part comes from its own moment of its take: two beats in is one second.
        listOf(0.05, 9.05, 0.05 + 2.5).zip(pieces) { want, p -> assertEquals(want, p.source(q.tempo, p.start), 1e-9) }
        assertEquals(3, pieces.map { it.id }.toSet().size); assertTrue(pieces.all { it.id > 0 && it.id.toDouble().toLong() == it.id })
        assertEquals(setOf("a.wav"), q.audioFiles())
        assertEquals(3.0, q.encodeSong(listOf("a.wav"))[2], 0.0)
        val flat = q.flattenTakes(q.r.id)
        pieces.zip(flat.tracks[0].regions) { p, r -> assertEquals(p.source(q.tempo, p.start), r.clip!!.offset, 1e-9) }
        val split = q.splitRegion(q.r.id, 11.0)
        assertEquals(pieces.sumOf { it.end - it.start }, split.tracks[0].regions.flatMap { it.pieces(split.tempo) }.sumOf { it.end - it.start }, 1e-9)
        assertEquals(9.55, split.tracks[0].regions[1].pieces(split.tempo)[0].let { it.source(split.tempo, it.start) }, 1e-9)
    }
}
