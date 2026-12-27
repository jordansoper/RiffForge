package com.riffforge

import com.riffforge.model.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class SoundsTest {
    private val playable = Instrument.entries.filter { it.hasNotes && it.hasAudio && it != Instrument.Sampler && it != Instrument.Plugin }

    @Test fun `instruments are the engine's, in its order`() {
        val text = File("src/main/cpp/core/Types.h").readText()
        val names = Regex("enum class Instrument[^{]*\\{([^}]*)\\}").find(text)!!.groupValues[1].replace(Regex("//.*"), "").split(",").map { it.trim() }.filter { it.isNotEmpty() && it != "Count" }
        assertEquals(names, Instrument.entries.map { it.name })
    }

    @Test fun `every instrument has its recordings, a place in the library and something to show`() {
        playable.forEach { i ->
            i.pack?.let { assertTrue(it, File("src/main/assets/instruments/$it.pack").exists()) }
            assertTrue(i.name, SoundLibrary.any { it.instrument == i && it.effects.isEmpty() })
            i.demonstration().let { d -> assertTrue(d.isNotEmpty()); assertTrue(i.name, d.all { it.pitch in 21..108 }) }
        }
        assertEquals(SoundLibrary.size, SoundLibrary.map { it.name }.toSet().size)
        assertTrue(SoundLibrary.all { it.effects.size <= MaxInserts })
        val listed = File("src/main/assets/instruments").list()!!.map { it.removeSuffix(".pack") }.toSet()
        assertEquals(Instrument.entries.mapNotNull { it.pack }.toSet(), listed)
    }

    @Test fun `instruments survive a MIDI file`() {
        playable.forEach { i ->
            val p = Project().addTrack(i).let { p -> p.addNote(p.tracks[0].id, Note(0, 0.0, 1.0, if (i.isKit) 36 else i.middle)) }
            assertEquals(i, importMidi(p.toMidi(false), "x").project.tracks.single().instrument)
        }
    }

    @Test fun `a sound keeps the notes, and the tuning where it can`() {
        val drop = Tuning("Mine", listOf(30, 40, 45, 50, 55, 59))
        val p = Project().addTrack(Instrument.Guitar, tuning = "Drop D").let { p -> p.addNote(p.tracks[0].id, Note(0, 0.0, 1.0, 50)).updateTrack(p.tracks[0].id) { it.copy(customTuning = drop, gain = 0.3f) } }
        val use = { name: String -> p.useSound(p.tracks[0].id, SoundLibrary.first { it.name == name }).tracks[0] }
        assertEquals(drop, use("Warm Nylon Guitar").currentTuning); assertEquals(2, use("Warm Nylon Guitar").effects.size)
        assertEquals(28, use("Upright Bass").strings[0]); assertNull(use("Hall Flute").customTuning)
        assertEquals(p.tracks[0].regions, use("Hall Flute").regions); assertEquals(0.3f, use("Hall Flute").gain)
    }
}
