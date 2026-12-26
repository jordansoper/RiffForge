package com.riffforge

import com.riffforge.model.*
import com.riffforge.storage.*
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class MotionTest {
    private val pop = Progressions[0]
    private fun song(i: Instrument, m: Motion? = null, start: Project = Project(), steps: List<ChordStep> = pop.steps(0)) =
        start.addTrack(i).let { p -> p.putChords(steps, 0, 1, listOf(p.tracks[0].id), m ?: p.tracks[0].newMotion()).refreshed(p) }
    private val Project.region get() = tracks[0].regions.single()
    private fun Project.at(beat: Double) = region.notes.filter { kotlin.math.abs(it.start - beat) < 0.2 }.sortedBy { it.pitch }.map { it.pitch }
    private fun named(n: String) = ChordPatterns.first { it.name == n }

    @Test fun `every pattern is playable by every pitched instrument in every meter`() {
        val meters = listOf(4 to 4, 3 to 4, 6 to 8, 7 to 8, 5 to 4).map { TimeSignature(it.first, it.second) }
        for (i in Instrument.entries.filter { it.playsChords }) for (pattern in ChordPatterns) for (meter in meters) {
            val p = song(i, Motion(pattern), Project(timeSignature = meter)); val at = "$i ${pattern.name} $meter"
            assertTrue(at, p.region.notes.isNotEmpty())
            p.region.notes.forEach { n ->
                assertTrue("$at $n", n.start >= -1e-9 && n.end <= p.region.length + 1e-6 && n.length > 0 && n.pitch in 12..127 && n.velocity in 0.05f..1f)
                val c = p.chordAt(n.start + 0.1)
                assertTrue("$at $n ${c.name}", n.pitch % 12 in c.intervals.map { (it + c.root) % 12 })
            }
            p.region.notes.groupBy { it.pitch }.values.forEach { same -> same.zipWithNext { a, b -> assertTrue("$at overlap", a.end <= b.start + 1e-6) } }
            for (b in 0 until 4) assertTrue("$at bar $b", p.region.notes.any { it.start >= b * meter.barLength - 0.05 && it.start < (b + 1) * meter.barLength })
            assertSame(at, p, p.refreshed(p))
        }
    }

    @Test fun `every type of chord has all its notes in every voicing`() {
        for (type in ChordType.entries) for (v in Voicing.entries) for (root in 0..11) for (octave in -1..1) {
            val p = song(Instrument.Piano, Motion(named("Long chords"), v, octave), steps = listOf(ChordStep(Chord(root, type))))
            assertEquals("$type $v $root", type.intervals.map { (it + root) % 12 }.toSet(), p.region.notes.map { it.pitch % 12 }.toSet())
        }
        assertEquals(ChordType.entries.size, ChordType.entries.map { it.suffix }.toSet().size)
        assertEquals(ChordType.entries.size, ChordType.entries.map { it.intervals }.toSet().size)
        // Closed voicings stay near the middle, and a pattern row past the last note goes on an octave up.
        assertEquals(listOf(60, 64, 67), song(Instrument.Piano, Motion(named("Long chords"), Voicing.Root)).at(0.0).filter { it > 50 })
        val row = StepPattern(16, rows = listOf(StepRow(4, mapOf(0 to Step()))))
        assertEquals(listOf(72), song(Instrument.Piano, Motion(ChordPattern("", PatternGroup.Held, row), Voicing.Root)).at(0.0))
    }

    @Test fun `guitars get shapes a hand can hold`() {
        val std = GuitarTunings.first { it.name == "Standard E" }
        for (tuning in GuitarTunings) for (type in ChordType.entries) for (root in 0..11) {
            val base = Project().addTrack(Instrument.Guitar, tuning = tuning.name)
            val t = base.tracks[0]
            val p = base.putChords(listOf(ChordStep(Chord(root, type))), 0, 1, listOf(t.id), t.newMotion().with(named("Folk strum"))).refreshed(base)
            val first = p.region.notes.filter { it.start < 0.9 }
            val frets = first.map { it.string!! to it.pitch - tuning.strings[it.string!!] }
            val at = "${tuning.name} ${Chord(root, type).name} $frets"
            assertTrue(at, first.size >= 2 && frets.map { it.first }.toSet().size == frets.size)
            assertTrue(at, frets.all { it.second in 0..MaxFret } && frets.map { it.second }.filter { it > 0 }.let { f -> f.isEmpty() || f.max() - f.min() <= 3 })
            assertEquals(at, root, first.minOf { it.pitch } % 12)
        }
        // The open chords everyone knows.
        fun shape(c: Chord) = Project().addTrack(Instrument.Guitar, tuning = std.name).let { b -> b.putChords(listOf(ChordStep(c)), 0, 1, listOf(b.tracks[0].id), b.tracks[0].newMotion()).refreshed(b).region.notes.filter { it.start < 0.9 }.sortedBy { it.string }.map { it.pitch - std.strings[it.string!!] } }
        assertEquals(listOf(0, 2, 2, 1, 0, 0), shape(Chord(4)))
        assertEquals(listOf(3, 2, 0, 1, 0), shape(Chord(0)))
        assertEquals(listOf(0, 2, 2, 1, 0), shape(Chord(9, ChordType.Minor)))
        assertEquals(listOf(3, 5, 5), shape(Chord(7, ChordType.Power)))
    }

    @Test fun `strums spread, and go up between beats`() {
        val p = song(Instrument.Guitar, Motion(named("Folk strum"), spread = 0.03f))
        fun strum(at: Double) = p.region.notes.filter { it.start >= at - 0.01 && it.start < at + 0.24 }.sortedBy { it.start }.map { it.pitch }
        assertEquals(strum(0.0).sorted(), strum(0.0)); assertTrue(strum(0.0).size > 3)
        assertEquals(strum(1.5).sortedDescending(), strum(1.5)); assertTrue(strum(1.5).size > 3)
    }

    @Test fun `a held note moves on when the chord changes`() {
        val steps = listOf(ChordStep(Chord(0), 0.5), ChordStep(Chord(5), 0.5))
        val p = song(Instrument.Piano, Motion(named("Long chords"), Voicing.Root), steps = steps)
        assertEquals(setOf(0, 4, 7), p.at(0.0).map { it % 12 }.toSet()); assertEquals(setOf(5, 9, 0), p.at(2.0).map { it % 12 }.toSet())
        // Editing the chord track changes what is played, and editing the notes makes them the player's own.
        val q = p.setChord(0.0, Chord(9, ChordType.Minor)).refreshed(p)
        assertEquals(setOf(9, 0, 4), q.at(0.0).map { it % 12 }.toSet()); assertNotNull(q.region.motion)
        val hand = q.updateRegion(q.region.id) { it.copy(notes = it.notes.drop(1)) }.refreshed(q)
        assertNull(hand.region.motion)
    }

    @Test fun `chords go in from any bar and leave the rest alone`() {
        val a = Project().addTrack(Instrument.Piano).addTrack(Instrument.Bass).addTrack(Instrument.Drums)
        val ids = a.tracks.map { it.id }
        val b = a.putChords(pop.steps(0), 0, 2, ids, Motion()).refreshed(a)
        assertEquals(listOf(1, 1, 0), b.tracks.map { it.regions.size }); assertEquals(32.0, b.tracks[0].regions[0].length, 0.0)
        val c = b.putChords(listOf(ChordStep(Chord(2, ChordType.Minor), 2.0)), 2, 1, listOf(ids[0]), Motion(named("Pulse"))).refreshed(b)
        assertEquals(listOf(0.0 to 8.0, 8.0 to 8.0, 16.0 to 16.0), c.tracks[0].regions.map { it.start to it.length })
        assertTrue(c.tracks[0].regions.all { it.motion != null }); assertEquals(1, c.tracks[1].regions.size)
        assertEquals("Dm", c.chordAt(15.0).name); assertEquals("C", c.chordAt(16.0).name); assertEquals("G", c.chordAt(4.0).name)
        assertEquals(c.tracks.flatMap { t -> t.regions.flatMap { r -> r.notes.map { it.id } + r.id } }.let { it.size }, c.tracks.flatMap { t -> t.regions.flatMap { r -> r.notes.map { it.id } + r.id } }.toSet().size)
        // Written notes in the way are cut, not kept underneath.
        val own = Project().addTrack(Instrument.Piano).let { p -> p.addNote(p.tracks[0].id, Note(0, 0.0, 1.0, 60)).let { q -> q.addNote(q.tracks[0].id, Note(0, 4.0, 1.0, 61), q.tracks[0].regions[0].id) } }
        val over = own.putChords(listOf(ChordStep(Chord(0))), 1, 1, listOf(own.tracks[0].id), Motion()).refreshed(own)
        assertEquals(listOf(60), over.tracks[0].regions[0].notes.map { it.pitch }); assertNotNull(over.tracks[0].regions[1].motion)
    }

    @Test fun `regions can be cut, joined, stretched, turned and copied`() {
        val p = song(Instrument.Piano, Motion(named("Quarters")))
        val cut = p.splitRegion(p.region.id, 4.0).refreshed(p)
        assertEquals(2, cut.tracks[0].regions.size); assertTrue(cut.tracks[0].regions.all { it.motion != null })
        assertNotNull(cut.joinRegion(cut.tracks[0].regions[0].id).refreshed(cut).region.motion)
        for (q in listOf(p.stretchRegion(p.region.id, 2.0), p.reverseRegion(p.region.id), p.transposeRegion(p.region.id, 2))) { val r = q.refreshed(p).region; assertNull(r.motion); assertTrue(r.notes.isNotEmpty()) }
        assertTrue(p.scaleVelocity(p.region.id, 0.5f).refreshed(p).region.let { r -> r.motion != null && r.notes.maxOf { it.velocity } < p.region.notes.maxOf { it.velocity } * 0.6f })
        assertNull(p.toMidiRegion(p.region.id).refreshed(p).region.motion)
    }

    @Test fun `scales have the right chords`() {
        fun names(s: Scale, key: Int, size: ChordSize) = s.chords(key, size).map { it.name }
        assertEquals(listOf("C", "Dm", "Em", "F", "G", "Am", "Bdim"), names(Scale.Major, 0, ChordSize.Triads))
        assertEquals(listOf("Cmaj7", "Dm7", "Em7", "Fmaj7", "G7", "Am7", "Bm7b5"), names(Scale.Major, 0, ChordSize.Sevenths))
        assertEquals(listOf("AmMaj7", "Bm7b5", "Cmaj7#5", "Dm7", "E7", "Fmaj7", "G#dim7"), names(Scale.HarmonicMinor, 9, ChordSize.Sevenths))
        assertEquals(listOf("I", "ii", "iii", "IV", "V", "vi", "vii°"), Scale.Major.chords(7, ChordSize.Triads).map { it.numeral(7) })
        for (s in Scale.entries) for (key in 0..11) for (size in ChordSize.entries) {
            val own = s.steps.map { (it + key) % 12 }.toSet()
            s.chords(key, size).forEach { c -> assertTrue("$s $key ${c.name}", c.intervals.all { (it + c.root) % 12 in own }) }
            for (last in listOf(null) + s.chords(key, size) + s.colours(key)) assertEquals(4, suggestNext(last, key, s, size).toSet().size)
            assertTrue(s.colours(key).none { it in s.chords(key, ChordSize.Triads) })
        }
        assertEquals("C", suggestNext(Chord(7, ChordType.Seventh), 0, Scale.Major, ChordSize.Triads)[0].name)
    }

    @Test fun `chords are read back as they were written, in any meter`() {
        val steps = listOf(ChordStep(Chord(0), 0.5), ChordStep(Chord(5), 1.5), ChordStep(Chord(7), 1.0))
        for (m in listOf(TimeSignature(4, 4), TimeSignature(3, 4), TimeSignature(6, 8))) {
            val back = Project(timeSignature = m).writeChords(steps, 2).chordSteps(2, 3)
            assertEquals(steps.map { it.chord }, back.map { it.chord }); steps.zip(back).forEach { (a, b) -> assertEquals(a.bars, b.bars, 1e-6) }
        }
    }

    @Test fun `own chords, patterns and progressions are kept`() {
        val shape = ChordShape("cluster", listOf(0, 1, 6, 13))
        val p = song(Instrument.Piano, Motion(named("Long chords")), steps = listOf(ChordStep(Chord(2, shape = shape))))
        assertEquals("D cluster", p.chords[0].chord.name); assertEquals(setOf(2, 3, 8), p.region.notes.map { it.pitch % 12 }.toSet())
        assertEquals(p, decodeProject(encodeProject(p)))
        assertEquals(p.region.notes, p.addRegion(p.tracks[0].id, 8, RegionKind.Player).refreshed(p).tracks[0].regions[0].notes)
        val file = File.createTempFile("chords", ".json")
        val shelf = ChordShelf(listOf(shape), listOf(named("Up").copy(name = "Mine")), listOf(SavedProgression("Mine", 2, listOf(ChordStep(Chord(2, shape = shape), 0.5)))))
        assertTrue(ChordLibrary(file).save(shelf)); assertEquals(shelf, ChordLibrary(file).load())
        file.writeText("nonsense"); assertEquals(ChordShelf(), ChordLibrary(file).load())
        // A project from before there were such regions.
        assertNull(Json { ignoreUnknownKeys = true }.decodeFromString<Region>("""{"id":1,"start":0.0,"length":4.0}""").motion)
    }

    @Test fun `new regions and cells can be chords, but not on kits`() {
        assertFalse(RegionKind.Chords in Instrument.Drums.kinds); assertFalse(RegionKind.Chords in Instrument.Audio.kinds)
        assertTrue(Instrument.entries.filter { it.hasNotes && !it.isKit }.all { RegionKind.Chords in it.kinds })
        val p = Project().addTrack(Instrument.Bass).let { it.addRegion(it.tracks[0].id, 0, RegionKind.Chords).refreshed(it) }
        assertEquals("Eighths", p.region.motion!!.pattern.name); assertTrue(p.region.notes.isNotEmpty())
        val c = p.newCell(p.tracks[0].id, 1, RegionKind.Chords).refreshed(p)
        assertTrue(c.tracks[0].cells.single().region.notes.isNotEmpty())
    }
}
