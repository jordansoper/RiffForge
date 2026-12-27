package com.riffforge

import com.riffforge.model.*
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.math.pow

class SynthTest {
    @Test fun `settings are the engine's, in its order`() {
        val names = File("src/main/cpp/core/Synth.h").readText().substringAfter("enum : int {").substringBefore("}").replace(Regex("//.*"), "").split(",").map { it.trim() }.filter { it.isNotEmpty() && it != "Count" }
        assertEquals(names, SynthParam.entries.map { it.name })
        val table = synthTable()
        assertEquals(names.size, table.size)
        SynthParam.entries.forEachIndexed { i, p ->
            val (min, max, def) = table[i]
            assertTrue(p.name, min < max && def in min..max)
            p.spec.choices?.let { assertEquals(p.name, it.size, (max - min).toInt() + 1); assertEquals(0f, min) }
            if (p.spec.log) assertTrue(p.name, min > 0)
        }
        assertEquals("each is shown once", SynthParam.entries, SynthSections.flatMap { it.params }.sorted())
    }

    @Test fun `patches are within range and all different`() {
        val table = synthTable()
        SynthPatches.forEach { p -> p.values.forEach { (k, v) -> assertTrue("${p.name} $k", v in table[k.ordinal][0]..table[k.ordinal][1]) } }
        assertEquals(SynthPatches.size, SynthPatches.map { it.values }.toSet().size)
    }

    @Test fun `only what counts is there to be set`() {
        fun shown(i: Instrument, vararg v: Pair<SynthParam, Int>) = SynthSections.flatMap { s -> i.synthParams(s) { p -> v.toMap()[p]?.toFloat() ?: synthTable()[p.ordinal][2] } }.toSet()
        val analog = shown(Instrument.Synth); assertTrue(SynthParam.Osc1Shape in analog && SynthParam.Fm in analog && SynthParam.Table !in analog && SynthParam.Op1Ratio !in analog && SynthParam.Grains !in analog)
        val wave = shown(Instrument.Synth, SynthParam.Engine to 1); assertTrue(SynthParam.Table in wave && SynthParam.Osc1Shape !in wave && SynthParam.Osc2Shape in wave && SynthParam.WarpAmount !in wave)
        assertTrue(SynthParam.WarpAmount in shown(Instrument.Synth, SynthParam.Engine to 1, SynthParam.Warp to 2))
        val fm = shown(Instrument.Synth, SynthParam.Engine to 2); assertTrue(SynthParam.Op4Sustain in fm && SynthParam.Osc1Tune in fm && SynthParam.Osc1Level !in fm && SynthParam.Osc2Shape !in fm && SynthParam.Cutoff in fm)
        val whole = shown(Instrument.Sampler); assertTrue(SynthParam.Grains in whole && SynthParam.GrainSize !in whole && SynthParam.OneShot in whole && SynthParam.Engine !in whole)
        val grains = shown(Instrument.Sampler, SynthParam.Grains to 1); assertTrue(SynthParam.GrainSize in grains && SynthParam.OneShot !in grains && SynthParam.Turns in grains)
        // Everything that automation and patches may set is to be found somewhere.
        assertEquals(SynthParam.entries.toSet(), analog + wave + fm + whole + grains + SynthParam.WarpAmount); assertTrue(shown(Instrument.Piano).isEmpty())
    }

    private fun sampler() = Project().addTrack(Instrument.Sampler)
    private fun Project.set(f: (Track) -> Track) = updateTrack(tracks[0].id, f)
    private fun Project.reloaded() = Json.decodeFromString<Project>(Json.encodeToString(this))

