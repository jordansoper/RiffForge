package com.riffforge

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import com.riffforge.model.*
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.annotation.Config

private const val Folded = "w384dp-h832dp-xhdpi"

/** The session player editor, step sequencer, chord track and tunings, as they are used. */
class EditorsTest : AppTest() {
    private fun region() = vm.project.tracks.last().regions.single()
    private fun openEditor(folded: Boolean) { if (folded) press("Editor") }

    private fun drummer(folded: Boolean) {
        tap("Family Drums"); tap("Drum Kit"); tap("Start with Session Player"); press("Create"); openEditor(folded)
        app.onNodeWithText("Drummer").assertExists()
        val before = region().notes
        assertTrue(before.isNotEmpty())
        tap("Style Funk"); assertEquals(Style.Funk, region().session!!.style); assertNotEquals(before, region().notes)
        tap("Kick plays"); assertTrue(region().notes.none { it.pitch == 36 }); tap("Kick plays")
        app.onNode(hasContentDescription("Complexity", substring = true)).performTouchInput { click(Offset(width * 0.9f, height * 0.1f)) }; settle()
        assertTrue(region().session!!.complexity > 0.85f && region().session!!.intensity > 0.85f)
        tap("Play it differently"); assertEquals(1, region().session!!.take)
        picture("${if (folded) "folded" else "unfolded"}-drummer")
        tap("Convert this region"); tap("Convert to MIDI region")
        assertFalse(region().generated)
        app.onNodeWithText("Drummer").assertDoesNotExist()
        vm.undo(); settle(); app.onNodeWithText("Drummer").assertExists()
    }
    @Test fun `unfolded, a drummer does as told`() = drummer(false)
    @Test @Config(qualifiers = Folded) fun `folded, a drummer does as told`() = drummer(true)

    private fun steps(folded: Boolean) {
        tap("Family Drums"); tap("Drum Kit"); tap("Start with Pattern"); press("Create"); openEditor(folded)
        assertTrue(region().notes.isEmpty())
        val shown = if (folded) 8 else 16; val kick = vm.project.tracks[0].regions[0].pattern!!.rows.indexOfFirst { it.pitch == 36 }
        val grid = app.onNodeWithContentDescription("Steps 1 to $shown")
        fun TouchInjectionScope.at(step: Int, row: Int) = Offset(width * (step + 0.5f) / shown, height * (row + 0.5f) / 8)
        grid.performTouchInput { click(at(0, kick)) }; settle()
        assertEquals(setOf(0), region().pattern!!.rows[kick].steps.keys); assertEquals(4, region().notes.size)
        // A drag paints a run, and undoes in one go.
        grid.performTouchInput { swipe(at(2, 3), at(6, 3), 200) }; settle()
        assertEquals((2..6).toSet(), region().pattern!!.rows[3].steps.keys)
        tap("Edit velocity")
        app.onNodeWithContentDescription("Steps 1 to $shown").performTouchInput { swipe(at(3, 3), at(3, 3) + Offset(0f, 120f), 200) }; settle()
        assertTrue(region().pattern!!.rows[3].steps.getValue(3).velocity < 0.75f)
        picture("${if (folded) "folded" else "unfolded"}-steps")
        vm.undo(); vm.undo(); assertTrue(region().pattern!!.rows[3].steps.isEmpty())
        tap("Hat closed row options"); tap("Fill every 2nd step"); assertEquals(8, region().pattern!!.rows[3].steps.size)
    }
    @Test fun `unfolded, steps are drawn and shaped`() = steps(false)
    @Test @Config(qualifiers = Folded) fun `folded, steps are drawn and shaped`() = steps(true)

    @Test fun `a bass player brings a chord track`() {
        tap("Family Bass"); tap("Bass Guitar"); tap("Start with Session Player"); tap("Key"); tap("G"); press("Create")
        assertEquals("G", vm.project.chordAt(0.0).name); assertEquals(7, region().notes[0].pitch % 12)
        app.onNode(hasContentDescription("Chord track", substring = true)).performTouchInput { click(Offset(10f, height / 2f)) }; settle()
        picture("chord-dialog", app.onNode(isDialog()))
        tap("Root A"); tap("Chord type Minor"); press("Set")
        assertEquals("Am", vm.project.chordAt(0.0).name); assertEquals(9, region().notes[0].pitch % 12)
        picture("unfolded-bass")
        // The next player joins in on the same chords.
        app.onNodeWithContentDescription("Add track").performClick(); settle()
        tap("Family Keys"); tap("Grand Piano"); tap("Start with Session Player")
        app.onNodeWithText("Chords to play").assertDoesNotExist()
        press("Create")
        assertEquals("Am", vm.project.chordAt(0.0).name); assertTrue(region().notes.isNotEmpty())
        tap("Broken chords"); assertEquals(Hands.Broken, region().session!!.hands)
        picture("unfolded-keys")
    }

    // Unfolded only: under Robolectric, any dialog with a text field that is as wide as the screen never goes idle.
    @Test fun `a tuning is made once and used again`() {
        tap("Tuning: Standard E"); tap("Tuning and strings…")
        repeat(2) { tap("String 6 down") }; tap("String 1 up"); tap("Add low string")
        picture("tuning-dialog", app.onAllNodes(isDialog()).onLast())
        press("Use tuning"); press("Create")
        assertEquals(listOf(33, 38, 45, 50, 55, 59, 65), vm.project.tracks[0].strings)
        app.onNodeWithContentDescription("Add track").performClick(); settle()
        tap("Tuning: Standard E"); app.onNodeWithText("My tuning", substring = true).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); settle()
        press("Create")
        assertEquals(vm.project.tracks[0].strings, vm.project.tracks[1].strings)
        press("Tab"); app.onNodeWithContentDescription("Tuning: My tuning").assertExists()
    }
}
