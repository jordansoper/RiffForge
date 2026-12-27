package com.riffforge

import androidx.compose.ui.test.*
import com.riffforge.audio.AudioController.NeuralFile
import com.riffforge.model.*
import com.riffforge.storage.portable
import com.riffforge.ui.*
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import kotlin.math.*

class MatchTest {
    private fun heard(db: (Double) -> Double) = List(SpectrumMean.Pitches) { db(SpectrumMean.hz(it)) }

    @Test fun `the balance of one sound becomes that of the other`() {
        // Falls by 3 dB an octave, and by 4.5 with a dip at 1 kHz and 12 dB louder.
        val mine = heard { -30 - 3 * log2(it / 100) }
        val goal = heard { -18 - 4.5 * log2(it / 100) - 5 * exp(-(log2(it / 1000)).pow(2)) }
        val db = matchGains(mine, goal)
        val left = (12..107).map { i -> goal[i] - mine[i] - matchCurve(SpectrumMean.hz(i), db) }; val middle = left.average()
        assertTrue("$db leaves ${left.map { it - middle }}", left.all { abs(it - middle) < 1.5 })
        assertTrue(db.all { abs(it) <= 15 })
        // Louder alone is no difference, and nothing is made of silence.
        assertTrue(matchGains(mine, mine.map { it + 20 }).all { it == 0f }); assertTrue(matchGains(heard { -120.0 }.mapIndexed { i, v -> if (i == 3) 0.0 else v }, goal).all { it == 0f })
        // No bell runs off where one of them has nothing.
        assertTrue(matchGains(mine.mapIndexed { i, v -> if (i > 80) -120.0 else v }, goal).all { abs(it) <= 15 })
    }

    @Test fun `what is heard is averaged as power`() {
        val m = SpectrumMean(); m.add(FloatArray(120) { -120f }); assertEquals(0, m.count)
        m.add(FloatArray(120) { -10f }); m.add(FloatArray(120) { -40f }); assertEquals(-13.0, m.mean()[5], 0.05); assertEquals(2, m.count)
    }

    @Test fun `a voice stays connected as settings change, and is not saved with them`() {
        val v = EffectSlot(EffectType.Vocoder, values = mapOf(SidechainParam to 3f, 0 to 2f))
        assertEquals(3f, v.with(EffectPresets[EffectType.Vocoder]!![0]).values[SidechainParam]); assertFalse(SidechainParam in v.portable().values)
        // In other plug-ins the same place is an ordinary knob.
        assertEquals(12f, EffectSlot(EffectType.GraphicEq, values = mapOf(SidechainParam to 12f)).portable().values[SidechainParam])
        assertEquals(StarterRoom, newEffect(EffectType.Convolution).room); assertNull(newEffect(EffectType.Convolution).cabinet)
    }
}

abstract class SoundTools(private val size: String) : AppTest() {
    private val new = listOf(EffectType.Convolution, EffectType.DynamicEq, EffectType.MatchEq, EffectType.Spectral, EffectType.BeatRepeat, EffectType.Vocoder, EffectType.Harmonizer)
    private val track get() = vm.project.tracks[0]
    private fun wait(until: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!until()) { check(System.currentTimeMillis() < end) { "Nothing happened." }; Thread.sleep(10); ShadowLooper.idleMainLooper(); settle() }
        settle()
    }
    private fun open(type: EffectType) {
        app.runOnUiThread {
            vm.addingTrack = false
            if (vm.project.tracks.size < 2) vm.edit { p -> p.addTrack(Instrument.Audio, "Voice").addTrack(Instrument.Synth, "Synth") }
            vm.selectTrack(track.id); vm.setEffects(track.id) { listOf(newEffect(type)) }; vm.tracksShown = false; vm.pane = Pane.Plugins; vm.effect = type
        }
        settle()
    }

    /** In the menu that is open, as the track list says the same. */
    private fun choose(row: String) { app.onNode(hasText(row) and hasClickAction() and hasAnyAncestor(isPopup())).performClick(); settle() }

    @Test fun `each has a page`() { for (t in new) { open(t); picture("fx-${t.name}-$size") } }

    @Test fun `a synthesizer makes its sound in three ways, and a sampler in two`() {
        app.runOnUiThread {
            vm.addingTrack = false; vm.edit { p -> p.addTrack(Instrument.Synth, "Synth").addTrack(Instrument.Sampler, "Sampler") }
            vm.selectTrack(track.id); vm.tracksShown = false; vm.pane = Pane.Plugins; vm.patchOpen = true
        }
        settle(); tap("Sound Kind Wavetable"); tap("Wavetable Warp Sync"); picture("synth-wave-$size"); app.onNodeWithContentDescription("Shape of the wave").assertExists()
        tap("Sound Kind FM"); tap("Operators Order 2 > 1, 4 > 3"); assertEquals(mapOf(SynthParam.Engine to 2f, SynthParam.Warp to 1f, SynthParam.Algorithm to 4f), track.synth); picture("synth-fm-$size")
        val sampler = vm.project.tracks[1]
        app.runOnUiThread { vm.setTrack(null, sampler.id) { t -> t.withZones(listOf(SampleZone("a.wav", 60))) }; vm.selectTrack(sampler.id) }; settle()
        tap("Grains Plays Grains"); assertEquals(1f, vm.project.tracks[1].synth[SynthParam.Grains]); picture("synth-grains-$size")
    }

    @Test fun `rooms are chosen`() {
        open(EffectType.Convolution); wait { vm.captures.list(NeuralFile.Space).size == 6 }
        assertTrue(StarterRoom in vm.captures.list(NeuralFile.Space)); assertFalse(StarterRoom in vm.captures.list(NeuralFile.Impulse))
        tap("Room: $StarterRoom"); press("Drum Room"); wait { track.effects[0].room == "Drum Room.wav" }
    }

    @Test fun `a voice comes from another track`() {
        open(EffectType.Vocoder); app.runOnUiThread { vm.setEffects(track.id) { l -> l.map { it.copy(values = mapOf(SidechainParam to 0f)) } } }; settle(); tap("Voice from this track"); choose("Synth"); assertEquals(vm.project.tracks[1].slot + 1f, track.effects[0].values[SidechainParam])
    }

    @Test fun `one sound is matched to another`() {
        open(EffectType.MatchEq)
        val at = { tilt: Double -> FloatArray(120) { (-30 - tilt * log2(SpectrumMean.hz(it) / 100)).toFloat() } }
        SilentEngine.heard = { at(3.0) }; tap("Listen to this sound"); repeat(3) { settle() }; tap("Stop listening to Voice"); assertTrue(track.effects[0].values.isEmpty())
        SilentEngine.heard = { at(4.0) }; tap("Listen to the sound to match"); choose("Synth"); repeat(3) { settle() }; picture("match-$size"); tap("Stop listening to Synth")
        val db = List(MatchBands) { track.effects[0].values[it]!! }; assertTrue("$db", db.first() > 2 && db.last() < -2); picture("matched-$size")
        app.runOnUiThread { vm.undo() }; settle(); assertTrue(track.effects[0].values.isEmpty())
        SilentEngine.heard = null
    }
}

class SoundToolsTest : SoundTools("wide")

@Config(qualifiers = "w384dp-h832dp-xhdpi")
class SoundToolsFoldedTest : SoundTools("folded")
