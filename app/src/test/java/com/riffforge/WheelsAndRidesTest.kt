package com.riffforge

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import com.riffforge.model.*
import com.riffforge.ui.Pane
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

private const val Small = "w384dp-h832dp-xhdpi"

class WheelsAndRidesTest : AppTest() {
    private val volume = null to VolumeParam
    private fun ui(f: () -> Unit) { app.runOnUiThread(f); settle() }
    private fun at(beat: Double) { SilentEngine.playing = true; SilentEngine.position = beat; settle() }
    private fun halt() { ui { vm.stop() }; SilentEngine.playing = false; settle() }
    private fun setUp(vararg i: Instrument) = ui {
        vm.addingTrack = false; vm.countIn = false
        vm.edit { p -> i.fold(p) { q, x -> q.addTrack(x) } }
        vm.selectTrack(vm.project.tracks[0].id)
    }
    private fun turn(number: Int, v: Float) = ui { vm.turnWheel(vm.track!!, number, v) }
    private fun List<AutomationPoint>.near(beat: Double, v: Float) = assertEquals("$this at $beat", v, valueAt(beat), 0.02f)

    @Test fun `wheels are recorded with the notes, as one step`() {
        setUp(Instrument.Lead)
        val before = vm.project
        turn(ModWheel, 0.5f)  // up already
        ui { vm.toggleRecord() }
        at(0.5); ui { vm.noteOn(vm.track!!, 60, 0.8f, Articulation.Open) }
        at(1.0); turn(BendWheel, 1f); at(2.0); turn(BendWheel, 0f); turn(ModWheel, 1f)
        at(3.0); ui { vm.noteOff(vm.track!!, 60) }
        halt()
        val r = vm.project.tracks[0].regions.single()
        assertEquals(1, r.notes.size)
        r.wheels.of(BendWheel).run { near(0.5, 0f); near(1.0, 1f); near(1.9, 1f); near(2.0, 0f); near(3.5, 0f) }
        r.wheels.of(ModWheel).run { near(0.2, 0.5f); near(1.9, 0.5f); near(2.5, 1f) }
        ui { vm.undo() }; assertEquals(before, vm.project)
    }

    @Test fun `every pass of the cycle has its own wheels`() {
        setUp(Instrument.Piano)
        ui { vm.toggleMidiTakes(); vm.edit { it.copy(loopOn = true, loopStart = 0.0, loopEnd = 8.0) }; vm.toggleRecord() }
        fun pass(v: Float) {
            at(1.0); ui { vm.noteOn(vm.track!!, 60, 0.8f, Articulation.Open) }; at(2.0); ui { vm.turnWheel(vm.track!!, ModWheel, v) }
            at(6.0); ui { vm.noteOff(vm.track!!, 60) }; at(7.5)
        }
        pass(0.5f); at(0.1); pass(0f); at(0.1); pass(1f); halt()
        val r = vm.project.tracks[0].regions.single()
        assertEquals(3, r.takes.size)
        r.takes[0].wheels.of(ModWheel).run { near(1.0, 0f); near(3.0, 0.5f); near(7.9, 0.5f) }
        r.takes[1].wheels.of(ModWheel).run { near(1.0, 0.5f); near(3.0, 0f) }
        r.takes[2].wheels.of(ModWheel).run { near(1.0, 0f); near(3.0, 1f) }
        r.wheels.of(ModWheel).near(3.0, 1f)
    }

    @Test fun `a pass of wheels alone goes with the notes that are there`() {
        setUp(Instrument.Lead)
        ui { vm.edit { it.addNote(it.tracks[0].id, Note(0, 0.0, 7.0, 60)) }; vm.toggleRecord() }
        at(1.0); turn(BendWheel, -1f); at(3.0); turn(BendWheel, 0f); at(4.0); halt()
        val r = vm.project.tracks[0].regions.single()
        assertFalse(r.isFolder); assertEquals(1, r.notes.size)
        r.wheels.of(BendWheel).run { near(0.9, 0f); near(2.0, -1f); near(3.5, 0f) }
    }

