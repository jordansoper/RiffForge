package com.riffforge

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import com.riffforge.audio.AudioController
import com.riffforge.model.*
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin

class FlexEditorTest : AppTest() {
    private val region get() = vm.project.tracks[0].regions.first()
    private val flex get() = region.clip!!.flex!!

    /** Files load and are listened to in the background. */
    private fun wait(until: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!until()) { check(System.currentTimeMillis() < end) { "Nothing happened." }; Thread.sleep(10); ShadowLooper.idleMainLooper(); settle() }
        settle()
    }

    /** Four seconds, or eight beats: a note sung every beat, each a little flat and late, with vibrato. */
    private fun sing() {
        val tune = listOf(60, 62, 64, 65, 67, 65, 64, 60)
        SilentEngine.hits = DoubleArray(8) { it * 0.5 + 0.04 }
        SilentEngine.pitch = FloatArray(802) { i -> val k = i / 2; val on = k % 50 in 4..43; if (!on || k >= 400) 0f else if (i % 2 == 1) 0.3f else (440 * 2.0.pow((tune[k / 50] - 0.3 + 0.25 * sin(2 * PI * 5.5 * k / 100) - 69) / 12)).toFloat() }
        SilentEngine.wave = FloatArray(401) { i -> if (i == 0) 4f else ((i - 1) % 50 - 4).let { if (it < 0) 0.02f else exp(-it / 25f) * (0.6f + 0.3f * sin(it * 1.7f)) } }
        tap("Audio"); press("Create")
        File(vm.audio.dir.apply { mkdirs() }, "sung.wav").writeBytes(ByteArray(64))
        vm.edit { p -> p.addClip(p.tracks[0].id, AudioClip("sung.wav"), 0.0, 4.0) }
        vm.selectRegion(region.id); settle()
        wait { "sung.wav" in AudioController.waveforms.value }
    }

    private fun flexes(size: String) {
        sing()
        if (size == "folded") tap("Editor")
        app.onNodeWithText("Turn Flex on", substring = true).assertExists()
        tap("Flex mode"); press("Slicing")
        assertEquals(FlexMode.Slicing, flex.mode); assertTrue("nothing has moved", SilentEngine.flexed.isEmpty())
        wait { app.onAllNodesWithText("Tap the wave", substring = true).fetchSemanticsNodes().isNotEmpty() }
        val beat = { b: Double -> b.toFloat() * 92 }
        val timing = app.onNodeWithContentDescription("Audio timing", substring = true)
        // A tap near the third hit, on beat 2.08, takes hold of the hit itself.
        timing.performTouchInput { click(Offset(beat(2.13).dp.toPx(), centerY)) }; settle()
        assertEquals(1.04, flex.markers[1].at, 1e-9); assertEquals(3, flex.markers.size)
        timing.performTouchInput { down(Offset(beat(2.08).dp.toPx(), centerY)); moveBy(Offset(30.dp.toPx(), 0f)); moveBy(Offset(16.dp.toPx(), 0f)); up() }; settle()
        assertEquals("a half beat on, on the grid", 2.5, flex.markers[1].beat, 1e-9)
        wait { SilentEngine.flexed.isNotEmpty() }
        assertEquals(region.pieces(vm.project.tempo).single().plan!!.name, SilentEngine.flexed.last())
        picture("$size-flex-time")
        tap("Delete Flex marker"); assertEquals(2, flex.markers.size)
        tap("Quantize audio"); picture("$size-flex-quantize", app.onNode(isDialog())); press("Apply")
        assertEquals(4.0, flex.beat(2.04), 1e-6)

        tap("Flex mode"); press("Flex Pitch")
        wait { flex.notes.isNotEmpty() }
        assertEquals(8, flex.notes.size); assertEquals(59.7f, flex.notes[0].centre, 0.1f)
        val lane = app.onNodeWithContentDescription("Notes of the recording", substring = true)
        val first = Offset(beat(0.4), 0f)
        // The notes are centred on their middle one, a row for each semitone of 22 dp.
        val middle = flex.notes.map { it.to }.sorted()[4]
        val y = { n: PitchNote -> (middle - n.to) * 22 }
        lane.performTouchInput { click(Offset(first.x.dp.toPx(), centerY + y(flex.notes[0]).dp.toPx())) }; settle()
        picture("$size-flex-pitch")
        app.onNodeWithContentDescription("Vibrato, 100%").assertExists()
        lane.performTouchInput { down(Offset(first.x.dp.toPx(), centerY + y(flex.notes[0]).dp.toPx())); moveBy(Offset(0f, -20.dp.toPx())); moveBy(Offset(0f, -20.dp.toPx())); up() }; settle()
        assertEquals("two up, and in tune", 62f, flex.notes[0].to, 0f)
        tap("Back to how it was performed"); assertFalse(flex.notes[0].edited)
        vm.edit { p -> p.changePitch(region.id, setOf(0)) { it.copy(vibrato = 0f) } }
        lane.performTouchInput { click(Offset(first.x.dp.toPx(), centerY + y(flex.notes[0]).dp.toPx())) }; settle()
        tap("Tune notes"); press("Apply"); assertEquals(listOf(60f, 62f, 64f, 65f, 67f, 65f, 64f, 60f), flex.notes.map { it.to })
        picture("$size-flex-tuned")
        tap("Edit audio"); press("Create MIDI track from notes")
        assertEquals(listOf(60, 62, 64, 65, 67, 65, 64, 60), vm.project.tracks[1].regions[0].notes.map { it.pitch })
        vm.undo(); vm.selectRegion(region.id); settle()
        tap("Show the input"); app.onNodeWithContentDescription("Show the region").assertExists(); tap("Show the region")
        tap("Flex mode"); press("Off"); assertNull(region.clip!!.flex); assertEquals(8.0, region.length, 1e-9); assertEquals(0.0, region.clip!!.offset, 1e-9)
    }

    @Test fun `unfolded, a recording is retimed and retuned`() = flexes("unfolded")
    @Test @Config(qualifiers = "w384dp-h832dp-xhdpi") fun `folded, a recording is retimed and retuned`() = flexes("folded")
}
