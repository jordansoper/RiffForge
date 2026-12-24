package com.riffforge

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import com.riffforge.model.*
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.annotation.Config

/** Two fingers on the track list. */
abstract class PinchTests(private val name: String) : AppTest() {
    private fun fresh(tracks: Int = 3) {
        app.runOnUiThread {
            vm.addingTrack = false; vm.resizeTracks(68.dp)
            vm.edit { (1..tracks).fold(Project(name = "Test")) { p, _ -> p.addTrack(Instrument.Lead) }.let { p -> p.addNote(p.tracks[0].id, Note(0, 0.0, 4.0, 60, 0.5f)) } }
        }
        settle()
    }
    private val list get() = app.onNodeWithContentDescription("Track list.", substring = true)
    private val tall get() = list.getUnclippedBoundsInRoot().let { (it.bottom - it.top).value }
    private val high get() = vm.lineHeight.value
    /** In dp from the top left of the list; the fingers start [from] and move [by] apart in all, a little at a time. */
    private fun pinch(at: Offset, from: Offset, by: Offset) {
        list.performTouchInput {
            val d = 1.dp.toPx(); down(0, (at - from / 2f) * d); down(1, (at + from / 2f) * d)
            repeat(10) { updatePointerBy(0, by * d / -20f); updatePointerBy(1, by * d / 20f); move() }
            up(0); up(1)
        }
        settle()
    }
    /** Where the first region ends on screen shows the zoom: a tap there selects it, or not. */
    private fun regionAt(x: Float): Boolean { Thread.sleep(400) /* or it is a double tap */; app.runOnUiThread { vm.selectRegion(null) }; settle(); list.performTouchInput { click(Offset(x.dp.toPx(), 30.dp.toPx())) }; settle(); return vm.regionId != null }
    private val headers = if (name == "folded") 148f else 200f

    @Test fun upAndDownForHeightAnywhere() {
        fresh(1)
        pinch(Offset(headers + 60, 160f), Offset(10f, 80f), Offset(6f, 80f)); assertTrue("below the tracks: $high, list $tall", high in 100f..136f); picture("pinch-tall-$name")
        assertTrue("no zoom", regionAt(headers + 80) && !regionAt(headers + 95))
        val was = high; pinch(Offset(60f, 100f), Offset(0f, 160f), Offset(0f, -80f)); assertTrue("on the headers", high < was * 0.7f)
        repeat(2) { pinch(Offset(headers + 40, 110f), Offset(0f, 200f), Offset(0f, -190f)) }; assertEquals(40f, high, 0f); picture("pinch-short-$name")
        tap("Mute ${vm.project.tracks[0].name}"); assertTrue(vm.project.tracks[0].muted)
        app.runOnUiThread { vm.automating = true }; settle(); assertEquals("automation needs room", 68f, high, 0f)
    }

    @Test fun sidewaysForZoomAnywhere() {
        fresh()
        assertFalse(regionAt(headers + 120))
        pinch(Offset(headers + 20, tall - 20), Offset(80f, 10f), Offset(80f, 6f))
        assertTrue(regionAt(headers + 120)); assertEquals("the height stays", 68f, high, 0f); picture("pinch-zoomed-$name")
        pinch(Offset(headers, 30f), Offset(160f, 0f), Offset(-100f, 0f)); assertFalse("a finger on a header, the other on a region", regionAt(headers + 120))
        assertEquals("and the region was not dragged", 0.0, vm.project.tracks[0].regions[0].start, 0.0); assertTrue(app.onAllNodes(isPopup()).fetchSemanticsNodes().isEmpty())
    }

    @Test fun aLongListKeepsItsPlace() {
        fresh(14)
        list.performTouchInput { swipeUp(startY = height * 0.95f, endY = height * 0.05f) }; settle()
        fun top(i: Int) = app.onNodeWithContentDescription("${vm.project.tracks[i].name} track").getUnclippedBoundsInRoot().top.value - list.getUnclippedBoundsInRoot().top.value
        val before = (150f - top(0)) / 68f; assertTrue("$before", before > 3)
        pinch(Offset(headers + 60, 150f), Offset(0f, 80f), Offset(0f, 60f))
        assertEquals("the same track between the fingers", before, (150f - top(0)) / high, 0.15f)
    }

    @Test fun aSecondFingerStopsADrag() {
        fresh()
        list.performTouchInput {
            val d = 1.dp.toPx(); down(0, Offset((headers + 20) * d, 40 * d)); repeat(4) { moveBy(0, Offset(12 * d, 0f)) }
            down(1, Offset((headers + 100) * d, 200 * d)); moveBy(0, Offset(4 * d, 0f)); up(0); up(1)
        }; settle()
        assertEquals(0.0, vm.project.tracks[0].regions[0].start, 0.0)
        list.performTouchInput { val d = 1.dp.toPx(); down(Offset((headers + 20) * d, 40 * d)); repeat(8) { moveBy(Offset(12 * d, 0f)) }; up() }; settle()
        assertTrue("one finger still drags", vm.project.tracks[0].regions[0].start > 0)
    }
}

class PinchTest : PinchTests("wide")
@Config(qualifiers = "w384dp-h832dp-xhdpi")
class FoldedPinchTest : PinchTests("folded")
