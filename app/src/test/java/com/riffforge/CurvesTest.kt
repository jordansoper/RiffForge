package com.riffforge

import com.riffforge.audio.MidiParser
import com.riffforge.audio.MidiPlayer
import com.riffforge.audio.MidiPort
import com.riffforge.audio.SongClock
import com.riffforge.model.*
import com.riffforge.storage.decodeProject
import com.riffforge.storage.encodeProject
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sin

class CurvesTest {
    private fun line(vararg p: Pair<Double, Float>) = p.map { AutomationPoint(it.first, it.second) }
    private fun List<AutomationPoint>.at(vararg beats: Double) = beats.map { Math.round(valueAt(it) * 100) / 100f }
    private val start = Project().addTrack(Instrument.Lead)
    private val track = start.tracks[0].id
    private fun Project.region(from: Double, length: Double, vararg wheels: Wheel) = addRegion(track, from, length).let { p -> p.updateRegion(p.tracks[0].regions.last().id) { it.copy(wheels = wheels.toList()) } }
    private fun Project.song(n: Int) = tracks[0].wheelsOfSong().of(n)

    @Test fun `writing over part of a curve leaves the rest alone`() {
        val old = line(0.0 to 0f, 8.0 to 0.8f)
        val new = old.overwritten(2.0, 4.0, line(2.0 to 1f, 4.0 to 1f), 0f)
        assertEquals(listOf(0.1f, 1f, 1f, 0.5f, 0.8f), new.at(1.0, 2.5, 3.9, 5.0, 9.0))
        // Nothing there before: back to rest after, or else it stays.
        val fresh = emptyList<AutomationPoint>().overwritten(2.0, 4.0, line(2.0 to 1f, 4.0 to 0.5f), 0.7f)
        assertEquals(listOf(0.7f, 1f, 0.7f), fresh.at(1.0, 2.0, 4.5))
        assertEquals(listOf(0.7f, 1f, 0.5f), emptyList<AutomationPoint>().overwritten(2.0, 4.0, line(2.0 to 1f, 4.0 to 0.5f), 0.7f, stay = true).at(1.0, 2.0, 99.0))
        assertEquals("what comes later is kept", 0.8f, old.overwritten(2.0, 4.0, line(2.0 to 1f), 0f, stay = true).valueAt(8.0))
        assertEquals(3, emptyList<AutomationPoint>().overwritten(0.0, 4.0, line(0.0 to 0.2f, 1.0 to 0.2f, 4.0 to 0.2f), 0f).size)
    }

    @Test fun `thinning keeps the shape`() {
        val played = mutableListOf<AutomationPoint>()
        for (i in 0..1000) played.move(i / 100.0, sin(i / 100.0).toFloat())
        val thin = played.thinned()
        assertTrue("${thin.size}", thin.size in 10..80)
        played.forEach { assertTrue(abs(thin.valueAt(it.beat) - it.value) < 0.006f) }
        // Held still, then moved: a step and not a slope.
        val held = mutableListOf<AutomationPoint>().apply { move(0.0, 0f); move(4.0, 1f) }
        assertEquals(listOf(0f, 0f, 1f), held.thinned().at(2.0, 3.9, 4.0))
    }

    @Test fun `wheels go back to rest between regions`() {
        val bend = Wheel(BendWheel, line(0.0 to 0f, 2.0 to 1f))
        val p = start.region(4.0, 4.0, bend).region(20.0, 4.0).region(24.0, 4.0, bend, Wheel(ExpressionPedal, line(1.0 to 0.5f)))
        assertEquals(listOf(0f, 0f, 0.5f, 1f, 1f, 0f, 0f, 0.5f), p.song(BendWheel).at(0.0, 4.0, 5.0, 7.0, 8.5, 9.5, 21.0, 25.0))
        assertEquals(listOf(1f, 1f, 0.5f, 1f), p.song(ExpressionPedal).at(0.0, 23.9, 24.5, 30.0))
        // The next region begins at once and has no bend.
        assertEquals(0f, start.region(4.0, 4.0, bend).region(8.0, 4.0).song(BendWheel).valueAt(8.0))
        assertEquals(start.region(4.0, 4.0, bend), decodeProject(encodeProject(start.region(4.0, 4.0, bend))))
    }

