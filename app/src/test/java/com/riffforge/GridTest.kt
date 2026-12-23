package com.riffforge

import com.riffforge.model.*
import com.riffforge.storage.decodeProject
import com.riffforge.storage.encodeProject
import org.junit.Assert.*
import org.junit.Test

class GridTest {
    private fun notes(pitch: Int, vararg at: Double) = at.map { Note(0, it, 0.5, pitch) }
    private val empty = Project().addTrack(Instrument.Piano).addTrack(Instrument.Drums).addTrack(Instrument.Audio)
    private val piano = empty.tracks[0].id; private val drums = empty.tracks[1].id; private val audio = empty.tracks[2].id
    /** The piano has 8 beats of C in the song, and cells of one bar and two. */
    private val base = empty.addPerformances(piano, listOf(Performance(0.0, 16.0, notes(60, *DoubleArray(16) { it.toDouble() }))))
        .putCell(piano, 1, Region(0, 0.0, 4.0, notes(72, 0.0, 3.0))).putCell(piano, 2, Region(0, 0.0, 8.0, notes(76, 0.0, 7.75)))
        .putCell(drums, 1, Region(0, 0.0, 4.0, notes(36, 0.0, 2.0)), loop = false)
    private fun cell(track: Long, scene: Long, p: Project = base) = p.track(track)!!.cell(scene)!!.region.id
    private fun Project.heard(track: Long) = track(track)!!.let { t -> Project(tracks = listOf(t)).flatten().sortedBy { it.start }.joinToString(" ") { "${it.pitch}@${it.start}" + if (it.end - it.start == 0.5) "" else "-${it.end}" } }
    private fun Project.idsAreUnique() = tracks.flatMap { t -> t.material.flatMap { r -> listOf(r.id) + r.takes.map { it.id } + r.notes.map { it.id } } }.let { assertEquals(it.size, it.toSet().size); assertTrue(it.max() < nextId) }

    @Test fun `launches fall on the grid`() {
        fun at(g: LaunchGrid, beat: Double, p: Project = Project()) = p.copy(grid = g).launchBeat(beat)
        assertEquals(4.0, at(LaunchGrid.Bar, 0.1), 0.0); assertEquals(4.0, at(LaunchGrid.Bar, 4.0), 0.0); assertEquals(0.0, at(LaunchGrid.Bar, -2.0), 0.0)
        assertEquals(16.0, at(LaunchGrid.FourBars, 4.1), 0.0); assertEquals(16.0, at(LaunchGrid.TwoBars, 9.0), 0.0)
        assertEquals(5.0, at(LaunchGrid.Quarter, 4.6), 1e-9); assertEquals(4.5, at(LaunchGrid.Eighth, 4.5), 1e-9)
        // In 7/8 a half note does not fit evenly: every bar line is a place to start.
        val odd = Project(timeSignature = TimeSignature(7, 8))
        assertEquals(3.5, at(LaunchGrid.Half, 2.5, odd), 1e-9); assertEquals(7.0, at(LaunchGrid.Bar, 3.6, odd), 1e-9)
    }

    @Test fun `a launched cell takes over from the song and goes round`() {
        val jam = Jam().queue(piano, 4.0, cell(piano, 1))
        val p = base.performed(jam, 0.0, 16.0)
        assertEquals("60@0.0 60@1.0 60@2.0 60@3.0 72@4.0 72@7.0 72@8.0 72@11.0 72@12.0 72@15.0", p.heard(piano))
        assertEquals("", p.heard(drums))
        assertFalse(base.copy(loopOn = true).performed(jam, 0.0, 16.0).loopOn)
        // What is still to come has the same ids each time, so that audio carries on when more is written.
        val later = base.performed(jam, 9.0, 32.0).track(piano)!!.regions
        assertTrue(later.none { it.start == 4.0 })
        assertEquals(p.track(piano)!!.regions.last().id, later.find { it.start == 12.0 }!!.id)
        assertEquals(later.size, later.map { it.id }.toSet().size)
    }

