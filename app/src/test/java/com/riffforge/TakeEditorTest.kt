package com.riffforge

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import com.riffforge.model.*
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.annotation.Config

class TakeEditorTest : AppTest() {
    private val folder get() = vm.project.tracks[0].regions.single()
    private val heard get() = folder.notes.sortedBy { it.start }.map { it.pitch }
    private fun at(beat: Double) { SilentEngine.position = beat; settle() }
    private fun play(pitch: Int, from: Double, to: Double) { at(from); vm.noteOn(vm.track!!, pitch, 0.8f, Articulation.Open); at(to); vm.noteOff(vm.track!!, pitch) }

    /** Records three passes of a two-bar cycle on a piano track, through the real transport code. */
    private fun record() {
        instrument("Keys", "Grand Piano"); press("Create")
        vm.edit { it.copy(loopOn = true, loopStart = 0.0, loopEnd = 8.0) }
        vm.toggleRecord(); SilentEngine.playing = true
        listOf(60, 64, 67).forEach { p -> for (b in 0 until 8 step 2) play(p + b / 2, b.toDouble(), b + 1.5) }
        SilentEngine.playing = false
        assertEquals("takes are written when recording stops", vm.midiTakes, vm.project.tracks[0].regions.isEmpty())
        vm.stop(); settle()
    }

    private fun comp(size: String) {
        vm.toggleMidiTakes()
        record()
        assertEquals(3, folder.takes.size); assertEquals(8.0, folder.length, 0.0)
        assertEquals(listOf(67, 68, 69, 70), heard)
        if (size == "folded") tap("Editor")
        tap("Use all of Take 1"); assertEquals(listOf(60, 61, 62, 63), heard)
        // Swipe over the second bar of take 2, which is the middle lane of three under the comp.
        val lanes = app.onNodeWithContentDescription("Take lanes", substring = true)
        lanes.performTouchInput {
            val h = height / 4f; val beat = 92.dp.toPx()
            down(Offset((if (size == "folded") 1.4f else 4f) * beat, 2.5f * h)); if (size != "folded") { moveBy(Offset(beat, 0f)); moveBy(Offset(2.5f * beat, 0f)) }; up()
        }
        settle()
        if (size != "folded") { assertEquals(listOf(60, 61, 66, 67), heard); picture("unfolded-takes") } else { assertEquals("a tap chooses that part", listOf(64, 65, 66, 67), heard); picture("folded-takes") }
        tap("Edit notes of the comp"); app.onNodeWithContentDescription("Note grid", substring = true).assertExists()
        press("‹ Takes")
        tap("Take 3 options"); press("Delete take"); assertEquals(2, folder.takes.size)
        val before = heard
        tap("Flatten take folder"); assertFalse(folder.isFolder); assertEquals(before, heard)
        vm.undo(); vm.undo(); assertEquals(3, folder.takes.size)
    }

    @Test fun `unfolded, passes become takes and are comped`() = comp("unfolded")
    @Test @Config(qualifiers = "w384dp-h832dp-xhdpi") fun `folded, passes become takes and are comped`() = comp("folded")

    @Test fun `without takes, passes are added together`() {
        record()
        assertFalse(folder.isFolder); assertEquals(12, folder.notes.size)
    }

    @Test fun `a hi-hat recorded over a kick and snare is added to them`() {
        instrument("Keys", "Grand Piano"); press("Create"); vm.countIn = false
        fun pass(vararg pitches: Int) {
            at(0.0); vm.toggleRecord(); SilentEngine.playing = true
            pitches.forEachIndexed { i, p -> play(p, i.toDouble(), i + 0.5) }
            SilentEngine.playing = false; vm.stop(); settle()
        }
        pass(36, 38, 36, 38); val beat = folder
        pass(42, 42, 42, 42)
        assertFalse(folder.isFolder); assertEquals(beat.id, folder.id); assertEquals(beat.length, folder.length, 0.0)
        assertEquals(listOf(36, 38, 36, 38), folder.notes.filter { it.pitch != 42 }.sortedBy { it.start }.map { it.pitch })
        assertEquals(4, folder.notes.count { it.pitch == 42 })
        vm.undo(); assertEquals("the second recording is one step", beat, folder)
    }
    private fun browse(size: String) {
        instrument("Strings", "Pizzicato Strings"); press("Create")
        tap("Pizzicato Strings options"); press("Change sound…")
        app.onNodeWithContentDescription("Use Pizzicato Strings").assertIsSelected()
        tap("Use Hall Strings")
        assertEquals(Instrument.Strings, vm.project.tracks[0].instrument); assertEquals(1, vm.project.tracks[0].effects.size)
        picture("$size-sounds", app.onNode(isDialog()))
        tap("Sounds: Drums"); var at = 0; while (app.onAllNodesWithContentDescription("Use Jazz Club Kit").fetchSemanticsNodes().isEmpty()) app.onNode(hasScrollToIndexAction()).performScrollToIndex(++at)
        tap("Use Jazz Club Kit"); press("Done")
        assertEquals(Instrument.JazzKit, vm.project.tracks[0].instrument)
        app.onNodeWithContentDescription("Use Jazz Club Kit").assertDoesNotExist()
    }
    @Test fun `unfolded, a sound is found and used`() = browse("unfolded")
    @Test @Config(qualifiers = "w384dp-h832dp-xhdpi") fun `folded, a sound is found and used`() = browse("folded")
}
