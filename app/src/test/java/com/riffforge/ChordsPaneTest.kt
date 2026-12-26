package com.riffforge

import androidx.compose.ui.test.*
import com.riffforge.model.*
import com.riffforge.ui.Pane
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.annotation.Config

class ChordsPaneTest : AppTest() {
    private fun there(text: String) { app.onNode(hasContentDescription(text)).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); settle() }
    private fun down(by: Float = 0.7f) { app.onAllNodes(isRoot())[0].performTouchInput { swipe(androidx.compose.ui.geometry.Offset(3f, height * 0.88f), androidx.compose.ui.geometry.Offset(3f, height * (0.88f - by * 0.45f)), 400) }; settle(); settle() }

    private fun compose(size: String) {
        press("Cancel")
        vm.edit { it.addTrack(Instrument.Piano).addTrack(Instrument.Guitar).addTrack(Instrument.Drums) }; vm.selectTrack(vm.project.tracks[0].id); settle()
        tap("Chords")
        assertEquals(Pane.Chords, vm.pane)
        // Tap to hear, + to add.
        app.onAllNodesWithContentDescription("Hear C")[0].performClick(); settle(); assertTrue(vm.desk.steps.isEmpty())
        for (c in listOf("C", "Am", "F", "G")) { app.onAllNodesWithContentDescription("Add $c")[0].performClick(); settle() }
        assertEquals(listOf("C", "Am", "F", "G"), vm.desk.steps.map { it.chord.name })
        picture("$size-chords-1")
        there("Remove the chord"); there("Chord 3, F, 1 bar"); there("Add the chord again"); assertEquals(listOf("C", "Am", "F", "F"), vm.desk.steps.map { it.chord.name })
        there("Patterns: Arpeggios"); there("Pattern Broken chords")
        down(); picture("$size-chords-2"); down(); down(); down()
        // The bar stays where it is, and what is made goes on the selected track.
        app.onNodeWithContentDescription("Play the progression").assertIsDisplayed(); picture("$size-chords-2b")
        tap("Put in the song on Grand Piano"); assertEquals(listOf(1, 0, 0), vm.project.tracks.map { it.regions.size })
        vm.selectTrack(vm.project.tracks[1].id); settle(); tap("Put in the song on Electric Guitar")
        assertEquals(listOf(1, 1, 0), vm.project.tracks.map { it.regions.size })
        assertTrue(vm.project.tracks[1].regions[0].notes.isNotEmpty()); assertEquals("Broken chords", vm.region!!.motion!!.pattern.name); assertTrue(vm.showChords)
        // The region has the same choices, and its steps can be edited.
        vm.selectTrack(vm.project.tracks[0].id); vm.selectRegion(vm.project.tracks[0].regions[0].id); vm.pane = Pane.Roll; settle()
        there("Patterns: Rhythms"); there("Pattern Pulse"); assertEquals("Pulse", vm.region!!.motion!!.pattern.name)
        val before = vm.region!!.notes.size
        there("Edit the pattern's steps"); down(); picture("$size-chords-3")
        there("Whole chord row options"); press("Fill every step")
        assertTrue(vm.region!!.notes.size > before); app.onNodeWithText("Pulse, edited").assertExists()
        app.runOnUiThread { vm.savePattern(vm.region!!.motion!!.pattern.copy(name = "Mine")) }; settle()
        there("Patterns: your own"); there("Pattern Mine"); assertEquals("Mine", vm.region!!.motion!!.pattern.name)
        repeat(5) { vm.undo() }; assertTrue(vm.project.tracks[0].regions.isEmpty())
    }
    @Test fun `unfolded, chords and a pattern make music`() = compose("unfolded")
    @Test @Config(qualifiers = "w384dp-h832dp-xhdpi") fun `folded, chords and a pattern make music`() = compose("folded")

    @Test fun `chords open in the piano roll and are chords again`() {
        press("Cancel"); vm.edit { it.addTrack(Instrument.Piano) }; vm.selectTrack(vm.project.tracks[0].id); settle(); tap("Chords")
        app.onAllNodesWithContentDescription("Add C")[0].performClick(); settle(); tap("Put in the song on Grand Piano")
        vm.selectRegion(vm.project.tracks[0].regions[0].id); vm.pane = Pane.Roll; settle()
        tap("Show the notes in the piano roll"); picture("chords-notes")
        app.onNode(hasContentDescription("Note grid.", substring = true)).assertExists(); assertNotNull(vm.region!!.motion)
        tap("Show chords"); app.onNode(hasContentDescription("Note grid.", substring = true)).assertDoesNotExist()
        tap("Show the notes in the piano roll")
        // Changing a note keeps the rest, and Undo gives the chords back.
        val n = vm.region!!.notes; app.runOnUiThread { vm.notes = setOf(n[0].id); vm.changeNotes { it.copy(pitch = it.pitch + 1) } }; settle()
        assertNull(vm.region!!.motion); assertEquals(n.size, vm.region!!.notes.size); assertEquals(n[0].pitch + 1, vm.region!!.notes.find { it.id == n[0].id }!!.pitch)
        app.onNode(hasContentDescription("Show chords")).assertDoesNotExist()
        app.runOnUiThread { vm.undo() }; settle(); assertNotNull(vm.region!!.motion)
    }

    @Test fun `what is changed is heard while it plays`() {
        press("Cancel"); vm.edit { it.addTrack(Instrument.Piano).addTrack(Instrument.Bass) }; vm.selectTrack(vm.project.tracks[0].id); settle(); tap("Chords")
        for (c in listOf("C", "F")) { app.onAllNodesWithContentDescription("Add $c")[0].performClick(); settle() }
        vm.clock = { android.os.SystemClock.uptimeMillis() * 1_000_000 }
        fun wait(ms: Long): List<Int> { SilentEngine.struck.clear(); org.robolectric.shadows.ShadowLooper.idleMainLooper(ms, java.util.concurrent.TimeUnit.MILLISECONDS); settle(); return SilentEngine.struck.toList() }
        tap("Play the progression"); assertTrue(vm.hearing && vm.desk.playing); app.onNodeWithContentDescription("Stop playback").assertIsDisplayed()
        // It goes round until it is stopped: two bars at 120 are four seconds.
        val long = wait(12000); assertTrue("$long", long.size in 12..40)
        there("Patterns: Rhythms"); there("Pattern Pulse"); assertTrue(vm.hearing && vm.desk.playing)
        val pulse = wait(4000); assertTrue("$pulse", pulse.size >= 40)
        // Steps, chords and the track too.
        there("Edit the pattern's steps"); there("Whole chord row options"); press("Fill every step"); assertTrue(vm.desk.playing)
        val full = wait(4000); assertTrue("${pulse.size} ${full.size}", full.size > pulse.size * 1.5)
        app.onAllNodesWithContentDescription("Add Dm")[0].performClick(); settle(); assertTrue(vm.desk.playing); assertTrue(wait(6000).any { it % 12 == 2 })
        vm.selectTrack(vm.project.tracks[1].id); settle(); val bass = wait(4000); assertTrue("$bass", bass.isNotEmpty() && bass.max() < full.max())
        tap("Stop playback"); assertFalse(vm.hearing); assertTrue(wait(3000).isEmpty())
        // Leaving the page stops it as well.
        tap("Play the progression"); vm.pane = Pane.Mixer; settle(); assertFalse(vm.hearing)
    }

    @Test fun `any chord can be chosen or made`() {
        press("Cancel"); vm.edit { it.addTrack(Instrument.Piano) }; settle()
        tap("Chords"); there("Choose any chord or make one")
        there("Chord type 7♯9"); there("Root E")
        press("Add"); assertEquals("E7#9", vm.desk.steps.single().chord.name)
        there("Choose any chord or make one"); there("Make your own chord")
        there("Note ♭5"); app.onNode(hasSetTextAction()).performTextInput("odd"); settle(); press("Save"); press("Add")
        assertEquals("C odd", vm.desk.steps[1].chord.name); assertEquals(listOf(0, 4, 6, 7), vm.shelf.shapes.single().intervals)
    }
}