    // --- The Play page and the lane --------------------------------------------------------------------------

    private fun lanes(size: String, small: Boolean) {
        setUp(Instrument.Lead)
        ui { vm.edit { it.addNote(it.tracks[0].id, Note(0, 0.0, 7.0, 60)) }; vm.pane = Pane.Play; vm.selectRegion(vm.project.tracks[0].regions[0].id) }
        if (small) { press("Play"); app.onNodeWithContentDescription("Mod wheel").assertDoesNotExist(); tap("Pitch and mod wheels") }
        app.onNodeWithContentDescription("Mod wheel").performTouchInput { down(center); up() }; settle()
        assertEquals(0.5f, vm.wheels[vm.trackId!! to ModWheel]!!, 0.1f)
        app.onNodeWithContentDescription("Pitch bend").performTouchInput { down(center); moveBy(androidx.compose.ui.geometry.Offset(0f, -height / 3f)) }; settle()
        assertTrue(vm.wheels[vm.trackId!! to BendWheel]!! > 0.5f)
        picture("$size-wheels")
        app.onNodeWithContentDescription("Pitch bend").performTouchInput { up() }; settle()
        assertEquals(0f, vm.wheels[vm.trackId!! to BendWheel]!!, 0f)
        tap("Pitch bend range"); press("±12 semitones"); assertEquals(12, vm.track!!.bendRange)

        if (small) press("Editor") else ui { vm.pane = Pane.Roll }
        tap("Lane: Velocity"); press("Pitch bend")
        val lane = app.onNode(hasContentDescription("Pitch bend lane", substring = true))
        lane.performTouchInput {
            down(androidx.compose.ui.geometry.Offset(10f, centerY))
            for (i in 1..20) moveTo(androidx.compose.ui.geometry.Offset(10f + i * 15, centerY - height * 0.4f * i / 20))
            up()
        }
        settle()
        val drawn = vm.region!!.wheels.of(BendWheel)
        assertTrue("$drawn", drawn.size in 2..8 && drawn.maxOf { it.value } > 0.6f)
        picture("$size-wheel-lane")
        tap("Lane: Pitch bend"); press("Clear pitch bend"); assertTrue(vm.region!!.wheels.isEmpty())
        lane.performTouchInput { down(androidx.compose.ui.geometry.Offset(200f, 20f)); up() }; settle()
        assertEquals(1, vm.region!!.wheels.of(BendWheel).size)
        lane.performTouchInput { down(androidx.compose.ui.geometry.Offset(200f, 20f)); up() }; settle()
        ui { vm.undo() }; ui { vm.undo() }; assertTrue(vm.region!!.wheels.isEmpty())
    }
    @Test fun `unfolded, wheels are turned and drawn`() = lanes("unfolded", false)
    @Test @Config(qualifiers = Small) fun `folded, wheels are turned and drawn`() = lanes("folded", true)

    // --- Automation written by hand ---------------------------------------------------------------------------

    private fun mode(m: AutoMode) = ui { vm.setAutoMode(vm.project.tracks[0], m) }
    private fun lane(target: Pair<EffectType?, Int> = volume) = vm.project.tracks[0].automationOf(target)?.points.orEmpty()
    private fun hold(down: Boolean) = ui { vm.touchControl(vm.project.tracks[0], volume, down) }
    private fun fader(v: Float) = ui { vm.setControl(vm.project.tracks[0], volume, v, "gain") }

