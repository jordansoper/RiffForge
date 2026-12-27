package com.riffforge

import com.riffforge.model.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow

/** The key of the song, sections, clip levels, strip silence and grooves. */
class SongAndNotesTest {
    private fun note(start: Double, pitch: Int = 60, length: Double = 0.5, velocity: Float = 0.8f) = Note(0, start, length, pitch, velocity)
    private fun Project.with(instrument: Instrument, vararg r: Region): Project = addTrack(instrument).let { p ->
        var next = p.nextId
        p.copy(tracks = p.tracks.dropLast(1) + p.tracks.last().copy(regions = r.map { x -> x.copy(id = next++, notes = x.notes.map { it.copy(id = next++) }) }), nextId = next)
    }
    private val Project.heard get() = tracks.flatMap { t -> t.regions.flatMap { r -> r.notes.filter { it.start < r.length }.map { (r.start + it.start) to it.pitch } } }.sortedBy { it.first }

    // --- Key ---

    @Test fun `a key knows its notes`() {
        val k = SongKey(9, Scale.Minor)
        assertEquals("A minor", k.name); assertEquals("Am", k.short); assertEquals("F#", SongKey(6).short)
        assertTrue(listOf(57, 60, 64).all { it in k }); assertFalse(61 in k)
        assertEquals(60, k.nearest(61)); assertEquals(60, k.nearest(60))
        assertEquals(listOf(57, 59, 60, 61, 62, 64), k.rows(listOf(61)).filter { it in 57..64 })
    }

    @Test fun `notes are fitted to it and it is guessed from them`() {
        val p = Project(key = SongKey(0)).with(Instrument.Piano, Region(0, 0.0, 8.0, listOf(note(0.0, 61), note(1.0, 64), note(2.0, 66))))
        val r = p.tracks[0].regions[0]
        assertEquals(listOf(60, 64, 65), p.fitToKey(r.id, r.notes.map { it.id }.toSet()).tracks[0].regions[0].notes.map { it.pitch })
        assertNull(p.likelyKey())
        fun tune(root: Int, scale: Scale) = Project().with(Instrument.Piano, Region(0, 0.0, 16.0, (listOf(0, 2, 4, 3, 1, 4, 0, 5, 4, 6, 0, 2, 4, 0)).mapIndexed { i, s -> note(i.toDouble(), 60 + root + scale.steps[s], if (s == 0) 1.0 else 0.5) }))
        for (root in 0..11) for (s in listOf(Scale.Major, Scale.Minor)) assertEquals(SongKey(root, s), tune(root, s).likelyKey())
    }

    // --- Sections ---

    /** Four bars of A, four of B at another tempo and in three, and four of C. */
    private val song = Project(
        bpm = 100, markers = listOf(Marker(0.0, "A"), Marker(16.0, "B"), Marker(28.0, "C")), tempoChanges = listOf(TempoChange(16.0, 140), TempoChange(28.0, 100)),
        meterChanges = listOf(MeterChange(4, TimeSignature(3, 4)), MeterChange(8, TimeSignature(4, 4))), chords = listOf(ChordChange(0.0, Chord(0)), ChordChange(16.0, Chord(5))),
        loopOn = true, loopStart = 16.0, loopEnd = 28.0,
    ).with(Instrument.Piano, Region(0, 0.0, 16.0, listOf(note(0.0, 60), note(8.0, 61))), Region(0, 16.0, 12.0, listOf(note(0.0, 70), note(11.0, 71))), Region(0, 28.0, 16.0, listOf(note(0.0, 80))))
        .let { p -> p.updateTrack(p.tracks[0].id) { it.withAutomation(null to VolumeParam, listOf(AutomationPoint(0.0, 0f), AutomationPoint(16.0, 1f), AutomationPoint(28.0, 0.5f))) } }

    @Test fun `sections lie between markers`() = assertEquals(listOf(Section("A", 0, 4), Section("B", 4, 8), Section("C", 8, 12)), song.sections())

