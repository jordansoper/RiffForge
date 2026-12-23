package com.riffforge

import com.riffforge.audio.MidiPlayer
import com.riffforge.audio.MidiPort
import com.riffforge.audio.SongClock
import com.riffforge.model.*
import org.junit.Assert.*
import org.junit.Test

/** 120 beats a minute: a beat is half a second. */
class MidiOutTest {
    private class Sent(val device: String, val bytes: List<Int>, val at: Long) { override fun toString() = "${bytes.joinToString(" ") { "%02X".format(it) }}@${(at + 500_000) / 1_000_000}" }
    private val sent = ArrayList<Sent>()
    private var flushes = 0
    private val player = MidiPlayer(object : MidiPort {
        override fun send(device: String, message: ByteArray, at: Long) { sent += Sent(device, message.map { it.toInt() and 0xFF }, at) }
        override fun flush(device: String) { flushes++ }
    })
    private fun notes() = sent.filter { it.bytes[0] shr 4 in 8..9 }.joinToString(" ")

    private fun song(vararg notes: Note, out: MidiOut = MidiOut("Synth", 2)) = Project(bpm = 120).addTrack(Instrument.ExternalMidi).let { p -> notes.fold(p) { q, n -> q.addNote(p.tracks[0].id, n) } }
        .let { p -> p.updateTrack(p.tracks[0].id) { it.copy(midiOut = out) } }
    private fun note(at: Double, length: Double, pitch: Int = 60) = Note(0, at, length, pitch, 1f)
    private fun Project.track(f: (Track) -> Track) = updateTrack(tracks[0].id, f)

    /** Runs the song from [from], started at [start] ms, for [ms], calling every 7 ms with sound heard 20 ms late. */
    private fun play(p: Project, ms: Int, start: Long = 1000, from: Double = 0.0, countIn: Double = 0.0, jump: Int = 1, at: (Int) -> Unit = {}) {
        for (t in 0..ms step 7) {
            at(t)
            var beat = from - countIn + t / 500.0; var lap = 0
            if (p.loopOn && beat - t / 500.0 < p.loopEnd) while (beat >= p.loopEnd) { beat -= p.loopEnd - p.loopStart; lap++ }
            player.pump(SongClock(true, beat, from, jump, lap, (start + t + 20) * 1_000_000), (start + t) * 1_000_000)
        }
    }
    private fun halt(jump: Int = 2) = player.pump(SongClock(false, 0.0, 0.0, jump, 0, 0), 0)

    @Test fun `notes go out ahead of time, marked with when they are heard`() {
        val p = song(note(0.0, 1.0), note(1.0, 0.5, 64)); player.update(p)
        halt(0); play(p, 900)
        assertEquals("92 3C 7F@1020 82 3C 00@1520 92 40 7F@1520 82 40 00@1770", notes())
        assertTrue(sent.all { it.device == "Synth" })
    }

    @Test fun `a device that is slow to sound is played early`() {
        val p = song(note(1.0, 1.0), out = MidiOut("Synth", 0, earlyMs = 30)); player.update(p)
        halt(0); play(p, 1000)
        assertEquals("90 3C 7F@1490 80 3C 00@1990", notes())
    }

    @Test fun `the cycle repeats and cuts notes at its end`() {
        val p = song(note(0.0, 0.5), note(1.5, 2.0, 64)).copy(loopOn = true, loopStart = 0.0, loopEnd = 2.0); player.update(p)
        halt(0); play(p, 2400)
        assertEquals("92 3C 7F@1020 82 3C 00@1270 92 40 7F@1770 82 40 00@2020 92 3C 7F@2020 82 3C 00@2270 92 40 7F@2770 82 40 00@3020 92 3C 7F@3020 82 3C 00@3270", notes())
    }

    @Test fun `nothing is played during a count-in or before the start`() {
        val p = song(note(0.0, 1.0), note(3.0, 0.5), note(4.0, 0.5, 64)); player.update(p)
        halt(0); play(p, 2300, from = 4.0, countIn = 4.0)
        assertEquals("92 40 7F@3020 82 40 00@3270", notes())
    }

    @Test fun `stopping and jumping leave nothing hanging`() {
        val p = song(note(0.0, 8.0), note(0.5, 8.0, 64)); player.update(p)
        halt(0); play(p, 224)  // the second note is on its way already
        sent.clear(); halt()
        assertEquals(1, flushes)
        assertEquals("82 3C 00@0 82 40 00@0 82 3C 00@1271 82 40 00@1271", notes())
        sent.clear(); play(p, 50, 5000, jump = 3); play(p, 50, 6000, from = 0.5, jump = 4)
        assertEquals("92 3C 7F@5020 82 3C 00@0 82 3C 00@5021 92 40 7F@6020", notes())
        player.pump(null, 0)  // the sound output went away
        assertTrue(notes().contains("82 40 00@0"))
    }

    @Test fun `losing the sound output for a moment does not start the song again`() {
        val p = song(note(0.0, 1.0), note(2.0, 1.0, 64), note(4.0, 1.0, 67)); player.update(p)
        play(p, 98)  // the first the player hears of the engine is that it has just started
        assertEquals("92 3C 7F@1020", notes()); sent.clear()
        player.pump(null, 0)
        assertTrue(notes().startsWith("82 3C 00@0")); sent.clear()
        for (t in 1500..2100 step 7) player.pump(SongClock(true, t / 500.0, 0.0, 1, 0, (1020L + t) * 1_000_000), (1000L + t) * 1_000_000)
        assertEquals("92 43 7F@3020", notes())
    }

