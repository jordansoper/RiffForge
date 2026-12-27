package com.riffforge

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import com.riffforge.model.*
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** The options of one region and of several. */
abstract class RegionMenuTests(private val name: String) : AppTest() {
    private fun fresh() {
        app.runOnUiThread {
            vm.addingTrack = false
            vm.edit { Project(name = "Test").addTrack(Instrument.Lead).addTrack(Instrument.Piano).let { p -> p.addNote(p.tracks[0].id, Note(0, 0.0, 2.0, 60, 0.5f)).addNote(p.tracks[1].id, Note(0, 0.1, 2.0, 64, 0.5f)).let { q -> q.addNote(q.tracks[1].id, Note(0, 4.0, 1.0, 67, 0.5f), q.tracks[1].regions[0].id) } } }
        }
        settle()
    }
    private val lanes get() = app.onAllNodes(hasContentDescription("Arrangement.", substring = true))[0]
    private fun at(track: Int, x: Float = 40f) = Offset(x, (track * 68 + 40) * app.density.density)
    private fun hold(track: Int) { lanes.performTouchInput { longClick(at(track)) }; settle() }
    private fun touch(track: Int) { lanes.performTouchInput { click(at(track)) }; settle() }
    private fun first(track: Int = 0) = vm.project.tracks[track].regions[0]
    private fun menu(vararg taps: String) { hold(0); taps.forEach { tap(it) } }

    @Test fun mutedNamedAndColoured() {
        fresh()
        menu("Mute"); assertTrue(first().muted); hold(0); tap("Unmute"); assertFalse(first().muted)
        menu("Colour…"); picture("region-colour-$name", app.onNode(isDialog())); tap("Teal"); assertEquals(5, first().color)
        app.runOnUiThread { vm.nameRegions("Verse riff"); vm.muteRegions(false) }; settle(); assertEquals("Verse riff", first().name); picture("region-named-$name")
        app.runOnUiThread { vm.nameRegions(vm.project.tracks[0].name) }; settle(); assertNull(first().name)
        menu("Colour…", "Same as the track"); assertNull(first().color)
    }