    @Test fun `moving a section takes everything along`() {
        val p = song.moveBars(4, 8, 0)
        assertEquals(listOf(Section("B", 0, 4), Section("A", 4, 8), Section("C", 8, 12)), p.sections())
        assertEquals(140, p.bpm); assertEquals(listOf(TempoChange(12.0, 100)), p.tempoChanges)
        assertEquals(TimeSignature(3, 4), p.timeSignature); assertEquals(listOf(MeterChange(4, TimeSignature(4, 4))), p.meterChanges)
        assertEquals(listOf(0.0 to 70, 11.0 to 71, 12.0 to 60, 20.0 to 61, 28.0 to 80), p.heard)
        assertEquals("C had the chord of B before it", listOf(0.0 to 5, 12.0 to 0, 28.0 to 5), p.chords.map { it.beat to it.chord.root })
        assertEquals(0.0 to 12.0, p.loopStart to p.loopEnd); assertTrue(p.loopOn)
        val v = p.tracks[0].automation[0].points
        assertEquals(1f, v.valueAt(0.0), 1e-6f); assertEquals(0.75f, v.valueAt(6.0), 1e-3f); assertEquals(0f, v.valueAt(12.001), 1e-3f); assertEquals(0.5f, v.valueAt(20.0), 1e-3f); assertEquals(0.5f, v.valueAt(40.0), 1e-3f)
        assertEquals("the same regions", song.tracks[0].regions.map { it.id }.toSet(), p.tracks[0].regions.map { it.id }.toSet())
        assertEquals("and back", song.heard, p.moveBars(0, 4, 8).heard); assertEquals(song.markers, p.moveBars(0, 4, 8).markers); assertEquals(song.tempoChanges, p.moveBars(0, 4, 8).tempoChanges)
        assertEquals(song, song.moveBars(4, 8, 8)); assertEquals(song, song.moveBars(4, 8, 4))
    }

    @Test fun `copies have ids of their own`() {
        val p = song.copyBars(4, 8, 12, 2)
        assertEquals(listOf("A", "B", "C", "B", "B"), p.markers.map { it.name }); assertEquals(listOf(0.0, 16.0, 28.0, 44.0, 56.0), p.markers.map { it.beat })
        assertEquals(listOf(70, 71, 70, 71), p.heard.takeLast(4).map { it.second }); assertEquals(68.0, p.end, 1e-9)
        val ids = p.tracks[0].regions.flatMap { r -> r.notes.map { it.id } + r.id }; assertEquals(ids.size, ids.toSet().size); assertTrue(ids.all { it < p.nextId })
        assertEquals(140, p.tempo.bpm(50.0)); assertEquals(TimeSignature(3, 4), p.bars.signature(57.0))
    }

    @Test fun `what goes across is cut and time closes up or opens`() {
        val gone = song.deleteBars(2, 6)  // the end of A and half of B
        assertEquals(listOf(0.0 to 60, 13.0 to 71, 14.0 to 80), gone.heard); assertEquals(listOf(Section("A", 0, 2), Section("B", 2, 4), Section("C", 4, 8)), gone.sections())
        assertEquals(140, gone.tempo.bpm(8.0)); assertEquals(100, gone.tempo.bpm(7.9)); assertEquals(100, gone.tempo.bpm(14.0)); assertEquals(8.0 to 14.0, gone.loopStart to gone.loopEnd)
        val wide = song.insertBars(2, 3)
        assertEquals(listOf(0.0 to 60, 20.0 to 61, 28.0 to 70, 39.0 to 71, 40.0 to 80), wide.heard); assertEquals(listOf(0.0, 28.0, 40.0), wide.markers.map { it.beat })
        assertEquals("held while nothing happens", 0.5f, wide.tracks[0].automation[0].points.valueAt(14.0), 1e-3f); assertEquals(1f, wide.tracks[0].automation[0].points.valueAt(28.0), 1e-3f)
        assertEquals(song.heard, wide.deleteBars(2, 5).heard)
        val led = song.insertBars(0, 1); assertEquals(4.0, led.heard[0].first, 0.0); assertEquals(100, led.bpm); assertEquals(1, led.markers.count { it.name == "A" })
        song.deleteBars(4, 8).let { assertFalse("nothing is left of the cycle", it.loopOn); assertEquals(12.0, it.loopEnd - it.loopStart, 0.0); assertTrue(it.tempoChanges.isEmpty() && it.meterChanges.isEmpty()) }
        assertEquals(0.0, song.deleteBars(0, 99).end, 0.0)
    }

    @Test fun `players stay players and recordings carry on in their files`() {
        var p = Project().with(Instrument.Drums, Region(0, 0.0, 32.0, session = Session())).with(Instrument.Audio, Region(0, 2.0, 20.0, clip = AudioClip("a.wav", 1.0)))
        p = p.insertBars(2, 1)
        assertEquals(listOf(0.0 to 8.0, 12.0 to 24.0), p.tracks[0].regions.map { it.start to it.length }); assertTrue(p.tracks[0].regions.all { it.session != null })
        assertEquals(listOf(1.0, 4.0), p.tracks[1].regions.map { it.clip!!.offset }); assertEquals(12.0, p.tracks[1].regions[1].start, 0.0)
        // A cut region that begins a hair before the bar line stays in time.
        val near = Project().with(Instrument.Audio, Region(0, 3.99, 2.0, clip = AudioClip("a.wav", 1.0))).copyBars(1, 2, 2)
        assertEquals(listOf(4.0, 8.0), near.tracks[0].regions.map { it.start }); assertEquals(1.005, near.tracks[0].regions[1].clip!!.offset, 1e-9)
    }

