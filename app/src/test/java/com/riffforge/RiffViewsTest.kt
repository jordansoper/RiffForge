package com.riffforge

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import com.riffforge.model.*
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.annotation.Config
import java.io.File
import kotlin.math.abs
import kotlin.math.exp

/** Drums for a riff, from the menu of its region to the settings of the drummer. */
class RiffViewsTest : AppTest() {
    private val kit get() = vm.project.tracks.first { it.instrument.isKit }.regions.first()
    private fun wait(done: () -> Boolean) { repeat(200) { if (done()) return; Thread.sleep(10); settle() }; assertTrue(done()) }
    private fun show(what: String) {
        // Taller than what is shown when folded.
        val pane = app.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollBy) and hasAnyDescendant(hasText(what)) and SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange))
        pane.onLast().performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 380f) }; settle()
    }
    private fun kicks() = kit.notes.filter { it.pitch == 36 }.map { it.start }

    private fun follow(size: String) {
        // Four seconds, or eight beats, struck off the beat.
        val hits = doubleArrayOf(0.0, 0.375, 0.75, 1.5, 2.0, 2.375, 2.75, 3.5)
        SilentEngine.hits = hits
        SilentEngine.pitch = FloatArray(802) { i -> val s = i / 2 / 100.0; if (i % 2 == 0) 0f else exp(-(s - hits.last { it <= s }) * 6).toFloat() * 0.8f }
        SilentEngine.wave = FloatArray(401) { i -> if (i == 0) 4f else 0.5f }
        app.runOnUiThread { vm.addingTrack = false; vm.edit { Project(name = "Test").addTrack(Instrument.Audio) } }
        File(vm.audio.dir.apply { mkdirs() }, "riff.wav").writeBytes(ByteArray(64))
        app.runOnUiThread { vm.edit { p -> p.addClip(p.tracks[0].id, AudioClip("riff.wav"), 0.0, 4.0) }; vm.selectTrack(vm.project.tracks[0].id); vm.selectRegion(vm.project.tracks[0].regions[0].id) }; settle()

        app.onAllNodes(hasContentDescription("Region actions"))[0].performSemanticsAction(SemanticsActions.OnClick); settle()
        assertTrue(menuRows().first.any { it == "Add drums that follow it" }); tap("Add drums that follow it")
        assertEquals(2, vm.project.tracks.size); assertEquals(kit.id, vm.region!!.id)
        wait { kit.session!!.heard.isNotEmpty() }
        hits.forEach { h -> assertTrue("$h in ${kicks()}", kicks().any { abs(it - h * 2) < 0.03 }) }
        // One step to undo, and the drums know the riff again when they come back.
        app.runOnUiThread { vm.undo() }; settle(); assertEquals(1, vm.project.tracks.size)
        app.runOnUiThread { vm.redo() }; settle(); assertTrue(kit.session!!.heard.isNotEmpty()); assertEquals(8, kicks().size)

        app.runOnUiThread { vm.selectTrack(vm.project.tracks[1].id); vm.selectRegion(kit.id) }; settle()
        app.onNode(hasText("Editor") or hasContentDescription("Editor page")).performClick(); settle()
        tap("Half-time backbeat"); assertEquals(Backbeat.HalfTime, kit.session!!.backbeat)
        tap("1/4 on cymbals"); assertEquals(Pulse.Quarter, kit.session!!.pulse)
        app.onNode(hasText("Kick lock")).assertExists(); app.onNode(hasText("Humanize")).assertExists()
        if (size == "folded") show("Kick lock"); picture("riff-drummer-$size")
        val was = kit.notes; tap("New take"); assertNotEquals(was, kit.notes)
    }
    @Test fun `unfolded, drums follow a recording`() = follow("unfolded")
    @Test @Config(qualifiers = "w384dp-h832dp-xhdpi") fun `folded, drums follow a recording`() = follow("folded")
}