    @Test fun notesOfAWholeRegion() {
        fresh()
        hold(1); assertTrue("Transpose…" in menuRows().first); tap("Notes, speed and reverse  ›"); assertTrue(menuRows().second)
        tap("Quantize…"); tap("Quantize to 1/8"); picture("region-quantize-$name", app.onNode(isDialog())); press("Quantize"); assertEquals(0.0, first(1).notes[0].start, 0.0)
        hold(1); tap("Notes, speed and reverse  ›"); tap("Velocity…"); app.onNodeWithContentDescription("Velocity").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(200f) }; settle(); press("Apply"); assertEquals(1f, first(1).notes[0].velocity)
        hold(1); tap("Notes, speed and reverse  ›"); tap("Half speed"); assertEquals(8.0, first(1).notes[1].start, 0.0)
        hold(1); tap("Notes, speed and reverse  ›"); tap("Double speed"); assertEquals(4.0, first(1).notes[1].start, 0.0)
        val length = first(1).length
        hold(1); tap("Notes, speed and reverse  ›"); tap("Reverse"); assertEquals(length - 5, first(1).notes[0].start, 1e-9)
        hold(1); tap("Notes, speed and reverse  ›"); tap("‹ Back"); tap("Repeat, join and cycle  ›"); assertTrue(menuRows().second); tap("Set cycle to region"); assertTrue(vm.project.loopOn); assertEquals(length, vm.project.loopEnd, 0.0)
    }

    @Test fun severalAtOnce() {
        fresh()
        menu("Select more regions"); touch(1)
        assertEquals(2, vm.chosen.size); picture("region-pick-$name")
        lanes.performTouchInput { down(at(1)); moveBy(Offset(60f, 0f)); moveBy(Offset(120f, 0f)); up() }; settle()
        val moved = first(0).start; assertTrue(moved > 0); assertEquals(moved, first(1).start, 0.0); assertEquals("still both", 2, vm.chosen.size)
        tap("Undo"); assertEquals(0.0, first(1).start, 0.0)
        tap("Options for the selected regions"); assertTrue("Transpose…" in menuRows().first); tap("Mute"); assertTrue(first(0).muted && first(1).muted)
        tap("Undo"); assertFalse(first(0).muted || first(1).muted)
        touch(0); assertEquals(listOf(first(1).id), vm.chosen); touch(0)
        if (name == "wide") tap("Copy the selected regions") else { tap("Options for the selected regions"); tap("Copy") }
        app.runOnUiThread { vm.pasteRegion(vm.project.tracks[0], 16.0) }; settle()
        assertEquals(listOf(2, 2), vm.project.tracks.map { it.regions.size }); assertEquals("what was pasted", vm.project.tracks.map { it.regions.maxBy { r -> r.start }.id }.toSet(), vm.picked)
        app.runOnUiThread { vm.startPicking() }; settle(); tap("Select all regions"); assertEquals(4, vm.chosen.size)
        tap("Options for the selected regions"); tap("Delete regions"); assertTrue(vm.project.tracks.all { it.regions.isEmpty() }); assertEquals(emptySet<Long>(), vm.picked)
        tap("Undo deleting 4 regions"); assertEquals(4, vm.project.tracks.sumOf { it.regions.size })
    }

    @Test fun pointerDrawsABox() {
        fresh(); tap("Select regions"); assertEquals(emptySet<Long>(), vm.picked)
        app.onNodeWithContentDescription("Redo").getUnclippedBoundsInRoot().let { r -> val pen = app.onNodeWithContentDescription("Select regions").getUnclippedBoundsInRoot(); assertEquals("nothing is squeezed out of the bar", 40f, (r.right - r.left).value, 0.5f); assertTrue(pen.right <= app.onNodeWithContentDescription("Metronome").getUnclippedBoundsInRoot().left) }
        val d = app.density.density
        fun box(from: Offset, to: Offset) { lanes.performTouchInput { down(from * d); repeat(8) { moveBy((to - from) * d / 8f) }; up() }; settle() }
        // From below the tracks, up and to the left, over both.
        lanes.performTouchInput { down(Offset(150f, 160f) * d); moveBy(Offset(-40f, -30f) * d); moveBy(Offset(-60f, -100f) * d) }; app.mainClock.advanceTimeByFrame(); picture("region-box-$name"); lanes.performTouchInput { up() }; settle()
        assertEquals(setOf(first(0).id, first(1).id), vm.picked)
        if (name == "wide") tap("Repeat the selected regions") else { tap("Options for the selected regions"); tap("Repeat…") }; tap("Repeat 3 times"); press("Repeat"); assertEquals(listOf(4, 4), vm.project.tracks.map { it.regions.size }); tap("Undo")
        lanes.performTouchInput { click(Offset(150f, 160f) * d) }; settle(); assertEquals("a tap beside them lets go", emptySet<Long>(), vm.picked)
        box(Offset(130f, 60f), Offset(30f, 20f)); assertEquals(setOf(first(0).id), vm.picked); box(Offset(150f, 160f), Offset(60f, 100f)); assertEquals("a second box adds", 2, vm.picked!!.size)
        if (name == "wide") { tap("Delete the selected regions"); assertTrue(vm.project.tracks.all { it.regions.isEmpty() }); tap("Undo") }
        tap("Select regions"); assertNull(vm.picked)
        app.runOnUiThread { vm.automating = true; vm.showGrid(true) }; settle(); tap("Select regions"); assertFalse(vm.automating || vm.gridShown); lanes.assertExists()
    }

    @Test fun cutAndMerged() {
        fresh(); val d = app.density.density
        if (name == "wide") tap("Scissors") else menu("Scissors…")
        assertTrue(vm.scissors); val length = first().length
        // Aimed by sliding, and cut where it is let go.
        lanes.performTouchInput { down(at(0, 20f)); moveBy(Offset(12f, 0f) * d); moveBy(Offset(14f, 0f) * d) }; app.mainClock.advanceTimeByFrame(); picture("region-scissors-$name")
        assertEquals("not yet", 1, vm.project.tracks[0].regions.size); lanes.performTouchInput { up() }; settle()
        assertEquals(listOf(0.0, 2.0), vm.project.tracks[0].regions.map { it.start }.sorted()); tap("Undo"); assertEquals(length, first().length, 0.0)
        tap("Cut into equal parts"); lanes.performTouchInput { click(at(0, 44f)) }; settle(); assertEquals(4, vm.project.tracks[0].regions.size)
        lanes.performTouchInput { click(at(0, 200f)) }; settle(); assertEquals("beside them nothing happens", 4, vm.project.tracks[0].regions.size)
        tap("Put the scissors away"); assertFalse(vm.scissors || vm.cutEqually)
        // All of them on both tracks: one is left on each that had several.
        app.runOnUiThread { vm.startPicking(); vm.pickAll() }; settle(); assertTrue(vm.canMerge)
        if (name == "wide") tap("Merge the selected regions") else { tap("Options for the selected regions"); tap("Merge regions") }
        assertEquals(listOf(1, 1), vm.project.tracks.map { it.regions.size }); assertEquals(length, first().length, 0.0); assertEquals(2, vm.picked!!.size); picture("region-merged-$name")
        SilentEngine.position = 2.0; app.runOnUiThread { vm.seek(2.0) }; settle(); app.runOnUiThread { vm.splitRegion() }; settle()
        assertEquals("both at the playhead", listOf(2, 2), vm.project.tracks.map { it.regions.size }); assertEquals(4, vm.picked!!.size)
        app.runOnUiThread { vm.stopPicking(); vm.selectRegion(first().id); vm.mergeRegions() }; settle(); assertEquals("one takes in the next", listOf(1, 2), vm.project.tracks.map { it.regions.size })
    }

    @Test fun recordingsAreMixedIntoOne() {
        fresh()
        app.runOnUiThread { vm.edit { p -> p.addTrack(Instrument.Audio).let { q -> q.addClip(q.tracks[2].id, AudioClip("A.wav"), 0.0, 1.0).addClip(q.tracks[2].id, AudioClip("B.wav"), 4.0, 1.0) } }; vm.startPicking(); vm.pickThese(vm.project.tracks[2].regions.map { it.id }.toSet()); vm.mergeRegions() }
        waitFor { vm.export == null && vm.project.tracks[2].regions.size == 1 }
        assertEquals("Audio merged.wav", first(2).clip!!.file); assertEquals(6.0, first(2).length, 1e-6); assertEquals(setOf(first(2).id), vm.picked)
        tap("Undo"); assertEquals(listOf("A.wav", "B.wav"), vm.project.tracks[2].regions.map { it.clip!!.file })
    }

    @Test fun bouncedToATrackBelow() {
        fresh()
        menu("Bounce and export  ›", "Bounce in place…"); picture("region-bounce-$name", app.onNode(isDialog())); press("Bounce")
        waitFor { vm.export == null && vm.project.tracks.size == 3 }
        val new = vm.project.tracks[1]
        assertEquals(Instrument.Audio, new.instrument); assertTrue(first().muted); assertEquals(new.id, vm.trackId); assertEquals("${vm.project.tracks[0].name} bounce", new.name)
        assertEquals("three seconds less the half that is silence", 5.0, new.regions[0].length, 1e-6); picture("region-bounced-$name")
        tap("Undo"); assertEquals(2, vm.project.tracks.size); assertFalse(first().muted)
        menu("Bounce and export  ›", "Export…"); tap("Export as MIDI"); picture("region-export-$name", app.onNode(isDialog())); tap("Cancel")
    }
    private fun waitFor(done: () -> Boolean) { repeat(100) { if (done()) return; Thread.sleep(30); ShadowLooper.idleMainLooper(); settle() }; fail("not in time: ${vm.message}") }

    @Test fun reversedRecording() {
        fresh()
        val dir = java.io.File(app.activity.filesDir, "audio").apply { mkdirs() }
        com.riffforge.storage.WavFile(java.io.File(dir, "Hit.wav")).use { it.write(listOf(FloatArray(48000) { i -> i / 48000f })) }
        app.runOnUiThread { vm.edit { p -> p.addTrack(Instrument.Audio).let { q -> q.addClip(q.tracks[2].id, AudioClip("Hit.wav", 0.25), 0.0, 0.5) } }; vm.selectRegion(vm.project.tracks[2].regions[0].id); vm.reverseRegions() }
        waitFor { first(2).clip!!.file != "Hit.wav" }
        assertEquals("Hit reversed.wav", first(2).clip!!.file); assertEquals(0.25, first(2).clip!!.offset, 1e-6)
    }
}

class RegionMenuTest : RegionMenuTests("wide")
@Config(qualifiers = "w384dp-h832dp-xhdpi")
class FoldedRegionMenuTest : RegionMenuTests("folded")
@Config(qualifiers = "w620dp-h900dp-xhdpi")
class MediumBarsTest : AppTest() {
    @Test fun nothingIsSqueezed() {
        press("Cancel"); app.runOnUiThread { vm.edit { it.addTrack(Instrument.Piano).let { p -> p.addRegion(p.tracks[0].id, 0.0, 4.0) } }; vm.startPicking(); vm.pickAll() }; settle(); picture("region-pick-medium")
        for (b in listOf("Merge the selected regions", "Stop selecting regions", "Redo")) app.onNodeWithContentDescription(b).assertIsDisplayed().getUnclippedBoundsInRoot().let { assertTrue(b, (it.right - it.left).value >= 38f) }
    }
}