    // --- Levels ---

    private val levels = listOf(LevelPoint(1.0, 0f), LevelPoint(2.0, -20f), LevelPoint(3.0, Silent))
    @Test fun `a line belongs to the recording`() {
        val c = AudioClip("a.wav", 0.5, 0.5f, levels = levels)
        assertEquals(0.5f, c.gainAt(0.0), 1e-6f); assertEquals(0.5f * 10f.pow(-0.5f), c.gainAt(1.5), 1e-5f); assertEquals(0f, c.gainAt(9.0), 0f)
        val p = Project().with(Instrument.Audio, Region(0, 4.0, 8.0, clip = c)); val id = p.tracks[0].regions[0].id
        val s = p.splitRegion(id, 6.0)  // a second in
        assertEquals(1, s.mergeCuts(s.tracks[0].regions.map { it.id })!!.tracks[0].regions.size)
        // Section at the end: which clip, how many points, then seconds from its start and dB.
        fun tail(q: Project) = q.encodeSong(listOf("a.wav")).toList().let { all -> all.takeLast(1 + q.tracks[0].regions.size * 2 + q.tracks[0].regions.sumOf { r -> r.piece()!!.encodeLevels(q.tempo).size }) }
        assertEquals(listOf(1.0, 0.0, 3.0, 0.5, 0.0, 1.5, -20.0, 2.5, -60.0), tail(p))
        assertEquals(listOf(-0.5, 0.0, 0.5, -20.0, 1.5, -60.0), s.tracks[0].regions[1].piece()!!.encodeLevels(s.tempo))
        val r = p.reverseRegion(id, mapOf("a.wav" to Backwards("b.wav", 10.0))).tracks[0].regions[0].clip!!
        assertEquals(listOf(7.0, 8.0, 9.0), r.levels.map { it.at }); assertEquals(c.gainAt(1.7), r.gainAt(8.3), 1e-5f)
        // With Flex, twice as slow.
        val slow = p.stretchRegion(id, 2.0).tracks[0].regions[0]; val e = slow.piece()!!.encodeLevels(p.tempo)
        assertEquals(1.0, e[e.indexOf(0.0).let { i -> e.indices.first { it % 2 == 1 && e[it] == 0.0 && e[it - 1] > 0 } } - 1], 1e-6); assertTrue(e.chunked(2).any { abs(it[0] - 3.0) < 1e-6 && it[1] == -20.0 })
        assertEquals(listOf(0.0, 1.0), listOf(LevelPoint(1.0, 0f)).withPoint(LevelPoint(-1.0, 99f)).map { it.at }); assertEquals(1, listOf(LevelPoint(1.0, 0f)).withPoint(LevelPoint(1.005, 3f)).size)
    }

    // --- Cutting ---

    @Test fun `silence is stripped and what is left stays in place`() {
        // Ten seconds: loud from 1 to 2, from 2.1 to 3 and from 6 to 7.
        val wave = FloatArray(1001).also { it[0] = 10f; for (i in 0 until 1000) if (i in 100..199 || i in 210..299 || i in 600..699) it[i + 1] = 0.5f }
        val c = AudioClip("a.wav", 0.5); val parts = Stripping().keep(wave, c, 0.5, 9.5)
        assertEquals(listOf(0.98 to 3.1, 5.98 to 7.1), parts.map { Math.round(it.start * 1000) / 1000.0 to Math.round(it.endInclusive * 1000) / 1000.0 })
        assertEquals("shorter gaps count now", 3, Stripping(quiet = 0.05, after = 0.02).keep(wave, c, 0.5, 9.5).size)
        assertTrue(Stripping().keep(wave, c.copy(gain = 0.001f), 0.5, 9.5).isEmpty()); assertEquals(1, Stripping().keep(wave, c.copy(levels = listOf(LevelPoint(4.0, 0f), LevelPoint(5.0, Silent))), 0.5, 9.5).size)
        val p = Project(bpm = 120).with(Instrument.Audio, Region(0, 4.0, 18.0, clip = c, fadeIn = Fade(1.0), name = "Voice")); val id = p.tracks[0].regions[0].id
        val s = p.keepParts(id, parts).tracks[0].regions
        assertEquals(listOf(4.96, 14.96), s.map { Math.round(it.start * 1000) / 1000.0 }); assertEquals(id, s[0].id); assertTrue(s.all { it.name == "Voice" })
        s.forEach { r -> assertEquals("in time", p.tempo.seconds(r.start) - p.tempo.seconds(4.0) + 0.5, r.clip!!.offset, 1e-9) }
        assertTrue(p.keepParts(id, emptyList()).tracks[0].regions.isEmpty())
    }

