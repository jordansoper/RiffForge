package com.riffforge

import com.riffforge.audio.MidiParser
import com.riffforge.model.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class MidiInTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    private fun file(type: Int, vararg tracks: ByteArray) = tracks.fold("MThd".toByteArray() + bytes(0, 0, 0, 6, 0, type, 0, tracks.size, 0, 96)) { a, t ->
        a + "MTrk".toByteArray() + bytes(0, 0, t.size shr 8, t.size and 255) + t
    }

    @Test fun `what is exported comes back`() {
        var p = Project(bpm = 140).setSongPoint(1, "Break", 70, TimeSignature(7, 8)).setSongPoint(2, "Riff", 180, TimeSignature(4, 4)).addTrack(Instrument.Drums).addTrack(Instrument.Bass)
        p.tracks.forEachIndexed { i, t -> repeat(5) { p = p.addNote(t.id, Note(0, it * 1.5 + i, 0.5, 36 + it, 0.8f)) } }
        val back = importMidi(p.toMidi(), "Back").project
        assertEquals(p.bpm to p.timeSignature, back.bpm to back.timeSignature)
        assertEquals(p.meterChanges, back.meterChanges); assertEquals(p.markers.map { it.name }, back.markers.map { it.name })
        p.tempoChanges.zip(back.tempoChanges).forEach { (a, b) -> assertEquals(a.beat, b.beat, 0.01); assertEquals(a.bpm, b.bpm) }
        assertEquals(2, back.tempoChanges.size)
        assertEquals(p.tracks.map { it.name to it.instrument }, back.tracks.map { it.name to it.instrument })
        fun notes(x: Project, i: Int) = x.tracks[i].regions.flatMap { r -> r.notes.map { Triple(Math.round((r.start + it.start) * 100), Math.round(it.length * 20), it.pitch) } }.sortedBy { it.first }
        for (i in 0..1) assertEquals(notes(p, i), notes(back, i))
        assertEquals(back.nextId, (back.tracks.flatMap { t -> t.regions.flatMap { r -> r.notes.map { it.id } + r.id } + t.id }.max()) + 1)
    }

    @Test fun `running status, zero velocity and one track with several channels`() {
        val t = bytes(0, 0xC0, 30, 0, 0x90, 60, 100, 0, 64, 90, 48, 60, 0, 0, 64, 0, 0, 0x99, 36, 127, 48, 0x89, 36, 0, 0, 0xFF, 0x2F, 0)
        val p = importMidi(file(0, t), "x").project
        assertEquals(listOf(Instrument.Guitar, Instrument.Drums), p.tracks.map { it.instrument })
        assertEquals(listOf(0.5, 0.5), p.tracks[0].regions[0].notes.map { it.length })
    }

    @Test fun `bad files are refused, not crashed on`() {
        val good = file(1, bytes(0, 0x90, 60, 100, 96, 0x80, 60, 0, 0, 0xFF, 0x51, 3, 7, 0xA1, 0x20, 0, 0xFF, 0x58, 4, 3, 2, 24, 8, 0, 0xFF, 0x2F, 0))
        importMidi(good, "ok")
        val random = Random(1)
        repeat(20000) {
            val bad = good.copyOf(if (it % 3 == 0) random.nextInt(good.size) else good.size)
            repeat(random.nextInt(4)) { if (bad.isNotEmpty()) bad[random.nextInt(bad.size)] = random.nextInt().toByte() }
            try { importMidi(bad, "bad").project.bars.bar(100.0) } catch (_: MidiFormatException) {}
        }
        assertThrows(MidiFormatException::class.java) { importMidi("hello".toByteArray(), "x") }
    }

    @Test fun `no more tracks than the mixer has`() {
        val r = importMidi(file(1, *Array(20) { bytes(0, 0x90, 60, 100, 96, 0x80, 60, 0) }), "many")
        assertEquals(MaxTracks, r.project.tracks.size); assertEquals(20 - MaxTracks, r.skippedTracks)
        assertEquals((0 until MaxTracks).toList(), r.project.tracks.map { it.slot })
    }

    @Test fun `live input`() {
        val log = mutableListOf<String>()
        val p = MidiParser({ n, v -> log += "+$n/$v" }, { log += "-$it" })
        fun feed(vararg v: Int) = p.feed(bytes(*v), 0, v.size)
        feed(0x90, 60); feed(100, 0xF8, 64, 0xFE, 90)          // running status, split, with clock in the middle
        feed(60, 0); assertEquals(listOf("+60/100", "+64/90", "-60"), log); log.clear()
        feed(0xB0, 64, 127, 0x80, 64, 0); assertTrue(log.isEmpty())  // the pedal holds it
        feed(0x90, 64, 50); assertEquals(listOf("-64", "+64/50"), log); log.clear()
        feed(0x80, 64, 0, 0xB0, 64, 0); assertEquals(listOf("-64"), log); log.clear()
        feed(0xF0, 1, 2, 3, 0xF7, 5, 6, 0xC0, 5, 0xE0, 0, 64, 0x90, 70, 1); assertEquals(listOf("+70/1"), log); log.clear()
        p.reset(); p.reset(); assertEquals(listOf("-70"), log)
    }
}