    @Test fun `cutting, joining and copying regions keeps their wheels`() {
        val p = start.region(4.0, 8.0, Wheel(BendWheel, line(0.0 to -1f, 8.0 to 1f)), Wheel(ModWheel, line(0.0 to 0f, 7.0 to 0f, 7.0 to 1f)))
        val id = p.tracks[0].regions[0].id; val at = doubleArrayOf(4.0, 6.0, 9.0, 11.5)
        val split = p.splitRegion(id, 9.0)
        assertEquals(2, split.tracks[0].regions.size)
        assertEquals("the first half has no mod wheel to speak of", listOf(BendWheel), split.tracks[0].regions.first { it.start == 4.0 }.wheels.map { it.number })
        val joined = split.joinRegion(id)
        for (q in listOf(split, joined)) for (n in listOf(BendWheel, ModWheel)) assertEquals(p.song(n).at(*at), q.song(n).at(*at))
        assertEquals(p.song(BendWheel).at(5.0, 11.0), p.duplicateRegion(id).song(BendWheel).at(13.0, 19.0))
        // Joined to one without, it stops where it did.
        val mixed = start.region(0.0, 4.0, Wheel(ModWheel, line(0.0 to 1f))).region(4.0, 4.0)
        assertEquals(listOf(1f, 0f), mixed.joinRegion(mixed.tracks[0].regions[0].id).song(ModWheel).at(3.9, 4.1))
        val part = p.silencedForTest(6.0, 8.0)
        assertEquals(p.song(BendWheel).at(5.0, 9.0, 11.0), part.song(BendWheel).at(5.0, 9.0, 11.0))
    }
    private fun Project.silencedForTest(a: Double, b: Double) = copy(tracks = tracks.map { t -> t.copy(regions = t.regions.flatMap { r -> listOfNotNull(r.within(tempo, 0.0, a) { r.id }, r.within(tempo, b, 99.0) { 999L }) }) })

    @Test fun `each take has wheels of its own, and edits go back to them`() {
        fun take(v: Float) = Performance(4.0, 8.0, listOf(Note(0, 0.0, 7.0, 60)), wheels = listOf(Wheel(ModWheel, line(0.0 to v))))
        val p = start.addPerformances(track, listOf(take(0.25f), take(0.5f), Performance(4.0, 8.0, listOf(Note(0, 0.0, 7.0, 60)))))
        val r = p.tracks[0].regions[0]
        assertTrue(r.wheels.isEmpty())  // the last take is heard
        val comp = p.updateRegion(r.id) { it.swipe(r.takes[0].id, 0.0, 2.0).swipe(r.takes[1].id, 4.0, 6.0) }
        assertEquals(listOf(0.25f, 0f, 0.5f, 0f), comp.tracks[0].regions[0].wheels.of(ModWheel).at(1.0, 3.0, 5.0, 7.0))
        val edited = comp.setWheel(r.id, ModWheel, line(0.0 to 0.25f, 2.0 to 0.25f, 2.0 to 0f, 4.0 to 0f, 4.0 to 1f, 6.0 to 1f, 6.0 to 0f)).refreshed(comp)
        val takes = edited.tracks[0].regions[0].takes
        assertEquals(listOf(0.5f, 1f, 0.5f), takes[1].wheels.of(ModWheel).at(3.0, 5.0, 7.0))
        assertEquals(listOf(0.25f, 0.25f), takes[0].wheels.of(ModWheel).at(1.0, 6.0))
        assertEquals(listOf(0.25f, 0f, 1f, 0f), edited.tracks[0].regions[0].wheels.of(ModWheel).at(1.0, 3.0, 5.0, 7.0))
        assertTrue(edited.setWheel(r.id, ModWheel, emptyList()).refreshed(edited).tracks[0].regions[0].wheels.isEmpty())
    }

    @Test fun `the engine is told in semitones`() {
        val p = start.region(0.0, 4.0, Wheel(BendWheel, line(0.0 to 0.5f)), Wheel(74, line(0.0 to 1f)), Wheel(PressureWheel, line(0.0 to 1f))).updateTrack(track) { it.copy(bendRange = 12) }
        val lanes = p.encodeSong(emptyList()).drop(4).toList()  // no tempos, meters, clips or samples
        assertEquals(2.0, lanes[0], 0.0)
        assertEquals(listOf(0.0, -2.0, 0.0), lanes.subList(1, 4))
        assertEquals(6.0, lanes[8], 1e-6)  // after the point it jumps from
    }

    @Test fun `automation that is off is not sent`() {
        val p = start.updateTrack(track) { it.copy(automation = listOf(Automation(null, VolumeParam, line(0.0 to 1f)))) }
        assertEquals(1.0, p.encodeSong(emptyList())[4], 0.0)
        assertEquals(0.0, p.updateTrack(track) { it.copy(autoMode = AutoMode.Off) }.encodeSong(emptyList())[4], 0.0)
    }

    // --- MIDI -------------------------------------------------------------------------------------------

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test fun `wheels are heard from a keyboard`() {
        val log = mutableListOf<String>()
        val p = MidiParser({ n, _ -> log += "+$n" }, { log += "-$it" }, { n, v -> log += "$n=%.2f".format(v) })
        fun feed(vararg v: Int) = p.feed(bytes(*v), 0, v.size)
        feed(0xE0, 0, 0, 0, 64, 127, 127)
        feed(0xB0, 1, 127, 7, 100, 64, 0, 11, 0, 0xD0, 127, 0, 0x90, 60, 1)
        assertEquals(listOf("128=-1.00", "128=0.00", "128=1.00", "1=1.00", "11=0.00", "129=1.00", "129=0.00", "+60"), log); log.clear()
        p.reset(); assertEquals(listOf("128=0.00", "-60"), log)  // unplugged in the middle of a bend
    }