    /** Hits at these seconds, of these levels. */
    private fun heard(vararg hits: Pair<Double, Float>) = Heard(DoubleArray(hits.size) { hits[it].first }, FloatArray(2000).also { a -> hits.forEach { (t, l) -> for (k in 0..3) a[2 * ((t * 100).toInt() + k) + 1] = l } })

    @Test fun `hits are where it is cut`() {
        val h = heard(0.0 to 1f, 0.5 to 1f, 0.52 to 0.8f, 1.0 to 0.05f, 1.5 to 0.9f)
        assertEquals(listOf(0.5, 1.5), h.hits(0.0, 4.0, 20f, 0.06)); assertEquals(listOf(0.5, 1.0, 1.5), h.hits(0.0, 4.0, 40f, 0.06)); assertEquals(4, h.hits(0.0, 4.0, 40f, 0.0).size)
        val p = Project(bpm = 120).with(Instrument.Audio, Region(0, 0.0, 8.0, clip = AudioClip("a.wav"))); val id = p.tracks[0].regions[0].id
        val s = p.splitAt(id, listOf(0.5, 1.5)); assertEquals(listOf(0.0, 0.99, 2.99), s.tracks[0].regions.map { Math.round(it.start * 1000) / 1000.0 })
        assertEquals(8.0, s.tracks[0].regions.sumOf { it.length }, 1e-9); assertEquals(1, s.mergeCuts(s.tracks[0].regions.map { it.id })!!.tracks[0].regions.size)
    }

    // --- Grooves ---

    @Test fun `a groove is taken and given`() {
        // The second bar of the song: every other eighth late and soft.
        val source = Region(0, 4.0, 4.0, (0..7).map { note(it * 0.5 + if (it % 2 == 1) 0.08 else 0.0, velocity = if (it % 2 == 1) 0.5f else 0.9f) })
        val p = Project().with(Instrument.Piano, source).with(Instrument.Bass, Region(0, 8.0, 8.0, (0..15).map { note(it * 0.5) } + note(0.25)))
        val f = p.feelOf("Late", p.tracks[0].regions[0], p.tracks[0].regions[0].played(), 0.25)!!
        assertEquals(16, f.steps.size); assertEquals(8, f.steps.count { it != null }); assertEquals(0.08, f.steps[2]!!.late, 1e-9)
        val to = p.tracks[1].regions[0]
        val all = p.giveFeel(to.id, f, 1.0, 1f).tracks[1].regions[0].notes
        assertEquals(1.58, all[3].start, 1e-9); assertEquals(0.5f, all[3].velocity, 1e-6f); assertEquals(0.9f, all[14].velocity, 1e-6f); assertEquals("nothing was played there", 0.25, all[16].start, 0.0); assertEquals(0.8f, all[16].velocity, 0f)
        assertEquals(1.54, p.giveFeel(to.id, f, 0.5, 0f).tracks[1].regions[0].notes[3].start, 1e-9)
        assertNull(p.feelOf("None", Region(9, 0.0, 4.0), emptyList(), 0.25))
        val swung = p.giveFeel(to.id, PlainFeels.first { it.name == "Swing 1/8, 66%" }, 1.0, 0f).tracks[1].regions[0].notes; assertEquals(0.66, swung[1].start, 1e-6); assertEquals(1.0, swung[2].start, 1e-9)
    }

    @Test fun `recordings give and take grooves too`() {
        val h = heard(0.0 to 1f, 0.29 to 0.1f, 0.5 to 1f, 0.79 to 0.1f)
        val p = Project(bpm = 120).with(Instrument.Audio, Region(0, 0.0, 4.0, clip = AudioClip("a.wav"))); val r = p.tracks[0].regions[0]
        val f = p.feelOf("Swung", r, r.played(p.tempo, h), 0.5)!!
        assertEquals(listOf(0.0, 0.08, 0.0, 0.08), f.steps.take(4).map { Math.round(it!!.late * 1000) / 1000.0 }); assertTrue(f.steps[0]!!.velocity > f.steps[1]!!.velocity + 0.3f)
        val straight = f.copy(steps = f.steps.map { it?.copy(late = 0.0) })
        val g = p.giveFeel(r.id, straight, h.struck(0.0, 2.0), 1.0).tracks[0].regions[0]
        assertEquals(FlexMode.Slicing, g.clip!!.flex!!.mode); assertEquals(0.5, g.clip!!.flex!!.beat(0.29), 1e-6); assertEquals(1.5, g.clip!!.flex!!.beat(0.79), 1e-6); assertEquals(4.0, g.length, 1e-9)
    }
}
