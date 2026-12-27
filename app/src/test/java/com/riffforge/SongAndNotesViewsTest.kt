package com.riffforge

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import com.riffforge.audio.AudioController
import com.riffforge.model.*
import com.riffforge.ui.*
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File
import kotlin.math.exp

abstract class SongAndNotesViews(private val name: String) : AppTest() {
    private val wide get() = name == "wide"
    private fun wait(until: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!until()) { check(System.currentTimeMillis() < end) { "Nothing happened." }; Thread.sleep(10); ShadowLooper.idleMainLooper(); settle() }
        settle()
    }
    private val dialog get() = app.onNode(isDialog())
    private fun slide(what: String, to: Float) { app.onNodeWithContentDescription(what).performSemanticsAction(SemanticsActions.SetProgress) { it(to) }; settle() }

    private fun song() {
        app.runOnUiThread {
            vm.addingTrack = false
            vm.edit {
                var p = Project(name = "Test", markers = listOf(Marker(0.0, "Verse"), Marker(16.0, "Chorus"), Marker(32.0, "Bridge"))).addTrack(Instrument.Piano).addTrack(Instrument.Lead).addTrack(Instrument.Drums)
                fun put(track: Int, start: Double, vararg n: Pair<Double, Int>) { n.forEach { (b, k) -> p = p.addNote(p.tracks[track].id, Note(0, start + b, 0.9, k, 0.7f)) } }
                put(0, 0.0, 0.0 to 60, 1.0 to 64, 2.0 to 67, 3.0 to 65); put(1, 0.0, 0.0 to 67, 0.5 to 69, 1.5 to 71, 2.5 to 72); put(0, 16.0, 0.0 to 62, 1.0 to 66); put(2, 0.0, 0.0 to 36, 1.0 to 38); put(1, 32.0, 0.0 to 60)
                p
            }
            vm.selectTrack(vm.project.tracks[0].id); vm.selectRegion(vm.project.tracks[0].regions[0].id)
        }
        settle()
    }
    private val notes get() = vm.region!!.notes.sortedBy { it.start }
    private val grid get() = app.onNodeWithContentDescription("Note grid", substring = true)

    @Test fun keyAndGhosts() {
        song()
        tap("Key of the song"); tap("Key of G"); tap("Minor"); picture("key-$name", dialog); press("Set"); assertEquals(SongKey(7, Scale.Minor), vm.project.key); assertEquals(7, vm.desk.key)
        app.runOnUiThread { vm.setKey(SongKey(0)); vm.tracksShown = false; vm.pane = Pane.Roll; vm.tool = Tool.Select }; settle(); picture("key-roll-$name")
        tap("Show only the rows of C major"); assertTrue(vm.onlyScale); settle(); picture("key-rows-$name")
        // A row up from B is C, a semitone, and from C it is D, two.
        app.runOnUiThread { vm.selectNotes { it.pitch == 64 || it.pitch == 65 } }; settle()
        val before = notes.map { it.pitch }; assertEquals(listOf(60, 64, 67, 65), before)
        app.runOnUiThread { vm.snap = Snap.Off }
        // From the middle of the grid, whichever row that is: find the note by trying each.
        val row = 20
        var moved = false
        for (k in -8..8) {
            grid.performTouchInput { val at = Offset(1.4f * 92.dp.toPx(), visibleSize.height / 2f + (k + 0.25f) * row.dp.toPx()); if (at.y > 0 && at.y < visibleSize.height - 60.dp.toPx()) { down(at); moveBy(Offset(0f, -12.dp.toPx())); moveBy(Offset(0f, -10.dp.toPx())); up() } }; settle()
            if (notes.map { it.pitch } != before) { moved = true; break }
            app.runOnUiThread { vm.selectNotes { it.pitch == 64 || it.pitch == 65 } }; settle()
        }
        assertTrue(moved); assertEquals("by one row each, and F# has one as the chorus uses it", listOf(60, 65, 67, 66), notes.map { it.pitch }); tap("Undo")
        tap("Notes of other tracks"); assertFalse("a kit is no use behind a piano", "Drum Kit" in menuRows().first); tap("All tracks"); assertTrue(vm.ghosts); settle(); picture("ghosts-$name")
        tap("Notes of other tracks"); app.onNode(hasText("Synth Lead") and hasClickAction() and hasAnyAncestor(isPopup())).performClick(); settle(); assertEquals(vm.project.tracks[1].id, vm.ghostOf); tap("Notes of other tracks"); tap("Off"); assertFalse(vm.ghosts)
        app.runOnUiThread { vm.showOnlyScale(false); vm.selectRegion(vm.project.tracks[0].regions[1].id); vm.selectNotes { true } }; settle()
        app.runOnUiThread { vm.fitNotesToKey() }; settle(); assertEquals(listOf(62, 65), notes.map { it.pitch })
        tap("Key C major"); tap("No key"); assertNull(vm.project.key)
    }

    @Test fun sectionsMove() {
        song()
        val lane = app.onNodeWithContentDescription("Song sections.", substring = true)
        val at = { beat: Float -> Offset(beat * 22 * app.density.density, 10f) }
        lane.performTouchInput { longClick(at(1f)) }; settle(); assertEquals(0, vm.sectioning); picture("section-copy-$name", dialog)
        tap("More times"); press("Apply")
        assertEquals(listOf("Verse", "Verse", "Verse", "Chorus", "Bridge"), vm.project.markers.map { it.name }); picture("section-copied-$name"); tap("Undo")
        lane.performTouchInput { click(at(1f)) }; settle(); tap("Move, copy or delete bars"); tap("Move"); app.onNode(hasContentDescription("Where to") and hasClickAction()).performClick(); settle(); tap("Before Bridge, bar 9"); picture("section-move-$name", dialog)
        press("Apply"); assertEquals(listOf("Chorus", "Verse", "Bridge"), vm.project.markers.map { it.name })
        lane.performTouchInput { longClick(at(1f)) }; settle(); tap("Delete"); press("Apply"); assertEquals(listOf("Verse", "Bridge"), vm.project.markers.map { it.name })
        tap("Undo deleting Chorus"); assertEquals(3, vm.project.markers.size)
        lane.performTouchInput { longClick(at(1f)) }; settle(); tap("Insert empty bars"); picture("section-insert-$name", dialog); press("Apply"); assertEquals(16.0, vm.project.markers[0].beat, 0.0)
    }

    /** Four seconds with four hits, silent in the third. */
    private fun record() {
        SilentEngine.hits = doubleArrayOf(0.0, 1.0, 3.0, 3.5)
        SilentEngine.pitch = FloatArray(802) { i -> val s = i / 2 / 100.0; val from = SilentEngine.hits!!.lastOrNull { it <= s } ?: 0.0; if (i % 2 == 0) 0f else exp(-(s - from) * 6).toFloat() }
        SilentEngine.wave = FloatArray(401) { i -> if (i == 0) 4f else ((i - 1) / 100.0).let { s -> exp(-(s - SilentEngine.hits!!.last { it <= s }) * 6).toFloat() * 0.9f } }
        app.runOnUiThread { vm.addingTrack = false; vm.edit { Project(name = "Test").addTrack(Instrument.Audio) } }
        File(vm.audio.dir.apply { mkdirs() }, "hits.wav").writeBytes(ByteArray(64))
        app.runOnUiThread { vm.edit { p -> p.addClip(p.tracks[0].id, AudioClip("hits.wav"), 0.0, 4.0) }; vm.selectTrack(vm.project.tracks[0].id); vm.selectRegion(regions[0].id) }; settle()
        wait { "hits.wav" in AudioController.waveforms.value }
    }
    private val regions get() = vm.project.tracks[0].regions
    private fun ask(d: RegionDialog) { app.runOnUiThread { vm.regionDialog = d }; settle() }

    @Test fun recordingsAreCut() {
        record()
        app.onAllNodes(hasContentDescription("Arrangement.", substring = true))[0].performTouchInput { longClick(Offset(40f, 40 * app.density.density)) }; settle()
        tap("Change notes and audio  ›"); assertTrue(menuRows().second); tap("Strip silence…"); settle(); picture("strip-$name", dialog)
        app.onNodeWithText("2 regions are left.").assertExists(); slide("Silence is below", -20f); app.onNodeWithText("3 regions are left.").assertExists(); press("Strip"); assertEquals(3, regions.size); picture("stripped-$name"); tap("Undo"); assertEquals(1, regions.size)
        ask(RegionDialog.Hits); wait { app.onAllNodesWithText("4 regions.").fetchSemanticsNodes().isNotEmpty() }; picture("hits-$name", dialog); press("Split")
        assertEquals(listOf(0.0, 1.99, 5.99, 6.99), regions.map { Math.round(it.start * 1000) / 1000.0 }); tap("Undo")
        app.runOnUiThread { vm.pickThese(regions.map { it.id }.toSet()) }; ask(RegionDialog.Hits); wait { app.onAllNodesWithText("4 regions.").fetchSemanticsNodes().isNotEmpty() }; app.onNode(hasText("Split") and hasAnyAncestor(isDialog())).performClick(); settle(); assertEquals("all of them stay selected", 4, vm.picked!!.size)
    }

    @Test fun levelsAreDrawn() {
        record(); app.runOnUiThread { vm.pane = Pane.Roll; vm.tracksShown = wide }; settle()
        tap("Draw the level over the recording")
        val lane = app.onNodeWithContentDescription("Level of the recording", substring = true); val at = { beat: Float, y: Float -> Offset(beat * 92 * app.density.density, y) }
        lane.performTouchInput { click(at(1f, height * 0.3f)) }; settle(); lane.performTouchInput { click(at(3f, height * 0.7f)) }; settle()
        val l = regions[0].clip!!.levels; assertEquals(listOf(0.5, 1.5), l.map { Math.round(it.at * 100) / 100.0 }); assertTrue(l[0].db > l[1].db); picture("levels-$name")
        lane.performTouchInput { down(at(3f, height * 0.7f)); moveBy(Offset(0f, 30f)); moveBy(Offset(0f, height.toFloat())); up() }; settle(); assertEquals(Silent, regions[0].clip!!.levels[1].db, 0f)
        lane.performTouchInput { click(at(1f, height * 0.3f)) }; settle(); assertEquals(1, regions[0].clip!!.levels.size)
        tap("Edit audio"); tap("Reset level"); assertTrue(regions[0].clip!!.levels.isEmpty())
    }

    @Test fun groovesAreKeptAndGiven() {
        song(); app.runOnUiThread { vm.changeNotes(ids = setOf(notes[1].id)) { it.copy(start = 1.06, velocity = 0.4f) } }
        ask(RegionDialog.TakeFeel); picture("feel-take-$name", dialog); press("Keep"); wait { vm.feels.isNotEmpty() }; assertEquals("Grand Piano", vm.feels[0].name); assertEquals(0.06, vm.feels[0].steps[4]!!.late, 1e-9)
        app.runOnUiThread { vm.selectRegion(vm.project.tracks[0].regions[1].id) }; ask(RegionDialog.GiveFeel); slide("Velocity", 1f); picture("feel-give-$name", dialog); press("Apply"); wait { notes[1].start > 1.0 }
        assertEquals(1.06, notes[1].start, 1e-9); assertEquals(0.4f, notes[1].velocity, 1e-6f)
        ask(RegionDialog.GiveFeel); tap("Forget “Grand Piano”"); assertTrue(vm.feels.isEmpty()); press("Cancel")
        record(); ask(RegionDialog.GiveFeel); tap("Swing 1/8, 66%"); press("Apply"); wait { regions[0].clip!!.flex != null }; assertEquals(7.16 , regions[0].clip!!.flex!!.beat(3.5), 0.2)
    }
}
class SongAndNotesViewsTest : SongAndNotesViews("wide")
@Config(qualifiers = "w384dp-h832dp-xhdpi")
class FoldedSongAndNotesViewsTest : SongAndNotesViews("folded")
