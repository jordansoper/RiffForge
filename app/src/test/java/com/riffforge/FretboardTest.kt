package com.riffforge

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import com.riffforge.model.*
import com.riffforge.ui.Pane
import org.junit.Assert.*
import org.junit.Test

class FretboardTest : AppTest() {
    private val track get() = vm.track!!
    private val neck get() = app.onNodeWithContentDescription("Fretboard")
    private val open get() = track.strings[0]
    private val struck get() = SilentEngine.struck.toList()
    private fun guitar() {
        vm.edit { Project().addTrack(Instrument.Guitar, "Guitar") }; vm.selectTrack(vm.project.tracks[0].id); vm.pane = Pane.Play; vm.tracksShown = false; settle()
        forgetNotes()
    }
    private fun forgetNotes() { SilentEngine.struck.clear(); SilentEngine.how.clear() }
    private fun TouchInjectionScope.at(string: Int, fret: Int, wobble: Float = 0f): Offset {
        val frets = (width / 54.dp.toPx()).toInt().coerceIn(6, 17)
        return Offset(width * (fret + 0.5f) / frets + wobble, height * (track.strings.size - string - 0.5f) / track.strings.size)
    }

    @Test fun `only the highest of two fingers on a string is heard`() {
        guitar()
        neck.performTouchInput { down(0, at(0, 2)); down(1, at(0, 4)) }; settle()
        assertEquals(listOf(open + 2, open + 4), struck)
        // Fingers are never quite still.
        neck.performTouchInput { for (i in 1..20) { updatePointerTo(0, at(0, 2, i % 3f)); updatePointerTo(1, at(0, 4, -i % 3f)); move() } }; settle()
        assertEquals(listOf(open + 2, open + 4), struck)
        // One that lands lower is not heard, until the string is pulled off to it.
        neck.performTouchInput { up(0); down(2, at(0, 3)) }; settle()
        assertEquals(listOf(open + 2, open + 4), struck)
        neck.performTouchInput { up(1) }; settle()
        assertEquals(listOf(open + 2, open + 4, open + 3), struck)
        assertEquals(listOf(Articulation.Open, Articulation.Legato, Articulation.Legato), SilentEngine.how.toList())
        neck.performTouchInput { up(2) }; settle()
        assertEquals(3, struck.size)
    }

    @Test fun `strings sound together and fingers slide`() {
        guitar()
        neck.performTouchInput { down(0, at(0, 2)); down(1, at(1, 2)); updatePointerTo(0, at(0, 3)); move(); up(0); up(1) }; settle()
        assertEquals(listOf(open + 2, track.strings[1] + 2, open + 3), struck)
        assertEquals(Articulation.Slide, SilentEngine.how.last())
    }

    @Test fun `strings ring on after the finger is lifted`() {
        guitar()
        neck.performTouchInput { down(0, at(0, 2)); up(0) }; settle()
        assertEquals(listOf(open + 2), SilentEngine.lifted.toList()); SilentEngine.lifted.clear()
        tap("More techniques"); tap("Let ring")
        neck.performTouchInput { down(0, at(0, 2)); up(0) }; settle(); neck.performTouchInput { down(0, at(1, 2)) }; settle()
        assertTrue(SilentEngine.lifted.isEmpty())
        // Turned off, what rings by itself ends, and what is held goes on until it is lifted.
        app.runOnUiThread { vm.changeExpression { it.copy(letRing = false) } }; settle()
        assertEquals(listOf(open + 2), SilentEngine.lifted.toList())
        neck.performTouchInput { up(0) }; settle()
        assertEquals(listOf(open + 2, track.strings[1] + 2), SilentEngine.lifted.toList())
    }

    /** What is struck while [seconds] go by. */
    private fun during(seconds: Double): List<Int> { forgetNotes(); Thread.sleep((seconds * 1000).toLong()); return struck }

    @Test fun `two fingers trill at the speed that is set`() {
        guitar()
        tap("More techniques"); tap("Trill: None"); tap("Two fingers")
        tap("Trill speed"); picture("trill-speed")
        app.onNodeWithContentDescription("Notes a second").performSemanticsAction(SemanticsActions.SetProgress) { it(20f) }; settle(); tap("Set")
        assertEquals(20f, vm.expression.trillSpeed, 0f)
        // One finger is an ordinary note.
        neck.performTouchInput { down(0, at(0, 2)) }; settle()
        assertEquals(listOf(open + 2), struck); assertTrue(during(0.2).isEmpty())
        neck.performTouchInput { down(1, at(0, 5)) }; settle()
        val fast = during(1.0)
        assertTrue("$fast", fast.size in 15..23)
        assertEquals(setOf(open + 2, open + 5), fast.toSet()); fast.zipWithNext { a, b -> assertNotEquals(a, b) }
        picture("trill")
        // A change of speed is heard while it goes on.
        vm.changeExpression { it.copy(trillSpeed = 5f) }; during(0.2)
        val slow = during(1.0); assertTrue("$slow", slow.size in 3..6)
        // Back to one finger, and then to none.
        neck.performTouchInput { up(1) }; settle()
        assertEquals(open + 2, struck.last()); assertTrue(during(0.4).isEmpty())
        neck.performTouchInput { up(0) }; settle(); assertTrue(during(0.3).isEmpty())
    }

    @Test fun `one finger trills by the frets that are set, and is recorded as one note`() {
        guitar()
        vm.changeExpression { it.copy(trill = 2, trillSpeed = 15f) }
        SilentEngine.playing = true; vm.toggleRecord(); settle()
        neck.performTouchInput { down(0, at(0, 3)) }; settle()
        assertEquals(setOf(open + 3, open + 5), during(0.6).toSet())
        SilentEngine.position = 2.0
        neck.performTouchInput { up(0) }; settle()
        assertTrue(during(0.3).isEmpty())
        val n = vm.project.tracks[0].regions.flatMap { it.notes }.single()
        assertEquals(open + 3, n.pitch); assertEquals(2, n.expression.trill); assertEquals(15f, n.expression.trillSpeed, 0f)
    }
}