    @Test fun `cells follow one another, stop, and give way to the song`() {
        val jam = Jam().queue(piano, 0.0, cell(piano, 2)).queue(piano, 4.0, cell(piano, 1)).queue(piano, 6.0, null).queue(piano, 12.0, null, song = true).queue(drums, 4.0, cell(drums, 1))
        val p = base.performed(jam, 0.0, 64.0)
        assertEquals("76@0.0 72@4.0 60@12.0 60@13.0 60@14.0 60@15.0", p.heard(piano))
        assertEquals("36@4.0 36@6.0", p.heard(drums))  // once only
        assertEquals(cell(piano, 2), jam.now(piano, 3.9)!!.cell); assertEquals(4.0, jam.next(piano, 0.0)!!.let { jam.now(piano, 5.0)!!.at }, 0.0)
        assertTrue(jam.now(drums, 5.0)!!.sounds(base.track(drums)!!.cell(1)!!, 5.0)); assertFalse(jam.now(drums, 9.0)!!.sounds(base.track(drums)!!.cell(1)!!, 9.0))
        assertEquals(setOf(piano), jam.cancel(drums, 1.0).turns.keys)
        // What was queued for the same moment is replaced.
        assertEquals(1, Jam().queue(piano, 4.0, 1).queue(piano, 4.0, 2).turns[piano]!!.size)
        assertEquals(listOf(8.0), jam.restart(8.0).turns.values.flatten().map { it.at })
    }

    @Test fun `long notes end where the next cell starts`() {
        val p = base.putCell(piano, 3, Region(0, 0.0, 16.0, listOf(Note(0, 0.0, 16.0, 40))))
        assertEquals("40@0.0-4.0 72@4.0 72@7.0", p.performed(Jam().queue(piano, 0.0, cell(piano, 3, p)).queue(piano, 4.0, cell(piano, 1, p)), 0.0, 8.0).heard(piano))
    }

    @Test fun `a performance becomes part of the song`() {
        val jam = Jam().queue(piano, 4.0, cell(piano, 1)).queue(piano, 8.0, null).queue(drums, 4.0, cell(drums, 1))
        val p = base.keep(jam, 0.0, 12.0)
        assertEquals("60@0.0 60@1.0 60@2.0 60@3.0 72@4.0 72@7.0 60@12.0 60@13.0 60@14.0 60@15.0", p.heard(piano))
        assertEquals("36@4.0 36@6.0", p.heard(drums))
        assertSame(base.track(audio)!!.regions, p.track(audio)!!.regions)
        assertEquals(base.track(piano)!!.cells, p.track(piano)!!.cells)
        p.idsAreUnique()
        assertEquals(p, p.refreshed(base))
        // Joined half-way, what came before stays, and the cell is where it was in its round.
        assertEquals("60@0.0 60@1.0 60@2.0 60@3.0 60@4.0 60@5.0 72@7.0 72@8.0 60@10.0", base.keep(Jam().queue(piano, 4.0, cell(piano, 1)), 6.0, 10.0).heard(piano).substringBefore(" 60@11"))
        // A track that went back to the song has it whole.
        val back = base.keep(Jam().queue(piano, 4.0, cell(piano, 1)).queue(piano, 8.0, null, true), 0.0, 12.0)
        assertEquals(listOf(0.0 to 4.0, 4.0 to 8.0, 8.0 to 16.0), back.track(piano)!!.regions.map { it.start to it.end })
        assertSame(base, base.keep(Jam(), 0.0, 8.0).let { if (it == base) base else it })
    }

    @Test fun `audio cells keep their place in the file, with Flex and in takes`() {
        val clip = AudioClip("a.wav", 0.5)
        val p = empty.putCell(audio, 1, Region(0, 0.0, 8.0, clip = clip))
        val jam = Jam().queue(audio, 4.0, cell(audio, 1, p)).queue(audio, 18.0, null)
        val pieces = p.performed(jam, 0.0, 64.0).track(audio)!!.regions.flatMap { it.pieces(p.tempo) }
        assertEquals(listOf(4.0 to 12.0, 12.0 to 18.0), pieces.map { it.start to it.end })
        assertTrue(pieces.all { it.source(p.tempo, it.start) == 0.5 })
        // Cut short, stretched audio must still be the audio that was worked out for the whole cell.
        val flexed = p.setFlex(cell(audio, 1, p), FlexMode.Polyphonic).let { q -> q.updateRegion(cell(audio, 1, p)) { it.copy(clip = it.clip!!.copy(flex = it.clip!!.flex!!.pin(2.0).let { f -> f.move(1, 4.5) })) } }
        val own = flexed.track(audio)!!.cell(1)!!.region.pieces(flexed.tempo).single().plan!!.name
        val cut = flexed.performed(jam, 0.0, 64.0).track(audio)!!.regions.flatMap { it.pieces(flexed.tempo) }
        assertEquals(listOf(4.0 to 12.0, 12.0 to 18.0), cut.map { it.start to it.end })
        assertEquals(setOf(own), cut.map { it.plan!!.name }.toSet())
        assertEquals(2, cut.map { it.id }.toSet().size)
        // Kept, they are ordinary regions with the same sound, and joining half-way finds the same moment.
        val kept = flexed.keep(jam, 6.0, 18.0); kept.idsAreUnique()
        val r = kept.track(audio)!!.regions
        assertEquals(listOf(6.0 to 12.0, 12.0 to 18.0), r.map { it.start to it.end })
        assertEquals(cut[0].source(flexed.tempo, 7.0), r[0].pieces(kept.tempo).single().source(kept.tempo, 7.0), 1e-6)
        assertEquals(setOf("a.wav"), p.audioFiles())
    }

