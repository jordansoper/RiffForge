package com.riffforge

import com.riffforge.model.*
import com.riffforge.storage.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class RegionsTest {
    private fun note(start: Double, length: Double = 1.0, pitch: Int = 60, velocity: Float = 0.8f) = Note(0, start, length, pitch, velocity)
    private fun song(vararg regions: Region, instrument: Instrument = Instrument.Piano): Project =
        Project(nextId = 1000).addTrack(instrument).let { p -> p.updateTrack(p.tracks[0].id) { it.copy(regions = regions.toList()) } }
    private fun midi(id: Long, start: Double, length: Double = 4.0, vararg notes: Note) = Region(id, start, length, notes.mapIndexed { i, n -> n.copy(id = id * 100 + i) })
    private val Project.all get() = tracks[0].regions
    private fun Project.starts() = all.map { it.start }.sorted()

    @Test fun `muted regions are not played, followed, bent or exported`() {
        val p = song(midi(1, 0.0, 4.0, note(0.0)).copy(wheels = listOf(Wheel(1, listOf(AutomationPoint(0.0, 0.5f))))), midi(2, 4.0, 4.0, note(0.0, pitch = 64)))
        val m = p.updateRegion(1) { it.copy(muted = true) }
        assertEquals(listOf(60, 64), p.flatten().map { it.pitch }); assertEquals(listOf(64), m.flatten().map { it.pitch })
        assertTrue(p.tracks[0].wheelsOfSong().isNotEmpty()); assertTrue(m.tracks[0].wheelsOfSong().isEmpty())
        assertEquals(0, m.updateRegion(2) { it.copy(muted = true) }.stems(StemKind.Tracks).size)
        val audio = song(Region(1, 0.0, 4.0, clip = AudioClip("a.wav")), instrument = Instrument.Audio)
        assertTrue(audio.encodeSong(listOf("a.wav")).size > audio.updateRegion(1) { it.copy(muted = true) }.encodeSong(listOf("a.wav")).size)
        val guitar = song(midi(1, 0.0, 4.0, note(0.0)).copy(muted = true), instrument = Instrument.Lead); assertTrue(guitar.flatten().isEmpty())
    }

    @Test fun `splitting keeps the name, colour and silence`() {
        val p = song(midi(1, 0.0).copy(name = "Riff", color = 3, muted = true)).splitRegion(1, 2.0)
        assertEquals(2, p.all.size); assertTrue(p.all.all { it.name == "Riff" && it.color == 3 && it.muted })
        assertNull("one is heard and the other not", p.updateRegion(1) { it.copy(muted = false) }.joinable(1)); assertNotNull(p.joinable(1))
    }

    @Test fun `regions are cut into equal parts and merged again`() {
        val p = song(midi(1, 4.0, 16.0, note(0.0), note(5.0), note(15.0)).copy(name = "Riff", color = 2)).divideRegion(1, 2.0)
        assertEquals((0..7).map { 4.0 + it * 2 }, p.starts()); assertTrue(p.all.all { it.length == 2.0 && it.name == "Riff" })
        assertEquals(8, p.all.map { it.id }.toSet().size); assertEquals(listOf(4.0, 9.0, 19.0), p.flatten().map { it.start }.sorted())
        val one = p.mergeNotes(p.all.map { it.id }).all.single()
        assertEquals(4.0, one.start, 0.0); assertEquals(16.0, one.length, 0.0); assertEquals(listOf(0.0, 5.0, 15.0), one.notes.map { it.start }); assertEquals("Riff", one.name); assertEquals(2, one.color)
        assertEquals("an uneven rest", listOf(4.0, 9.0, 14.0, 19.0), song(midi(1, 4.0, 16.0)).divideRegion(1, 5.0).starts())
        val whole = song(midi(1, 0.0, 16.0)); assertEquals("not into dust", whole, whole.divideRegion(1, 0.05))
    }

    @Test fun `merging keeps gaps, overlaps and silence as they were heard`() {
        val p = song(midi(2, 8.0, 4.0, note(0.0, pitch = 62), note(3.0, 5.0, 63)), midi(1, 0.0, 4.0, note(0.0)), midi(3, 9.0, 2.0, note(0.0, pitch = 70)).copy(muted = true), midi(4, 10.0, 6.0, note(0.0, pitch = 65)))
        val m = p.mergeNotes(listOf(1, 2, 3, 4))
        fun Project.heard() = flatten().map { Triple(it.start, it.end, it.pitch) }.sortedBy { it.first }
        assertEquals(1, m.all.size); assertEquals(16.0, m.all[0].length, 0.0); assertEquals(p.heard(), m.heard()); assertEquals(5, m.all[0].notes.size); assertEquals(5, m.all[0].notes.map { it.id }.toSet().size)
        assertEquals("only those asked for", 3, p.mergeNotes(listOf(1, 2)).all.size)
        val bent = song(midi(1, 0.0).copy(wheels = listOf(Wheel(1, listOf(AutomationPoint(0.0, 0.5f))))), midi(2, 2.0, 4.0).copy(wheels = listOf(Wheel(1, listOf(AutomationPoint(0.0, 0.2f)))))).mergeNotes(listOf(1, 2))
        assertTrue(bent.all[0].wheels[0].points.zipWithNext().all { (a, b) -> a.beat <= b.beat })
    }

    @Test fun `cut audio is one region again without a new file`() {
        val p = song(Region(1, 0.0, 8.0, clip = AudioClip("a.wav", 0.5)), instrument = Instrument.Audio); val cut = p.divideRegion(1, 2.0); assertEquals(4, cut.all.size)
        val back = cut.mergeCuts(cut.all.map { it.id })!!; assertEquals(p.all, back.all)
        assertNull("a gap", cut.shiftRegions(listOf(cut.all.last().id), 1.0).let { q -> q.mergeCuts(q.all.map { it.id }) })
        assertNull("a fade", cut.updateRegion(cut.all[1].id) { it.copy(fadeIn = Fade(1.0)) }.let { q -> q.mergeCuts(q.all.map { it.id }) })
        val mixed = cut.mergedAudio(cut.all.map { it.id }, "b.wav").all.single(); assertEquals("b.wav", mixed.clip!!.file); assertEquals(8.0, mixed.length, 0.0)
    }

    @Test fun `packing leaves muted regions out of what is heard`() {
        val p = song(midi(1, 0.0, 4.0, note(0.0)), midi(2, 0.0, 4.0, note(0.0, pitch = 70)).copy(muted = true)).packRegions(1)
        assertEquals(1, p.all.size); assertEquals(2, p.all[0].takes.size); assertFalse(p.all[0].muted); assertEquals(listOf(60), p.flatten().map { it.pitch })
    }

    @Test fun `several regions repeat together`() {
        val p = song(midi(1, 0.0, 4.0, note(0.0)), midi(2, 6.0, 2.0, note(0.0))).repeatRegions(listOf(1, 2), 2)
        assertEquals(listOf(0.0, 6.0, 8.0, 14.0, 16.0, 22.0), p.starts())
        assertEquals(6, p.all.flatMap { r -> r.notes.map { it.id } }.toSet().size)
    }

    @Test fun `repeating to the end stops there or at the next region`() {
        val p = song(midi(1, 0.0, 4.0)).addTrack(Instrument.Piano).let { p -> p.addRegion(p.tracks[1].id, 0.0, 14.0) }
        val filled = p.repeatToEnd(listOf(1))
        assertEquals(listOf(0.0, 4.0, 8.0, 12.0), filled.starts()); assertEquals(2.0, filled.all.last().length, 0.0)
        val blocked = p.updateTrack(p.tracks[0].id) { it.copy(regions = it.regions + midi(5, 10.0, 2.0)) }.repeatToEnd(listOf(1))
        assertEquals(listOf(0.0, 4.0, 8.0, 10.0), blocked.starts()); assertEquals(2.0, blocked.all.first { it.start == 8.0 }.length, 0.0)
        val last = song(midi(1, 0.0)); assertEquals(last, last.repeatToEnd(listOf(1)))
    }

    @Test fun `copies land on the tracks they fit`() {
        var p = Project(nextId = 1000).addTrack(Instrument.Piano).addTrack(Instrument.Audio).addTrack(Instrument.Lead)
        p = p.updateTrack(p.tracks[0].id) { it.copy(regions = listOf(midi(1, 4.0))) }.updateTrack(p.tracks[1].id) { it.copy(regions = listOf(Region(2, 6.0, 2.0, clip = AudioClip("a.wav")))) }
        val clip = p.copied(listOf(2, 1)); assertEquals(listOf(0, 1), clip.map { it.below })
        val same = p.pasteRegions(p.tracks[0].id, clip, 16.0)
        assertEquals(16.0, same.tracks[0].regions[1].start, 0.0); assertEquals(18.0, same.tracks[1].regions[1].start, 0.0)
        val lower = p.pasteRegions(p.tracks[2].id, clip, 0.0); assertEquals(1, lower.tracks[2].regions.size); assertEquals(1, lower.tracks[1].regions.size)
    }

    @Test fun `moving together never goes before the start`() =
        assertEquals(listOf(0.0, 4.0), song(midi(1, 2.0), midi(2, 6.0)).shiftRegions(listOf(1, 2), -5.0).starts())

    @Test fun `half and double speed scale all there is`() {
        val r = midi(1, 4.0, 4.0, note(1.0, 0.5)).copy(wheels = listOf(Wheel(1, listOf(AutomationPoint(2.0, 0.5f)))))
        val slow = song(r).stretchRegion(1, 2.0)
        slow.all[0].let { assertEquals(4.0, it.start, 0.0); assertEquals(8.0, it.length, 0.0); assertEquals(2.0, it.notes[0].start, 0.0); assertEquals(1.0, it.notes[0].length, 0.0); assertEquals(4.0, it.wheels[0].points[0].beat, 0.0) }
        assertEquals(r, slow.stretchRegion(1, 0.5).all[0])
        val pattern = song(midi(1, 0.0).copy(pattern = StepPattern(rows = listOf(StepRow(60, mapOf(4 to Step())))))).refreshed()
        val half = pattern.stretchRegion(1, 2.0).refreshed(pattern).all[0]
        assertEquals(0.5, half.pattern!!.rate, 0.0); assertEquals(listOf(2.0), half.notes.map { it.start })
    }

    @Test fun `audio is stretched with Flex, up to four times`() {
        val p = song(Region(1, 0.0, 4.0, clip = AudioClip("a.wav", 1.0)), instrument = Instrument.Audio)  // two seconds at 120
        val slow = p.stretchRegion(1, 2.0).all[0]
        assertEquals(8.0, slow.length, 0.0); assertEquals(3.0, slow.clip!!.flex!!.source(8.0), 1e-9); assertEquals(2.0, slow.clip.flex.source(4.0), 1e-9)
        assertNotNull(slow.pieces(p.tempo)[0].plan)
        val slower = p.stretchRegion(1, 2.0).stretchRegion(1, 2.0); assertEquals(16.0, slower.all[0].length, 0.0)
        assertEquals(slower, slower.stretchRegion(1, 2.0))
        val back = slower.stretchRegion(1, 0.5).stretchRegion(1, 0.5); assertNull("as it was", back.all[0].pieces(p.tempo)[0].plan)
    }

    @Test fun `reversing twice brings notes back`() {
        val r = midi(1, 0.0, 4.0, note(0.0, 1.0), note(3.0, 0.5, 62)).copy(wheels = listOf(Wheel(1, listOf(AutomationPoint(1.0, 0.2f), AutomationPoint(3.0, 0.9f)))))
        val back = song(r).reverseRegion(1)
        assertEquals(listOf(62 to 0.5, 60 to 3.0), back.all[0].notes.map { it.pitch to it.start })
        assertEquals(listOf(AutomationPoint(1.0, 0.9f), AutomationPoint(3.0, 0.2f)), back.all[0].wheels[0].points)
        assertEquals(r, back.reverseRegion(1).all[0])
        val folder = song(Region(1, 0.0, 4.0, takes = listOf(Take(10, "Take 1", 0.0, 2.0, listOf(note(0.0).copy(id = 5))), Take(11, "Take 2", 1.0, 3.0, listOf(note(2.0, 1.0, 70).copy(id = 6)))), comp = listOf(CompPart(0.0, 10), CompPart(2.0, 11)))).refreshed()
        assertEquals(listOf(60 to 0.0, 70 to 3.0), folder.all[0].notes.map { it.pitch to it.start })
        val turned = folder.reverseRegion(1).refreshed(folder).all[0]
        assertEquals(listOf(70 to 0.0, 60 to 3.0), turned.notes.map { it.pitch to it.start }); assertEquals(2, turned.takes.size)
    }

    @Test fun `reversed audio plays the same passage`() {
        val p = song(Region(1, 0.0, 4.0, clip = AudioClip("a.wav", 1.0), fadeIn = Fade(1.0)), instrument = Instrument.Audio)
        assertEquals(mapOf("a.wav" to 3.0), p.filesOf(1))
        val files = mapOf("a.wav" to Backwards("b.wav", 10.0)); val r = p.reverseRegion(1, files).all[0]
        assertEquals("b.wav", r.clip!!.file); assertEquals(7.0, r.clip.offset, 1e-9); assertNull(r.fadeIn); assertEquals(1.0, r.fadeOut!!.length, 0.0)
        // With Flex: what was heard on beat b is heard on 4 - b, from the mirrored moment.
        val f = p.stretchRegion(1, 2.0).let { it.updateRegion(1) { x -> x.copy(clip = x.clip!!.copy(flex = x.clip.flex!!.pin(1.5).move(1, 4.0))) } }
        val old = f.all[0].clip!!.flex!!; val new = f.reverseRegion(1, files).all[0].clip!!.flex!!
        for (b in listOf(0.0, 1.0, 4.0, 7.5)) assertEquals(10 - old.source(b), new.source(8 - b), 1e-9)
    }

    @Test fun `velocity is scaled within its range and patterns stay patterns`() {
        val p = song(midi(1, 0.0, 4.0, note(0.0, velocity = 0.4f), note(1.0, velocity = 0.9f)))
        assertEquals(listOf(0.8f, 1f), p.scaleVelocity(1, 2f).all[0].notes.map { it.velocity })
        val pattern = song(midi(1, 0.0).copy(pattern = StepPattern(rows = listOf(StepRow(60, mapOf(0 to Step(0.8f))))))).refreshed()
        val soft = pattern.scaleVelocity(1, 0.5f).refreshed(pattern).all[0]; assertNotNull(soft.pattern); assertEquals(0.4f, soft.notes[0].velocity, 1e-6f)
    }

    @Test fun `an excerpt starts at its bar with its tempo and metre`() {
        val p = song(midi(1, 0.0, 4.0, note(0.0)), midi(2, 9.0, 3.0, note(0.0))).copy(tempoChanges = listOf(TempoChange(4.0, 90), TempoChange(12.0, 150)), meterChanges = listOf(MeterChange(1, TimeSignature(3, 4)), MeterChange(4, TimeSignature(4, 4))))
            .let { p -> p.updateTrack(p.tracks[0].id) { it.copy(muted = true) } }
        val e = p.excerpt(listOf(2))   // bars begin on 0, 4, 7, 10
        assertEquals(listOf(2.0), e.starts()); assertEquals(90, e.bpm); assertEquals(TimeSignature(3, 4), e.timeSignature)
        assertEquals(listOf(TempoChange(5.0, 150)), e.tempoChanges); assertEquals(listOf(MeterChange(2, TimeSignature(4, 4))), e.meterChanges)
        assertFalse(e.tracks[0].muted); assertTrue(e.toMidi().isNotEmpty())
    }

    @Test fun `a bounce leaves the mix to the new track`() {
        val volume = Automation(null, VolumeParam, listOf(AutomationPoint(0.0, 0.5f))); val drive = Automation(EffectType.Compressor, 0, listOf(AutomationPoint(0.0, 0.5f)))
        var p = song(midi(1, 0.0, 4.0, note(0.0)), midi(2, 4.0)).addTrack(Instrument.Drums).addTrack(Instrument.Piano).addBus()
        val comp = newEffect(EffectType.Compressor).let { it.copy(values = it.values + (SidechainParam to p.tracks[1].slot + 1f)) }
        p = p.updateTrack(p.tracks[0].id) { it.copy(gain = 0.3f, pan = -0.5f, output = p.buses[0].slot, effects = listOf(comp), automation = listOf(volume, drive), muted = true) }
        val t = p.tracks[0]
        val wet = p.toBounce(t.id, listOf(1), true)
        assertEquals("the kick it listens to comes along", listOf(p.tracks[0].slot, p.tracks[1].slot), wet.tracks.map { it.slot })
        wet.tracks[0].let { assertEquals(1f, it.gain); assertEquals(0f, it.pan); assertFalse(it.muted); assertNull(it.output); assertEquals(listOf(drive), it.automation); assertEquals(listOf(1L), it.regions.map { r -> r.id }) }
        val dry = p.toBounce(t.id, listOf(1), false); assertEquals(1, dry.tracks.size); assertTrue(dry.tracks[0].effects.isEmpty() && dry.tracks[0].automation.isEmpty())
        val done = p.bounced(t.id, listOf(1), "x.wav", 0.0, 3.0, true, Bounced.Mute)!!
        assertEquals(4, done.tracks.size); done.tracks[1].let { assertEquals(Instrument.Audio, it.instrument); assertEquals(0.3f, it.gain); assertEquals(t.output, it.output); assertTrue(it.effects.isEmpty()); assertEquals(listOf(volume), it.automation); assertEquals(6.0, it.regions[0].length, 1e-9) }
        assertEquals(listOf(true, false), done.tracks[0].regions.map { it.muted }); assertEquals(done.tracks.size, done.tracks.map { it.slot }.toSet().size)
        val other = p.bounced(t.id, listOf(1), "x.wav", 0.0, 3.0, false, Bounced.Delete)!!
        assertEquals(listOf(comp), other.tracks[1].effects); assertEquals(listOf(volume, drive), other.tracks[1].automation); assertEquals(1, other.tracks[0].regions.size)
        val full = (p.tracks.size until MaxTracks).fold(p) { q, _ -> q.addTrack(Instrument.Piano) }; assertNull(full.bounced(t.id, listOf(1), "x.wav", 0.0, 3.0, true, Bounced.Keep))
    }

    @Test fun `files are written backwards, and back again`() {
        val dir = File.createTempFile("library", "").let { it.delete(); it.mkdirs(); it }
        try {
            val library = AudioLibrary(dir); val n = 70_001   // more than one block
            WavFile(File(dir, "Take.wav")).use { it.write(List(2) { c -> FloatArray(n) { i -> i + c * 0.5f } }) }
            fun read(name: String) = File(dir, name).readBytes().let { b -> ByteBuffer.wrap(b, 44, b.size - 44).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().let { f -> FloatArray(f.remaining()).also(f::get) } }
            val back = library.reversed("Take.wav"); assertEquals("Take reversed.wav", back)
            val a = read("Take.wav"); val b = read(back); assertEquals(a.size, b.size)
            for (i in listOf(0, 1, 65_535, 65_536, n - 1)) for (c in 0..1) assertEquals(a[i * 2 + c], b[(n - 1 - i) * 2 + c], 0f)
            assertEquals("twice is the first one", "Take.wav", library.reversed(back)); assertEquals("made once", back, library.reversed("Take.wav"))
            val padded = library.reversed("Take.wav", 0.5); assertNotEquals(back, padded); read(padded).let { assertEquals(a.size + 48000, it.size); assertEquals(0f, it[47_999], 0f); assertEquals(b[0], it[48_000], 0f) }
            assertEquals(3, library.list().size); assertEquals("nothing left behind", 3, dir.list()!!.size)
        } finally { dir.deleteRecursively() }
    }

    @Test fun `what unfreezes a track`() {
        var p = Project().addTrack(Instrument.Piano).addTrack(Instrument.Drums)
        val (a, b) = p.tracks.takeLast(2).map { it.id }
        p = p.updateTrack(a) { it.copy(regions = listOf(Region(900, 4.0, 4.0, listOf(Note(1, 0.0, 1.0, 60, 1f)))), effects = listOf(EffectSlot(EffectType.Compressor, values = mapOf(SidechainParam to p.track(b)!!.slot + 1f)))) }
        val cold = p.freeze(a, Frozen("x$FrozenEnding", 4.0, 3.0))
        fun stays(f: (Project) -> Project) = f(cold).let { assertNotEquals(cold, it); it.thawed(cold).track(a)!!.frozen != null }
        assertTrue(stays { q -> q.updateTrack(a) { it.copy(gain = 0.1f, name = "N", soloed = true) } })
        assertTrue(stays { q -> q.updateTrack(a) { it.withAutomation(null to VolumeParam, listOf(AutomationPoint(0.0, 0.5f))) } })
        assertTrue(stays { q -> q.updateRegion(900) { it.copy(color = 2) } })
        assertTrue(stays { q -> q.addTrack(Instrument.Bass) })
        assertFalse(stays { q -> q.updateRegion(900) { it.copy(start = 5.0) } })
        assertFalse(stays { q -> q.updateTrack(a) { it.copy(effects = emptyList()) } })
        assertFalse(stays { q -> q.copy(bpm = q.bpm + 1) })
        // Its compressor listens to the drums.
        assertFalse(stays { q -> q.updateTrack(b) { it.copy(regions = listOf(Region(901, 0.0, 4.0))) } })
        assertEquals(cold, decodeProject(encodeProject(cold))); assertEquals(p, cold.unfrozen())
        assertTrue("x$FrozenEnding" in cold.audioFiles())
        cold.withFrozen().track(a)!!.let { t -> assertEquals(1, t.regions.size); assertEquals(3.0, cold.tempo.seconds(t.regions[0].end) - cold.tempo.seconds(4.0), 1e-6) }
        assertNull(cold.toBounce(a, listOf(900), true).track(a)!!.frozen)
        assertTrue(cold.only(listOf(900)).tracks.all { it.frozen == null })
    }
}