    @Test fun `wheels survive a MIDI file`() {
        val p = start.addNote(track, Note(0, 0.0, 6.0, 60)).let { q -> q.updateRegion(q.tracks[0].regions[0].id) { it.copy(wheels = listOf(
            Wheel(BendWheel, line(1.0 to 0f, 2.0 to 1f, 3.0 to 1f, 3.0 to -0.5f)), Wheel(ModWheel, line(0.0 to 0f, 4.0 to 1f)), Wheel(ExpressionPedal, line(0.0 to 0.5f)))) } }
            .updateTrack(track) { it.copy(bendRange = 7) }
        val back = importMidi(p.toMidi(), "Back").project
        assertEquals(7, back.tracks[0].bendRange)
        val beats = doubleArrayOf(0.5, 1.5, 2.5, 3.5, 5.5)
        for (n in listOf(BendWheel, ModWheel, ExpressionPedal)) beats.forEach { assertEquals("$n at $it", p.song(n).valueAt(it), back.song(n).valueAt(it), 0.02f) }
        // A guitar's own bends and its wheel add up.
        val guitar = Project().addTrack(Instrument.Guitar).let { g -> g.addNote(g.tracks[0].id, Note(0, 0.0, 4.0, 60, expression = Expression(bend = Bend.Up))) }
            .let { g -> g.updateRegion(g.tracks[0].regions[0].id) { it.copy(wheels = listOf(Wheel(BendWheel, line(0.0 to 0.5f)))) } }
        val both = importMidi(guitar.toMidi(), "Both").project.tracks[0]
        assertEquals(24, both.bendRange)
        assertEquals(listOf(1.0, 3.0), listOf(both.wheelsOfSong().of(BendWheel).valueAt(0.0), both.wheelsOfSong().of(BendWheel).valueAt(3.5)).map { Math.round(it * 240) / 10.0 })
    }

    @Test fun `another device gets the wheels in time`() {
        val sent = ArrayList<Pair<List<Int>, Long>>()
        val player = MidiPlayer(object : MidiPort {
            override fun send(device: String, message: ByteArray, at: Long) { sent += message.map { it.toInt() and 0xFF } to at / 1_000_000 }
            override fun flush(device: String) {}
        })
        val p = Project(bpm = 120).addTrack(Instrument.ExternalMidi).let { q -> q.addNote(q.tracks[0].id, Note(0, 0.0, 4.0, 60, 1f)).updateTrack(q.tracks[0].id) { it.copy(midiOut = MidiOut("Synth", 2)) } }
            .let { q -> q.updateRegion(q.tracks[0].regions[0].id) { it.copy(wheels = listOf(Wheel(BendWheel, line(0.0 to 1f, 2.0 to 1f, 2.0 to 0f)), Wheel(74, line(0.0 to 0f, 2.0 to 1f)))) } }
        player.update(p); sent.clear()
        fun run(from: Int, to: Int) { for (t in from..to step 8) player.pump(SongClock(true, t / 500.0, 0.0, 1, 0, (1000L + t) * 1_000_000), (1000L + t) * 1_000_000) }
        player.pump(SongClock(false, 0.0, 0.0, 0, 0, 0), 0); run(0, 1400)
        val bends = sent.filter { it.first[0] == 0xE2 }
        assertEquals(listOf(listOf(0xE2, 127, 127), listOf(0xE2, 0, 64)), bends.map { it.first })
        assertTrue("before the note", sent.indexOfFirst { it.first[0] == 0xE2 } < sent.indexOfFirst { it.first[0] == 0x92 })
        assertEquals(2000.0, bends[1].second.toDouble(), 10.0)
        val cc = sent.filter { it.first[0] == 0xB2 && it.first[1] == 74 }.map { it.first[2] }
        assertEquals(cc.sorted().distinct(), cc); assertEquals(127, cc.last()); assertTrue(cc.size > 60)
        // The player's hand has priority until the next start, and bends are let go when the song stops.
        sent.clear(); player.wheel(p.tracks[0].id, BendWheel, -1f); run(1400, 1600)
        assertEquals(listOf(listOf(0xE2, 0, 0)), sent.map { it.first }.filter { it[0] == 0xE2 })
        player.pump(SongClock(false, 0.0, 0.0, 2, 0, 0), 0)
        assertEquals(listOf(0xE2, 0, 64), sent.last { it.first[0] == 0xE2 }.first)
    }
}
