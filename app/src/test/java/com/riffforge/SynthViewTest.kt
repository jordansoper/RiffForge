package com.riffforge

import androidx.compose.ui.test.*
import com.riffforge.model.*
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.annotation.Config
import java.io.File

class SynthViewTest : AppTest() {
    private val track get() = vm.project.tracks.last()
    private fun add(i: Instrument) { press("Cancel"); vm.edit { it.addTrack(i) }; vm.selectTrack(track.id); vm.openPlugins(); settle() }
    /** Work goes on in the background, whose results arrive on this thread. */
    private fun await(what: () -> Boolean) { repeat(100) { if (what()) return; Thread.sleep(20); app.runOnIdle {}; settle() }; fail("It did not happen.") }

    private fun synth(size: String) {
        add(Instrument.Synth)
        app.onNodeWithText("Oscillator 1").assertExists()
        tap("Oscillator 1 Wave Square")
        assertEquals(3f, track.synth[SynthParam.Osc1Shape])
        app.onNode(hasContentDescription("Cutoff,", substring = true)).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(500f) }; settle()
        assertEquals(500f, track.synth[SynthParam.Cutoff]); app.onNodeWithText("Edited").assertExists()
        // Folded, a text field never comes to rest in these tests.
        if (size == "folded") app.runOnUiThread { vm.savePatch("Mine", track) }
        else { press("Edited"); press("Save patch…"); app.onNode(hasSetTextAction()).performTextInput("Mine"); settle(); press("Save") }
        settle()
        assertEquals("Mine", vm.patches.single().name); app.onNodeWithText("Mine").assertExists()
        press("Mine"); app.onNodeWithText("Reese Bass").performScrollTo(); press("Reese Bass")
        assertEquals(3f, track.synth[SynthParam.Unison])
        picture("$size-synth")
        // An effect takes the page, and the synthesizer comes back.
        vm.setEffects(track.id) { listOf(newEffect(EffectType.Reverb)) }; settle()
        press("Reverb"); app.onNodeWithText("Oscillator 1").assertDoesNotExist()
        tap("Open the synthesizer"); app.onNodeWithText("Oscillator 1").assertExists()
    }
    @Test fun `unfolded, a synthesizer is edited and its patch kept`() = synth("unfolded")
    @Test @Config(qualifiers = "w384dp-h832dp-xhdpi") fun `folded, a synthesizer is edited and its patch kept`() = synth("folded")

    private fun sampler(size: String) {
        SilentEngine.wave = FloatArray(201) { if (it == 0) 2f else (1f - (it % 50) / 50f) * 0.9f }
        SilentEngine.hits = doubleArrayOf(0.0, 0.5, 1.0, 1.5); SilentEngine.pitch = FloatArray(400) { if (it % 2 == 0) 220f else 0.5f }
        listOf("Drums", "Voice A3").forEach { File(vm.audio.dir, "$it.wav").apply { parentFile!!.mkdirs() }.writeBytes(ByteArray(400)) }
        add(Instrument.Sampler)
        tap("Add samples"); tap("Choose Drums"); tap("Choose Voice A3"); press("Add 2")
        await { track.sampleZones.size == 2 }
        assertEquals(listOf(57, 57), track.sampleZones.map { it.root })
        await { com.riffforge.audio.AudioController.waveforms.value.size == 2 }; settle()
        tap("Loop"); assertTrue(track.zones[0].loop)
        tap("Recorded on: higher"); assertEquals(58, track.zones[0].root)
        tap("Choose keys automatically"); assertFalse(track.zones[0].automatic)
        app.onNodeWithContentDescription("Wave. Drag the ends, or the loop's.").performTouchInput { swipe(androidx.compose.ui.geometry.Offset(2f, 10f), androidx.compose.ui.geometry.Offset(width / 4f, 10f), 200) }; settle()
        assertEquals(0.5, track.zones[0].start, 0.1)
        picture("$size-sampler")
        tap("Slice to keys")
        await { track.sampleZones.size > 2 }
        assertEquals(1f, track.synth[SynthParam.OneShot])
        assertEquals(36, track.sampleZones[0].low)
        vm.undo(); assertEquals(2, track.sampleZones.size)
        tap("Remove the sample"); assertEquals("Voice A3.wav", track.sampleZones.single().file)
    }
    @Test fun `unfolded, samples are added, edited and sliced`() = sampler("unfolded")
    @Test @Config(qualifiers = "w384dp-h832dp-xhdpi") fun `folded, samples are added, edited and sliced`() = sampler("folded")
}
