package com.riffforge

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import com.riffforge.model.*
import com.riffforge.ui.*
import org.junit.Assert.*
import org.junit.Test

/** What is said about a control while a finger is held on it, and that every knob has something to say. */
class TipsTest : AppTest() {
    private fun guitar() { press("Create") }
    private fun shown() = app.onAllNodesWithTag("tip").fetchSemanticsNodes().map { n -> n.config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString("") { it.text } }
    private fun held(node: SemanticsNodeInteraction, ms: Long = 700) { node.performTouchInput { down(center) }; app.mainClock.advanceTimeBy(ms) }

    @Test fun `holding a button says what it does and does not press it`() {
        guitar(); val cycle = app.onNodeWithContentDescription("Cycle"); val was = vm.project.loopOn
        held(cycle); assertEquals(listOf("Loop part of the song"), shown())
        cycle.performTouchInput { up() }; settle(); assertEquals(1, shown().size); assertEquals(was, vm.project.loopOn)
        app.mainClock.advanceTimeBy(1500); assertEquals(emptyList<String>(), shown())
        // A tap is a tap, and says nothing.
        cycle.performClick(); settle(); assertEquals(!was, vm.project.loopOn); assertEquals(emptyList<String>(), shown())
        // It can also speak for what cannot be pressed now.
        app.runOnUiThread { while (vm.canUndo) vm.undo() }; settle()
        held(app.onNodeWithContentDescription("Undo")); assertEquals(listOf("Undo the last change"), shown())
    }

    @Test fun `what already opens something when held still does`() {
        guitar()
        held(app.onNodeWithContentDescription("Metronome")); assertEquals(emptyList<String>(), shown())
        app.onNodeWithContentDescription("Metronome").performTouchInput { up() }; settle(); app.onNode(isDialog()).assertExists()
        app.onNode(hasText("Close")).performClick(); settle()
        app.onNodeWithContentDescription("${vm.track!!.name} track").performTouchInput { down(Offset(60f, 24f)) }; settle();  assertEquals(emptyList<String>(), shown()); app.onNodeWithText("Tuning and strings…").assertExists()
    }

    @Test fun `a knob speaks when held and still turns`() {
        guitar(); press("Mixer")
        val pan = app.onAllNodes(hasText("Pan"))[0]
        held(pan); assertEquals(listOf("Left or right"), shown())
        pan.performTouchInput { repeat(6) { moveBy(Offset(0f, -20f)) }; up() }; settle()
        assertEquals(emptyList<String>(), shown()); assertTrue(vm.track!!.pan > 0f)
    }

    @Test fun `every setting has a tip`() {
        val none = EffectType.entries.filter { it.kind != EffectKind.Hosted }.flatMap { t -> t.params.indices.filter { knobTip(t, it) == null }.map { "${t.label}/${t.params[it].name}" } } +
            SynthSections.flatMap { s -> s.params.filter { knobTip(it.spec.name, s.name) == null }.map { "${s.name}/${it.spec.name}" } } +
            DrumParam.entries.filter { knobTip(it.spec.name, "Drums") == null }.map { "Drums/${it.spec.name}" }
        assertEquals(emptyList<String>(), none)
        assertEquals("Louder or quieter around 1 kHz", knobTip(EffectType.GraphicEq, EffectType.GraphicEq.params.indexOfFirst { it.name.startsWith("1") && it.name.endsWith("k") && it.name != "16k" }))
        assertNull(tipFor("Dark", "Dark")); assertEquals("What notes snap to", tipFor("Snap 1/16", "1/16"))
    }

    @Test fun `a tip goes above a finger and below a mouse and stays in the window`() {
        fun at(x: Int, y: Int, byFinger: Boolean) = androidx.compose.ui.unit.IntRect(x, y, x + 40, y + 40).let { TipPlace(it, byFinger, 8).calculatePosition(it, androidx.compose.ui.unit.IntSize(1000, 800), androidx.compose.ui.unit.LayoutDirection.Ltr, androidx.compose.ui.unit.IntSize(200, 30)) }.let { it.x to it.y }
        assertEquals(420 to 362, at(500, 400, true)); assertEquals(420 to 444, at(500, 400, false))
        assertEquals(0 to 44, at(0, 0, true)); assertEquals(800 to 722, at(960, 760, false))
    }