    @Test fun `a sound brings its patch, and automation reaches the engine`() {
        var p = Project().addTrack(Instrument.Lead).let { it.useSound(it.tracks[0].id, SoundLibrary.first { s -> s.name == "Acid Line" }) }
        assertEquals(Instrument.Synth, p.tracks[0].instrument); assertEquals(82f, p.tracks[0].synth[SynthParam.Resonance])
        p = p.withControl(p.tracks[0].id, SynthParam.Cutoff.target, 700f).set { it.withAutomation(SynthParam.Cutoff.target, listOf(AutomationPoint(0.0, 100f))) }
        assertEquals(700f, p.tracks[0].synth[SynthParam.Cutoff]); assertEquals(p, p.reloaded())
        assertEquals(listOf(1.0, p.tracks[0].slot.toDouble(), -3.0, SynthParam.Cutoff.ordinal.toDouble(), 1.0, 0.0, 100.0, 0.0), p.encodeSong(emptyList()).drop(4))
        assertTrue(p.useSound(p.tracks[0].id, SoundLibrary.first { it.name == "Harp" }).tracks[0].synth.isEmpty())
    }

    @Test fun `samplers of older projects play as they did`() {
        val p = sampler().set { it.copy(samples = mapOf(72 to "b.wav", 60 to "a.wav")) }.reloaded()
        assertEquals(listOf("a.wav" to 60, "b.wav" to 72), p.tracks[0].sampleZones.map { it.file to it.root })
        assertEquals(setOf("a.wav", "b.wav"), p.audioFiles())
        val z = p.tracks[0].sampleZones
        assertEquals(0..66, z.keysOf(z[0])); assertEquals(67..127, z.keysOf(z[1]))
        val song = p.encodeSong(listOf("a.wav", "b.wav"))
        assertEquals(4 + 2 * 17 + 2, song.size); assertEquals(listOf(60.0, 0.0, -1.0, -1.0, 0.0, 1.0, 1.0), song.toList().subList(5, 12))
        val edited = p.set { t -> t.withZones(t.sampleZones.map { it.copy(loop = true) }) }
        assertTrue(edited.tracks[0].samples.isEmpty()); assertEquals(edited, edited.reloaded()); assertEquals(setOf("a.wav", "b.wav"), edited.audioFiles())
    }

    private fun heard(hz: Float?, frames: Int = 50, hits: DoubleArray = doubleArrayOf()) = Heard(hits, FloatArray(frames * 2) { if (it % 2 == 0) hz ?: 0f else 0.5f })

    @Test fun `keys are found by name and by ear`() {
        assertEquals(listOf(60, 54, 58, null, null, 21), listOf("Piano C4", "Cello F#3 loud", "sax_Bb3", "Drumloop", "take 12", "A0").map(::keyInName))
        assertEquals(69 to 0f, rootOf("Horn A3", heard(440f)))  // an octave out
        assertEquals(57 to 0f, rootOf("Horn A3", null))
        assertEquals(69 to -20f, rootOf("Horn", heard(440f * 2f.pow(0.2f / 12))))
        assertEquals(69 to 0f, rootOf("Vocal C2", heard(440f)))  // the ear is right about the letter
        assertNull(rootOf("Noise", heard(null))); assertNull(rootOf("Noise", heard(440f, 5)))
    }

    @Test fun `files are laid out and loops cut up`() {
        val spread = emptyList<SampleZone>().adding(listOf("a" to (48 to 5f), "b" to null), false)
        assertEquals(listOf(48 to 5f, 60 to 0f), spread.map { it.root to it.tune }); assertTrue(spread.all { it.automatic })
        val each = spread.adding(listOf("c" to null, "d" to null), true)
        assertEquals(listOf(36, 37), each.drop(2).map { it.root }); assertEquals(listOf(38), each.adding(listOf("e" to null), true).drop(4).map { it.low })
        val cut = SampleZone("x", start = 0.1, loop = true).slices(listOf(0.0, 0.11, 0.5, 0.9, 1.99), 2.0)
        assertEquals(listOf(0.1 to 0.5, 0.5 to 0.9, 0.9 to 0.0), cut.map { it.start to it.end })
        assertEquals(listOf(36, 37, 38), cut.map { it.high }); assertTrue(cut.none { it.loop })
    }
}
