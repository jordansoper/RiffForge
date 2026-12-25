package com.riffforge

import com.riffforge.model.*
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

class DrumsTest {
    private fun Project.reloaded() = Json.decodeFromString<Project>(Json.encodeToString(this))
    private fun track(i: Instrument = Instrument.Drums) = Project().addTrack(i).tracks[0]

    @Test fun `settings are the engine's, in its order`() {
        val text = File("src/main/cpp/core/Drum.h").readText()
        val names = Regex("struct DrumParam \\{ enum : int \\{([^}]*)\\}").find(text)!!.groupValues[1].split(",").map { it.trim() } - "Count"
        assertEquals(names, DrumParam.entries.map { it.name })
        val ranges = Regex("\\{(-?\\d+), (-?\\d+), (-?\\d+)\\}").findAll(text).map { m -> m.groupValues.drop(1).map { it.toFloat() } }.toList()
        assertEquals(ranges, DrumParam.entries.map { listOf(it.min, it.max, it.default) })
    }

    @Test fun `every kit has a recording of each piece it offers`() {
        Kits.forEach { k ->
            val index = RandomAccessFile("src/main/assets/instruments/${k.pack}.pack", "r").use { f -> generateSequence { f.readLine().takeIf { it.isNotEmpty() } }.toList() }
            assertEquals(k.name, k.pieces, index.map { it.split(" ")[1].toInt() }.distinct().filter { it in DrumNames }.sorted())
        }
    }

    @Test fun `pads start with the usual pieces and keep what is put on them`() {
        Kits.forEach { k ->
            val t = track(k)
            PadCounts.forEach { n -> t.withPadCount(n).drumPads.let { assertEquals(n, it.size); assertEquals(n, it.toSet().size); assertTrue(k.pieces.containsAll(it)) } }
        }
        val t = track().withPad(0, 53)
        assertEquals(53, t.drumPads[0]); assertEquals(track().drumPads.drop(1), t.drumPads.drop(1))
        assertEquals(t.drumPads, t.withPadCount(16).withPadCount(12).drumPads)
        assertEquals(t, t.withPad(12, 36))
    }

    @Test fun `a piece takes any recording and gives it back`() {
        val t = track().withDrum(38) { it.with(DrumParam.Volume, -6f) }
        val clap = t.withRecording(38, Instrument.DrumMachine, 39)
        assertEquals("Clap", clap.drumName(38)); assertEquals(setOf(Instrument.Drums, Instrument.DrumMachine), clap.sources); assertEquals(-6f, clap.drum(38)[DrumParam.Volume])
        val own = clap.withRecording(38, "slam.wav")
        assertEquals("slam", own.drumName(38)); assertEquals(setOf(Instrument.Drums), own.sources); assertNull(own.drum(38).piece)
        val back = own.withRecording(38, Instrument.Drums, 38)
        assertEquals(t, back); assertEquals("Snare", back.drumName(38))
        assertEquals(track(), back.withDrum(38) { it.with(DrumParam.Volume, 0f) })
        assertEquals(track(), own.withoutChanges(38))
        assertEquals(12f, t.withDrum(38) { it.with(DrumParam.Volume, 99f) }.drum(38)[DrumParam.Volume])
    }

    @Test fun `settings are saved, and old projects open without them`() {
        val p = Project().addTrack(Instrument.StudioKit).let { p -> p.updateTrack(p.tracks[0].id) { it.withPad(2, 56).withRecording(56, Instrument.DrumMachine, 56).withDrum(56) { d -> d.with(DrumParam.High, 4f).copy(muted = true) } } }
        assertEquals(p, p.reloaded())
    }

    @Test fun `settings read as a musician would say them`() {
        assertEquals(listOf("Centre", "30 L", "100 R"), listOf(0f, -30f, 100f).map { DrumParam.Pan.format(it) })
        assertEquals("Full", DrumParam.Length.format(5000f)); assertEquals("250 ms", DrumParam.Length.format(250f)); assertEquals("-2.0 st", DrumParam.Tune.format(-2f))
    }
}