    // --- Tuning a track that is there ---------------------------------------------------------------

    private fun retuned(frets: Boolean, look: Boolean = false): Track {
        guitar(); val id = vm.trackId!!
        app.runOnUiThread { vm.edit { p -> p.enterFret(id, null, 0, 3, 0.0, 1.0).enterFret(id, null, 5, 2, 1.0, 1.0) } }; settle()
        app.onNodeWithContentDescription("${vm.track!!.name} track").performTouchInput { longClick(Offset(60f, 24f)) }; settle()
        tap("Tuning and strings…"); app.onNodeWithText("Standard E").assertExists()
        tap("7 strings"); repeat(2) { tap("Tune all strings down a semitone") }
        if (look) picture("tuning-later", app.onAllNodes(isDialog()).onLast())
        press("Use tuning"); if (look) picture("tuning-ask", app.onAllNodes(isDialog()).onLast())
        app.onNodeWithText("It sounds 2 semitones lower", substring = true).assertExists()
        press(if (frets) "Transpose" else "Keep the notes")
        app.onNode(isDialog()).assertDoesNotExist()
        return vm.project.track(id)!!
    }
    @Test fun `strings are added to a track and its frets kept`() {
        val t = retuned(true, true); val notes = t.regions[0].notes
        assertEquals(listOf(33, 38, 43, 48, 53, 57, 62), t.strings); assertEquals(listOf(41, 64), notes.map { it.pitch }); assertEquals(listOf(1, 6), notes.map { it.string })
        app.runOnUiThread { vm.undo() }; assertEquals(6, vm.track!!.strings.size); assertEquals(listOf(43, 66), vm.track!!.regions[0].notes.map { it.pitch })
    }
    @Test fun `strings are added to a track and its notes kept`() = assertEquals(listOf(43, 66), retuned(false).regions[0].notes.map { it.pitch })

    @Test fun `strings are found again wherever others are added or removed`() {
        val std = GuitarTunings.first { it.name == StandardTuning }.strings; val bass = listOf(28, 33, 38, 43)
        assertEquals(1, stringShift(std, listOf(35) + std)); assertEquals(0, stringShift(std, std + 69)); assertEquals(-1, stringShift(listOf(35) + std, std)); assertEquals(0, stringShift(std + 69, std))
        assertEquals(1, stringShift(bass, bass.withStrings(5, true))); assertEquals(listOf(23, 28, 33, 38, 43, 48), bass.withStrings(6, true)); assertEquals(bass, bass.withStrings(6, true).withStrings(4, true))
        assertEquals(2, stringShift(std, std.withStrings(8, false).map { it - 3 })); assertEquals(-3, tuningShift(std, std.withStrings(8, false).map { it - 3 })); assertNull(tuningShift(std, listOf(38) + std.drop(1)))
        // The open string that was taken away has nowhere to go.
        val id: Long; val p = Project().addTrack(Instrument.Guitar).let { p -> p.updateTrack(p.tracks[0].id) { it.copy(customTuning = Tuning("7", std.withStrings(7, false))) } }.also { id = it.tracks[0].id }.let { it.enterFret(id, null, 0, 0, 0.0, 1.0) }
        val six = Tuning(StandardTuning, std)
        assertEquals(1, p.lostBy(id, six, true)); assertEquals(1, p.lostBy(id, six, false)); assertEquals(35, p.retune(id, six, true).tracks[0].regions[0].notes[0].pitch)
        assertEquals(0, p.lostBy(id, Tuning("Up", std.withStrings(7, false).map { it + 1 }), true)); assertEquals(1, p.lostBy(id, Tuning("Up", std.withStrings(7, false).map { it + 1 }), false))
    }
}
