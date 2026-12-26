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
        there("Play on Electric Guitar"); down(); picture("$size-chords-2"); down(); down(); down(); picture("$size-chords-2b")
        app.onNodeWithText("Put in the song").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); settle()
        assertEquals(listOf(1, 1, 0), vm.project.tracks.map { it.regions.size })
        assertTrue(vm.project.tracks[1].regions[0].notes.isNotEmpty()); assertEquals("Broken chords", vm.region!!.motion!!.pattern.name); assertTrue(vm.showChords)
        // The region has the same choices, and its steps can be edited.
        vm.pane = Pane.Roll; settle()
        there("Patterns: Rhythms"); there("Pattern Pulse"); assertEquals("Pulse", vm.region!!.motion!!.pattern.name)
        val before = vm.region!!.notes.size
        there("Edit the pattern's steps"); down(); picture("$size-chords-3")
        there("Whole chord row options"); press("Fill every step")
        assertTrue(vm.region!!.notes.size > before); app.onNodeWithText("Pulse, edited").assertExists()
        app.runOnUiThread { vm.savePattern(vm.region!!.motion!!.pattern.copy(name = "Mine")) }; settle()
        there("Patterns: your own"); there("Pattern Mine"); assertEquals("Mine", vm.region!!.motion!!.pattern.name)
        vm.undo(); vm.undo(); vm.undo(); vm.undo(); assertTrue(vm.project.tracks[0].regions.isEmpty())
    }
    @Test fun `unfolded, chords and a pattern make music`() = compose("unfolded")
    @Test @Config(qualifiers = "w384dp-h832dp-xhdpi") fun `folded, chords and a pattern make music`() = compose("folded")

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