    @Test fun `touch writes while held and goes back`() {
        setUp(Instrument.Lead); mode(AutoMode.Touch)
        val before = vm.project; val rest = before.tracks[0].gain
        fader(0.6f); assertEquals("not playing: an ordinary fader", 0.6f, vm.project.tracks[0].gain, 0f); ui { vm.undo() }
        at(2.0); hold(true); at(3.0); fader(0.1f); at(4.0); fader(0.2f); at(5.0)
        assertTrue(vm.writing(vm.project.tracks[0], volume)); assertEquals(0.2f, vm.shown(vm.project.tracks[0], volume), 0f)
        assertEquals(before, vm.project)  // until it is let go
        hold(false)
        lane().run { near(1.0, rest); near(2.5, rest); near(3.0, 0.1f); near(3.9, 0.1f); near(4.9, 0.2f); near(5.1, rest) }
        assertEquals(rest, vm.project.tracks[0].gain, 0f)
        at(3.5); assertEquals(0.1f, vm.shown(vm.project.tracks[0], volume), 0.02f)
        // Over what is there now, which goes on afterwards.
        hold(true); fader(0.5f); at(3.8); hold(false)
        lane().run { near(3.2, 0.1f); near(3.6, 0.5f); near(4.5, 0.2f) }
        halt(); ui { vm.undo() }; ui { vm.undo() }; assertEquals(before, vm.project)
    }

    @Test fun `latch writes until playback stops, round the cycle too`() {
        setUp(Instrument.Lead); mode(AutoMode.Latch)
        ui { vm.edit { it.copy(loopOn = true, loopStart = 0.0, loopEnd = 8.0) } }
        at(2.0); hold(true); fader(0.3f); hold(false); at(6.0)
        assertTrue(vm.writing(vm.project.tracks[0], volume))
        at(1.0); hold(true); fader(0.9f); hold(false); at(3.0); halt()
        lane().run { near(0.5, 0.3f); near(1.5, 0.9f); near(2.9, 0.9f); near(5.0, 0.3f); near(7.9, 0.3f) }
        assertTrue(vm.canUndo); ui { vm.undo() }; assertTrue(lane().isEmpty())
    }

    @Test fun `read says why a fader will not move, and off ignores the automation`() {
        setUp(Instrument.Lead)
        ui { vm.setTrack(null, vm.trackId!!) { it.withAutomation(volume, listOf(AutomationPoint(0.0, 0.2f))) } }
        val gain = vm.project.tracks[0].gain
        hold(true); fader(1f); hold(false)
        assertEquals(gain, vm.project.tracks[0].gain, 0f); assertTrue(ShadowToast.getTextOfLatestToast().contains("Touch or Latch"))
        mode(AutoMode.Off); fader(1f); assertEquals(1f, vm.project.tracks[0].gain, 0f)
    }

    private fun mixer(size: String, small: Boolean) {
        setUp(Instrument.Lead, Instrument.Piano)
        ui { vm.setEffects(vm.trackId!!) { listOf(newEffect(EffectType.Delay)) }; vm.pane = Pane.Mixer }
        if (small) press("Mixer")
        tap("Automation of ${vm.track!!.name}: Read"); picture("$size-automation-modes"); app.onNodeWithText("Touch").performClick(); settle()
        assertEquals(AutoMode.Touch, vm.track!!.autoMode)
        at(4.0)
        // The arrangement has a fader for it too.
        val fader = app.onAllNodesWithContentDescription("${vm.track!!.name} volume").onLast()
        fader.performTouchInput { down(center) }; at(5.0); fader.performTouchInput { moveBy(androidx.compose.ui.geometry.Offset(0f, 60f)) }; at(6.0); fader.performTouchInput { up() }; settle()
        val rest = vm.track!!.gain
        lane().near(3.0, rest); assertTrue(lane().valueAt(5.5) < rest * 0.95f); lane().near(7.0, rest)
        at(5.5); picture("$size-automated-mixer")
        ui { vm.effect = EffectType.Delay; vm.pane = Pane.Plugins }; if (small) press("Plug-ins")
        app.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress) and hasContentDescription("Feedback", substring = true)).onFirst().performSemanticsAction(SemanticsActions.SetProgress) { it(0.9f) }; settle()
        assertEquals(1, vm.track!!.automation.count { it.effect == EffectType.Delay })
        picture("$size-automated-plugin")
        halt()
        ui { vm.automating = true }; if (!small) picture("$size-automation-lanes")
    }
    @Test fun `unfolded, the mixer writes automation`() = mixer("unfolded", false)
    @Test @Config(qualifiers = Small) fun `folded, the mixer writes automation`() = mixer("folded", true)
}
