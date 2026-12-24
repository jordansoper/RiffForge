package com.riffforge

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import com.riffforge.model.*
import com.riffforge.ui.*
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.annotation.Config

/** Holding notes in the piano roll and in tab. */
abstract class NoteMenuTests(private val name: String) : AppTest() {
    private fun fresh(pane: Pane = Pane.Roll) {
        app.runOnUiThread {
            vm.addingTrack = false
            vm.edit { Project(name = "Test").addTrack(Instrument.Guitar).let { p -> p.addNote(p.tracks[0].id, Note(0, 0.0, 1.0, 45, 0.5f)).let { q -> q.addNote(q.tracks[0].id, Note(0, 1.0, 1.0, 47, 0.5f), q.tracks[0].regions[0].id) } } }
            vm.selectTrack(vm.project.tracks[0].id); vm.selectRegion(vm.project.tracks[0].regions[0].id); vm.tracksShown = false; vm.pane = pane; vm.tool = Tool.Select
        }
        settle(); settle()
    }
    private val notes get() = vm.project.tracks[0].regions[0].notes.sortedBy { it.start }
    private val grid get() = app.onNodeWithContentDescription("Note grid", substring = true)
    /** The two notes are a tone apart, centred on the middle of the grid; a row is 20 dp. */
    private fun TouchInjectionScope.on(beat: Float, pitch: Int) = Offset(beat * 92.dp.toPx(), visibleSize.height / 2f + (46 - pitch) * 20.dp.toPx())
    private fun hold(beat: Float, pitch: Int) { grid.performTouchInput { longClick(on(beat, pitch)) }; settle() }

    @Test fun oneNoteOrSeveral() {
        fresh()
        hold(0.5f, 45); assertEquals(setOf(notes[0].id), vm.notes); assertTrue(menuRows().let { (rows, _) -> rows.containsAll(listOf("Delete note", "Cut", "Copy", "Duplicate", "Repeat…", "Transpose…", "Mute")) })
        tap("Transpose…"); tap("Octave up"); press("Transpose"); assertEquals(listOf(57, 47), notes.map { it.pitch }); tap("Undo")
        app.runOnUiThread { vm.selectNotes { true } }; settle(); hold(1.5f, 47); assertEquals("they stay selected", 2, vm.notes.size)
        tap("Repeat…"); tap("Repeat 3 times"); picture("note-repeat-$name", app.onNode(isDialog())); press("Repeat")
        assertEquals((0..7).map { it.toDouble() }, notes.map { it.start }); picture("note-repeated-$name"); tap("Undo"); assertEquals(2, notes.size)
        hold(0.5f, 45); tap("Mute"); assertTrue(notes[0].muted); picture("note-muted-$name"); hold(0.5f, 45); tap("Unmute"); assertFalse(notes[0].muted)
        hold(0.5f, 45); tap("Timing, speed and reverse  ›"); assertTrue(menuRows().second); tap("Half speed"); assertEquals(2.0, notes[0].length, 0.0); tap("Undo")
        app.runOnUiThread { vm.selectNotes { true } }; settle(); hold(0.5f, 45); tap("Repeat, join and select  ›"); assertTrue(menuRows().second); tap("Set cycle to notes"); assertEquals(2.0, vm.project.loopEnd, 0.0)
        hold(0.5f, 45); tap("Delete notes"); assertTrue(notes.isEmpty()); tap("Undo deleting 2 notes"); assertEquals(2, notes.size)
    }

    @Test fun pasteWhereTheFingerWas() {
        fresh()
        hold(0.5f, 45); tap("Cut"); assertEquals(1, notes.size)
        hold(3.1f, 50); assertEquals(1, notes.size); tap("Paste here"); assertEquals(listOf(1.0, 3.0), notes.map { it.start }); assertEquals(45, notes[1].pitch)
        app.runOnUiThread { vm.pasteAt(9.3) }; settle()
        assertEquals("a region is made where there was none", listOf(0.0, 8.0), vm.project.tracks[0].regions.map { it.start }); assertEquals(1.25, vm.region!!.notes[0].start, 0.0); assertEquals(1, vm.notes.size)
    }

    @Test fun dragsTapsAndDrawingStillWork() {
        fresh()
        grid.performTouchInput { down(on(0.5f, 45)); moveBy(Offset(46.dp.toPx(), 0f)); moveBy(Offset(46.dp.toPx(), 0f)); up() }; settle()
        assertEquals(1.0, notes.first { it.pitch == 45 }.start, 0.0); assertTrue(app.onAllNodes(isPopup()).fetchSemanticsNodes().isEmpty())
        app.runOnUiThread { vm.tool = Tool.Draw }; settle()
        grid.performTouchInput { click(on(2.6f, 48)) }; settle(); assertEquals(3, notes.size)
        hold(3.2f, 50); assertEquals("holding draws nothing", 3, notes.size); tap("Select all"); assertEquals(3, vm.notes.size)
        tap("Edit notes"); tap("Region  ›"); tap("Mute"); assertTrue(vm.region!!.muted)
    }

    @Test fun tabHasItToo() {
        fresh(Pane.Tab)
        // 45 is the open A, the second of six strings from the bottom.
        app.onNodeWithContentDescription("Tab staff", substring = true).performTouchInput {
            val marks = 18.dp.toPx(); val row = minOf((visibleSize.height - marks) / 6, 46.dp.toPx())
            longClick(Offset(8.dp.toPx(), marks + (visibleSize.height - marks - row * 6) / 2 + row * 4.5f))
        }; settle()
        assertTrue("${menuRows()}", "Repeat…" in menuRows().first); tap("Duplicate"); assertEquals(3, notes.size); picture("note-tab-$name")
    }
}

class NoteMenuTest : NoteMenuTests("wide")
@Config(qualifiers = "w384dp-h832dp-xhdpi")
class FoldedNoteMenuTest : NoteMenuTests("folded")