    @Test fun `a note is cut short by what is launched after it began`() {
        val p = song(note(0.0, 16.0)); player.update(p); halt(0)
        val next = song(note(0.0, 2.0), note(2.0, 1.0, 64))
        play(p, 1800) { if (it == 497) player.update(next) }
        assertEquals("92 3C 7F@1020 82 3C 00@2020 92 40 7F@2020 82 40 00@2520", notes())
        sent.clear(); play(p, 700, 5000, from = 0.0, jump = 3) { if (it == 497) player.update(song()) }
        assertTrue(notes(), notes().startsWith("92 3C 7F@5020 82 3C 00@55"))
    }

    @Test fun `edits, mutes and a cycle switched off are followed while playing`() {
        val p = song(note(0.0, 8.0), note(2.0, 1.0, 64)).copy(loopOn = true, loopStart = 0.0, loopEnd = 1.0); player.update(p)
        halt(0)
        // Switched off just after the next round had been sent ahead.
        for (t in 0..483 step 7) player.pump(SongClock(true, t / 500.0, 0.0, 1, 0, (1020L + t) * 1_000_000), (1000L + t) * 1_000_000)
        val open = p.copy(loopOn = false); player.update(open); sent.clear()
        for (t in 490..1500 step 7) player.pump(SongClock(true, t / 500.0, 0.0, 1, 0, (1020L + t) * 1_000_000), (1000L + t) * 1_000_000)
        assertTrue(notes(), notes().contains("92 40 7F@2020 82 40 00@2520"))
        assertEquals(notes(), 1, sent.count { it.bytes[0] == 0x92 })

        halt(5); player.update(song(note(0.0, 8.0))); play(p.copy(loopOn = false), 100, 8000, jump = 6); sent.clear()
        player.update(song(note(0.0, 8.0)).track { it.copy(muted = true) })
        assertTrue(notes().startsWith("82 3C 00@0"))
        sent.clear(); player.noteOn(player.run { p.tracks[0].id }, 50, 1f); assertEquals("", notes())
    }

    @Test fun `a device is told its bank, program, volume and pan when it appears`() {
        val p = song(out = MidiOut("Synth", 1, program = 5, bankMsb = 1, bankLsb = 2)).track { it.copy(gain = MaxGain, pan = -1f) }
        player.update(p); sent.clear(); player.connected("Other"); assertTrue(sent.isEmpty())
        player.connected("Synth")
        assertEquals("B1 00 01@0 B1 20 02@0 C1 05@0 B1 07 7F@0 B1 0A 01@0", sent.joinToString(" "))
        sent.clear(); player.update(p.track { it.copy(gain = 0f) }); assertEquals("B1 07 00@0", sent.joinToString(" "))
        assertEquals(setOf("Synth"), player.devices)
    }

    @Test fun `volume follows its automation`() {
        val p = song(note(0.0, 4.0)).track { it.copy(automation = listOf(Automation(null, VolumeParam, listOf(AutomationPoint(0.0, 0f), AutomationPoint(2.0, MaxGain))))) }
        player.update(p); halt(0); play(p, 1100)
        val levels = sent.filter { it.bytes[0] == 0xB2 && it.bytes[1] == 7 }.map { it.bytes[2] }
        assertEquals(0, levels.first()); assertEquals(127, levels.last()); assertEquals(levels.sorted(), levels); assertTrue(levels.size > 50)
    }

    @Test fun `live notes are released, even when the track goes to another device`() {
        val p = song(); player.update(p); sent.clear(); val id = p.tracks[0].id
        player.noteOn(id, 60, 0.5f); player.noteOff(id, 60); player.noteOff(id, 60)
        assertEquals("92 3C 40@0 82 3C 00@0", notes())
        player.noteOn(id, 62, 0.5f); sent.clear()
        player.update(p.track { it.copy(midiOut = MidiOut("Other", 0)) })
        assertEquals("Synth" to listOf(0x82, 62, 0), sent[0].let { it.device to it.bytes })
    }

    @Test fun `stacks and solo reach other devices`() {
        val p = song(note(0.0, 1.0)).addTrack(Instrument.Piano).let { it.addStack(setOf(it.tracks[0].id), StackKind.Folder)!! }
        player.update(p.updateStack(p.stacks[0].id) { it.copy(muted = true) }.mixed()); halt(0); play(p, 100); assertEquals("", notes())
        player.update(p.updateTrack(p.tracks[1].id) { it.copy(soloed = true) }.mixed()); halt(); play(p, 100, jump = 3); assertEquals("", notes())
        val sum = p.convertStack(p.stacks[0].id, StackKind.Summing)!!; assertNull(sum.tracks[0].output)
    }

    @Test fun `a MIDI file keeps the program and the drum channel`() {
        val drums = song(note(0.0, 1.0, 36), out = MidiOut("Synth", 9)).toMidi().map { it.toInt() and 0xFF }
        assertTrue(drums.windowed(3).any { it == listOf(0x99, 36, 127) })
        assertTrue(song(note(0.0, 1.0), out = MidiOut(null, 3, program = 40)).toMidi().map { it.toInt() and 0xFF }.windowed(2).any { it == listOf(0xC0, 40) })
        assertEquals(128, GeneralMidi.size)
    }
}
