package com.riffforge

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import com.riffforge.model.*
import com.riffforge.ui.Pane
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.annotation.Config

class DrumPadsTest : AppTest() {
    private val track get() = vm.track!!
    private val pads get() = app.onNodeWithContentDescription("Drum pads")
    private fun open() { vm.edit { Project().addTrack(Instrument.Drums, "Drums") }; vm.selectTrack(vm.project.tracks[0].id); vm.pane = Pane.Play; vm.tracksShown = false; settle() }
    private fun knob(name: String, value: Float) { app.onNode(hasContentDescription("$name,", substring = true) and hasSetProgress()).performSemanticsAction(SemanticsActions.SetProgress) { it(value) }; settle() }
    private fun hasSetProgress() = SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)
    /** The middle of a pad, in a grid of [cols]. */
    private fun strike(i: Int, cols: Int) { pads.performTouchInput { val rows = track.drumPads.size / cols; down(Offset(width * (i % cols + 0.5f) / cols, height * (i / cols + 0.5f) / rows)); up() }; settle() }

    private fun edits(cols: Int, name: String) {
        open()
        SilentEngine.struck.clear()
        picture("pads-$name")
        tap("Edit pads"); picture("pads-$name-edit")
        val sound = track.drumPads
        strike(5, cols)
        assertEquals(5, vm.pad); assertEquals(listOf(sound[5]), SilentEngine.struck.toList())
        val note = sound[5]

        // What it plays: a piece of another kit, heard as it is chosen.
        tap("Choose the sound of this pad"); tap("Sounds of the Drum Machine"); tap("Use Cowbell")
        assertEquals(DrumSound(Instrument.DrumMachine, 56), track.drum(note)); assertEquals("Cowbell", track.drumName(note))
        app.onNode(hasText("Done") and hasAnyAncestor(isDialog())).performSemanticsAction(SemanticsActions.OnClick); settle()
        // How it sounds, which reaches the engine.
        knob("Volume", -9f); knob("High", 6f); knob("Length", 300f)
        val (from, values) = SilentEngine.drums.getValue(track.slot to note)
        assertEquals(Triple(Instrument.DrumMachine.ordinal, 56, false), from)
        assertEquals(listOf(-9f, 300f, 6f), listOf(DrumParam.Volume, DrumParam.Length, DrumParam.High).map { values[it.ordinal] })
        tap("Mute this pad"); assertTrue(track.drum(note).muted); picture("pads-$name-set")
        tap("Mute this pad")
        tap("Copy this pad's settings")
        strike(8, cols); tap("Paste settings on this pad")
        assertEquals(DrumSound(values = track.drum(note).values), track.drum(sound[8]))

        // Which drum it is.
        tap("Which drum this pad plays"); tap("Ride 2")
        assertEquals(59, track.drumPads[8])
        vm.undo(); settle(); assertEquals(sound, track.drumPads)

        vm.pad = 5; settle(); tap("Reset this pad")
        assertFalse(track.changed(note)); assertFalse(track.slot to note in SilentEngine.drums)
        vm.undo(); settle(); assertEquals("Cowbell", track.drumName(note)); assertTrue(track.slot to note in SilentEngine.drums)

        tap("16 pads"); assertEquals(16, track.drumPads.size); picture("pads-$name-16")
        tap("Stop editing pads"); picture("pads-$name-done")
        vm.deleteTrack(track.id); settle(); assertTrue(SilentEngine.drums.isEmpty())
    }

    @Test fun `pads are set side by side on a wide screen`() = edits(3, "wide")

    @Config(qualifiers = "w384dp-h832dp-xhdpi")
    @Test fun `and one above the other when folded`() = edits(4, "folded")

    @Test fun `a right click opens a pad's settings without playing it`() {
        open(); SilentEngine.struck.clear()
        pads.performMouseInput { moveTo(Offset(5f, 5f)); press(MouseButton.Secondary); release(MouseButton.Secondary) }; settle()
        assertTrue(vm.padEditing); assertEquals(0, vm.pad); assertTrue(SilentEngine.struck.isEmpty())
    }
}