    @Test fun `regions are copied to cells of whole bars`() {
        val id = base.track(piano)!!.regions[0].id
        val p = base.updateRegion(id) { it.copy(start = 4.0, length = 8.2) }.regionToCell(id, piano, 4)
        p.track(piano)!!.cell(4)!!.region.let { assertEquals(0.0, it.start, 0.0); assertEquals(8.0, it.length, 0.0); assertEquals(16, it.notes.size) }
        p.idsAreUnique()
        assertEquals(12.0, Project().wholeBars(9.0), 0.0); assertEquals(4.0, Project().wholeBars(0.3), 0.0)
        assertEquals(3, p.duplicateTrack(piano).also { it.idsAreUnique() }.tracks.find { it.name == "Grand Piano copy" }!!.cells.size)
    }

    @Test fun `cells are edited like regions`() {
        val id = cell(piano, 1)
        val more = base.addNote(piano, Note(0, 5.0, 0.5, 50), id)  // just past the end: it grows
        assertEquals(8.0, more.regionOf(id)!!.length, 0.0); assertEquals(base.track(piano)!!.regions, more.track(piano)!!.regions)
        assertSame(base, base.addNote(piano, Note(0, 40.0, 0.5, 50), id))
        assertEquals(1, base.deleteRegion(id).track(piano)!!.cells.size)
        assertNull(base.joinable(cell(piano, 2))); assertEquals(emptyList<Region>(), base.overlapping(id)); assertSame(base, base.splitRegion(id, 2.0))
        // Players and patterns work in cells, and what is written by hand there is kept.
        val played = base.newCell(drums, 3, RegionKind.Player).let { it.refreshed(base) }
        val new = cell(drums, 3, played)
        assertTrue(played.regionOf(new)!!.notes.size > 16)
        val byHand = played.deleteNotes(new, setOf(played.regionOf(new)!!.notes[0].id)).refreshed(played)
        assertNull(byHand.regionOf(new)!!.session)
        assertEquals(8.0, played.updateRegion(new) { it.copy(length = 8.0) }.refreshed(played).regionOf(new)!!.notes.maxOf { it.start }, 1.5)
        assertNotNull(base.newCell(drums, 3, RegionKind.Pattern).refreshed(base).track(drums)!!.cell(3)!!.region.pattern)
    }

    @Test fun `scenes come and go`() {
        val p = base.duplicateScene(1)
        assertEquals(listOf("Scene 1", "Scene 1 copy", "Scene 2", "Scene 3", "Scene 4"), p.scenes.map { it.name }); p.idsAreUnique()
        assertFalse(p.track(drums)!!.cell(5)!!.loop)
        assertEquals(1, p.deleteScene(1).track(drums)!!.cells.size)
        assertEquals("Scene 6", p.addScene().scenes.last().name)
        assertEquals(1, Project(scenes = listOf(Scene(3, "a"))).deleteScene(3).scenes.size)
    }

    @Test fun `the grid is saved, and older projects get one`() {
        assertEquals(base.copy(grid = LaunchGrid.TwoBars), decodeProject(encodeProject(base.copy(grid = LaunchGrid.TwoBars))))
        assertEquals(DefaultScenes, decodeProject("""{"name":"Old","bpm":100}""").scenes)
    }
}
