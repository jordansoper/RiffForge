package com.riffforge

import com.riffforge.model.*
import com.riffforge.storage.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class SessionTest {
    private val pop = Progressions[0]
    private fun band(vararg players: Instrument, session: Session = Session(), start: Project = Project().writeProgression(pop, 0, 0, 8)) =
        players.fold(start) { p, i -> p.addTrack(i).let { q -> q.addRegion(q.tracks.last().id, 0, RegionKind.Player) } }.let { p ->
            p.copy(tracks = p.tracks.map { t -> t.copy(regions = t.regions.map { it.copy(session = session) }) }).refreshed()
        }
    private fun Project.notes(track: Int = 0) = tracks[track].regions.flatMap { r -> r.notes.map { it.copy(start = it.start + r.start) } }
    private fun Project.play(track: Int = 0, f: (Session) -> Session) = updateRegion(tracks[track].regions[0].id) { it.copy(session = f(it.session!!)) }.refreshed(this)

    @Test fun `every player, style, feel and meter gives playable notes`() {
        val meters = listOf(4 to 4, 3 to 4, 6 to 8, 7 to 8, 5 to 4, 9 to 8, 12 to 8).map { TimeSignature(it.first, it.second) }
        for (i in Instrument.entries.filter { it.player != null }) for (style in Style.entries) for (level in listOf(0f, 0.5f, 1f)) for (meter in meters) {
            val s = Session(style, level, level, level, take = (level * 4).toInt())
            val p = band(i, session = s, start = Project(timeSignature = meter).writeProgression(pop, 9, 0, 8))
            val r = p.tracks[0].regions[0]; val at = "$i $style $level $meter"
            assertTrue(at, r.notes.isNotEmpty())
            r.notes.forEach { n ->
                assertTrue("$at $n", n.start >= 0 && n.end <= r.length + 1e-6 && n.length > 0 && n.pitch in 21..108 && n.velocity in 0.05f..1f)
                if (i == Instrument.Drums) assertTrue("$at ${n.pitch}", n.pitch in DrumNames)
            }
            r.notes.groupBy { it.pitch }.values.forEach { same -> same.zipWithNext { a, b -> assertTrue("$at overlap", a.end <= b.start + 1e-6) } }
            assertEquals("$at ids", r.notes.size, r.notes.map { it.id }.toSet().size)
            // Nobody rests for a whole bar.
            for (b in 0 until 8) assertTrue("$at bar $b", r.notes.any { it.start >= b * meter.barLength - 0.05 && it.start < (b + 1) * meter.barLength })
        }
    }

    @Test fun `the same request plays the same notes, and another take does not`() {
        for (i in listOf(Instrument.Drums, Instrument.Bass, Instrument.Piano)) {
            val s = Session(Style.Funk, 0.8f, hands = Hands.Broken)
            val p = band(i, session = s)
            assertEquals(p.notes(), band(i, session = s).notes())
            assertSame(p, p.refreshed(p))
            assertNotEquals(p.notes().map { it.pitch to it.start }, p.play { it.copy(take = 1) }.notes().map { it.pitch to it.start })
        }
    }

    @Test fun `complexity adds notes and intensity adds force`() {
        for (i in listOf(Instrument.Drums, Instrument.Bass, Instrument.Piano)) for (style in Style.entries) {
            val quiet = band(i, session = Session(style, 0f, 0.1f, 0f)); val busy = band(i, session = Session(style, 1f, 0.1f, 0f)); val loud = band(i, session = Session(style, 0f, 1f, 0f))
            assertTrue("$i $style ${quiet.notes().size} ${busy.notes().size}", busy.notes().size > quiet.notes().size)
            assertTrue("$i $style", loud.notes().map { it.velocity }.average() > quiet.notes().map { it.velocity }.average() + 0.2)
        }
    }

    @Test fun `bass and keys follow the chords`() {
        val p = band(Instrument.Bass, Instrument.Piano, session = Session(complexity = 0f, swing = 0f))
        listOf(0, 7, 9, 5).forEachIndexed { bar, root ->
            assertEquals(root, p.notes(0).first { it.start >= bar * 4 - 0.05 }.pitch % 12)
            val chord = p.chordAt(bar * 4.0)
            p.notes(1).filter { it.start >= bar * 4 - 0.02 && it.start < bar * 4 + 3.9 }.forEach { assertTrue("$bar $it", (it.pitch - chord.root + 120) % 12 in chord.type.intervals.map { i -> i % 12 }) }
        }
        // A chord halfway through a bar is caught even though the rhythm has nothing there.
        val q = p.setChord(2.0, Chord(2, ChordType.Minor)).refreshed(p)
        assertTrue(q.notes(0).any { abs(it.start - 2.0) < 0.05 && it.pitch % 12 == 2 })
        // The lowest note of the bass respects a slash chord.
        assertEquals(4, p.setChord(0.0, Chord(0, bass = 4)).refreshed(p).notes(0)[0].pitch % 12)
    }

    @Test fun `drums rest, fill and mark sections when told`() {
        val p = band(Instrument.Drums, session = Session(fills = 0f))
        assertTrue(p.notes().none { it.pitch in setOf(43, 47, 50, 49) })
        assertTrue(p.play { it.copy(fills = 1f) }.notes().any { it.pitch in setOf(43, 47, 50) })
        val none = p.play { it.copy(resting = setOf(DrumPart.Snare, DrumPart.Toms), fills = 1f) }
        assertTrue(none.notes().none { it.pitch in setOf(38, 43, 47, 50) })
        val marked = p.play { it.copy(fills = 0.1f) }.let { q -> q.setSongPoint(3, "Chorus", null, null).refreshed(q) }
        assertTrue(marked.notes().any { it.pitch == 49 && abs(it.start - 12) < 0.02 })
    }

    @Test fun `one player follows another`() {
        val p = band(Instrument.Drums, Instrument.Bass, session = Session(Style.Funk, 0.5f, fills = 0f))
        val drums = p.tracks[0].id
        val q = p.play(1) { it.copy(follow = drums) }
        val kicks = q.notes(0).filter { it.pitch == 36 }.map { it.start }
        assertTrue(q.notes(1).all { n -> kicks.any { abs(it - n.start) < 0.05 } })
        // It keeps following when the drummer changes, and survives losing it.
        val r = q.play(0) { it.copy(style = Style.House) }
        assertEquals(32, r.notes(1).size)
        assertTrue(r.deleteTrack(drums).refreshed(r).notes(0).isNotEmpty())
        // A circle must not hang.
        q.play(0) { it.copy(follow = q.tracks[1].id) }
    }

    @Test fun `swing delays the offbeats`() {
        val straight = band(Instrument.Drums, session = Session(Style.Rock, 0f, swing = 0f, fills = 0f)); val swung = straight.play { it.copy(swing = 1f) }
        fun off(p: Project) = p.notes().filter { it.pitch == 42 && it.start % 1.0 in 0.3..0.8 }.map { it.start % 1.0 }.average()
        assertEquals(0.5, off(straight), 0.02); assertEquals(0.667, off(swung), 0.02)
    }

    @Test fun `regions regrow, split and join, and editing by hand takes over`() {
        val p = band(Instrument.Drums); val id = p.tracks[0].regions[0].id
        val longer = p.updateRegion(id) { it.copy(length = 64.0) }.refreshed(p)
        assertTrue(longer.notes().any { it.start > 60 })
        val cut = p.splitRegion(id, 16.0).refreshed(p)
        assertEquals(2, cut.tracks[0].regions.count { it.session != null })
        assertTrue(cut.tracks[0].regions.all { r -> r.notes.all { it.start < r.length } && r.notes.isNotEmpty() })
        assertEquals(p.notes().size, cut.joinRegion(id).refreshed(cut).notes().size)
        val note = p.notes()[3]
        val edited = p.mapNotes(id, setOf(note.id)) { it.copy(pitch = 51) }.refreshed(p)
        assertFalse(edited.regionOf(id)!!.generated); assertEquals(51, edited.regionOf(id)!!.notes.find { it.id == note.id }!!.pitch)
        assertFalse(p.addNote(p.tracks[0].id, Note(0, 1.1, 0.2, 52)).refreshed(p).regionOf(id)!!.generated)
        // Unrelated edits leave everything alone.
        assertSame(p.tracks[0].regions, p.updateTrack(p.tracks[0].id) { it.copy(gain = 0.1f) }.refreshed(p).tracks[0].regions)
        assertFalse(p.updateTrack(p.tracks[0].id) { it.copy(instrument = Instrument.Guitar) }.refreshed(p).regionOf(id)!!.generated)
    }

    @Test fun `players and patterns survive a save, and old projects open`() {
        val p = band(Instrument.Drums, Instrument.Bass)
        assertEquals(p, decodeProject(encodeProject(p)))
        assertEquals(emptyList<ChordChange>(), decodeProject("""{"name":"Old","tracks":[{"id":1,"slot":0,"name":"G","instrument":"Guitar","regions":[{"id":2,"start":0.0,"length":4.0}]}]}""").chords)
    }

    // --- Chords ------------------------------------------------------------------------------------

    @Test fun `progressions repeat and keep what follows`() {
        val p = Project().setChord(32.0, Chord(3)).writeProgression(pop, 2, 0, 8)
        assertEquals(listOf("D", "A", "Bm", "G"), (0..3).map { p.chordAt(it * 4.0).name })
        assertEquals("D", p.chordAt(16.0).name); assertEquals("D#", p.chordAt(33.0).name)
        // Writing over the start of a long chord lets it resume.
        assertEquals("F", Project().setChord(0.0, Chord(5)).setChord(64.0, Chord(1)).writeProgression(pop, 0, 0, 4).chordAt(17.0).name)
        assertEquals("C/E", Chord(0, bass = 4).name)
    }

    // --- Step patterns --------------------------------------------------------------------------------

    private fun pattern(p: StepPattern, length: Double = 8.0): Pair<Project, Region> {
        val q = Project().addTrack(Instrument.Drums).let { it.addRegion(it.tracks[0].id, 0, RegionKind.Pattern) }
        val id = q.tracks[0].regions[0].id
        return q.updateRegion(id) { it.copy(length = length, pattern = p) }.refreshed(q).let { it to it.regionOf(id)!! }
    }

    @Test fun `patterns repeat, swing, hold and roll`() {
        val steps = mapOf(0 to Step(), 3 to Step(gate = 0.5f), 4 to Step(repeats = 4), 8 to Step(gate = 3f))
        val (_, r) = pattern(StepPattern(swing = 0.75, rows = listOf(StepRow(36, steps), StepRow(38, steps, muted = true))))
        assertEquals(14, r.notes.size); assertTrue(r.notes.all { it.pitch == 36 })
        assertEquals(0.875, r.notes[1].start, 1e-9); assertEquals(0.125, r.notes[1].length, 1e-6)
        assertEquals(listOf(1.0, 1.0625, 1.125, 1.1875), r.notes.subList(2, 6).map { it.start })
        assertEquals(0.75, r.notes[6].length, 1e-6); assertEquals(4.0, r.notes[7].start, 1e-9)
    }

    @Test fun `a chance is taken anew each time but always the same way`() {
        val p = StepPattern(length = 1, rows = listOf(StepRow(36, mapOf(0 to Step(chance = 0.5f)))))
        val n = pattern(p, 256.0).second.notes
        assertTrue("${n.size}", n.size in 430..600); assertEquals(n.map { it.start }, pattern(p, 256.0).second.notes.map { it.start })
    }

    @Test fun `patterns split where they repeat, and a player's part becomes one`() {
        val (p, r) = pattern(StepPattern(rows = listOf(StepRow(36, mapOf(0 to Step(), 6 to Step())))))
        assertEquals(2, p.splitRegion(r.id, 4.0).refreshed(p).tracks[0].regions.count { it.pattern != null })
        val odd = p.splitRegion(r.id, 3.0).refreshed(p).tracks[0].regions
        assertTrue(odd.none { it.generated }); assertEquals(4, odd.sumOf { it.notes.size })
        val b = band(Instrument.Drums, session = Session(swing = 0f)); val made = b.tracks[0].regions[0]
        val back = b.updateRegion(made.id) { it.copy(session = null, pattern = made.toPattern()) }.refreshed(b).regionOf(made.id)!!
        assertEquals(made.notes.size, back.notes.size); assertNotNull(back.pattern)
        assertNull(made.copy(length = 64.0).toPattern())
    }

    // --- Tunings --------------------------------------------------------------------------------------

    @Test fun `a custom tuning moves the frets or keeps the notes`() {
        val open = Tuning("Mine", listOf(35, 43, 50, 55, 59, 62))
        val p = Project().addTrack(Instrument.Guitar).let { it.enterFret(it.tracks[0].id, null, 0, 3, 0.0, 1.0) }; val id = p.tracks[0].id
        val frets = p.retune(id, open, true).tracks[0]
        assertEquals("Mine", frets.currentTuning.name); assertEquals(38, frets.regions[0].notes[0].pitch)
        val notes = p.retune(id, open, false).tracks[0]
        assertEquals(43, notes.regions[0].notes[0].pitch); assertEquals(35, notes.strings[0])
        val q = p.retune(id, open, true); assertEquals(q, decodeProject(encodeProject(q)))
        assertNull(q.retune(id, GuitarTunings[2], true).tracks[0].customTuning)
        // More strings go underneath, and a tuning need not rise evenly.
        assertEquals(1, p.retune(id, Tuning("Seven", listOf(35, 40, 45, 50, 55, 59, 64)), true).tracks[0].regions[0].notes[0].string)
        assertEquals(1, fingering(listOf(Note(1, 0.0, 1.0, 45)), listOf(52, 45, 50)).size)
    }

    @Test fun `saved tunings are kept`() {
        val f = java.io.File.createTempFile("tunings", ".json"); val t = listOf(SavedTuning(true, Tuning("Low", listOf(21, 28, 33))))
        assertTrue(TuningLibrary(f).save(t)); assertEquals(t, TuningLibrary(f).load()); f.writeText("{"); assertEquals(emptyList<SavedTuning>(), TuningLibrary(f).load()); f.delete()
    }
}
