package com.riffforge

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import com.riffforge.model.*
import com.riffforge.ui.*
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

abstract class HandsOnViews(private val size: String) : AppTest() {
    private fun wait(until: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!until()) { check(System.currentTimeMillis() < end) { "Nothing happened." }; Thread.sleep(10); ShadowLooper.idleMainLooper(10, java.util.concurrent.TimeUnit.MILLISECONDS); settle() }  // what waits by the clock needs it to go on
        settle()
    }
    private val dialog get() = app.onNode(isDialog())
    private val wide get() = size == "wide"
    private fun move(to: Double) { SilentEngine.playing = true; SilentEngine.position = to; settle() }
    private fun slide(what: String, to: Float) { app.onAllNodes(hasContentDescription(what)).let { it[it.fetchSemanticsNodes().size - 1] }.performSemanticsAction(SemanticsActions.SetProgress) { it(to) }; settle() }
    /** Beside the mixer, wide, the track list has the same buttons. */
    private fun push(what: String) { app.onAllNodes(hasContentDescription(what)).let { it[it.fetchSemanticsNodes().size - 1] }.performSemanticsAction(SemanticsActions.OnClick); settle() }
    private fun state(cell: String) = app.onNodeWithContentDescription(cell).fetchSemanticsNode().config[SemanticsProperties.StateDescription]
    private fun cc(n: Int, v: Int) { assertTrue("$n", vm.learn.take(MidiSource(MidiKind.Control, 0, n), v)); ShadowLooper.idleMainLooper(); settle() }
    private fun pad(n: Int) { listOf(100, 0).forEach { vm.learn.take(MidiSource(MidiKind.Note, 9, n), it) }; ShadowLooper.idleMainLooper(); settle() }

    private fun band() {
        app.runOnUiThread {
            vm.addingTrack = false; vm.countIn = false
            vm.edit { p ->
                val q = listOf(Instrument.Drums, Instrument.Bass, Instrument.Audio).fold(p) { a, i -> a.addTrack(i) }
                val (drums, bass, _) = q.tracks.map { it.id }
                listOf(1L, 2, 3).fold(q) { a, s -> a.putCell(drums, s, Region(0, 0.0, 4.0, (0..3).map { Note(0, it.toDouble(), 0.4, 36 + it) })) }.putCell(bass, 1, Region(0, 0.0, 4.0, listOf(Note(0, 0.0, 3.0, 40))))
            }
        }
        settle()
    }
    private val tracks get() = vm.project.tracks

    @Test fun `cells follow by themselves`() {
        band(); tap("Live Loops")
        tap("Drum Kit, Scene 1 options"); press("What plays next…"); tap("Something follows"); tap("More times"); slide("Chance of it", 0.75f); tap("What follows otherwise"); press("Nothing")
        picture("follow-$size", dialog); press("Done")
        assertEquals(Follow(2, FollowAction.Next, FollowAction.Stop, 75), tracks[0].cell(1)!!.follow)
        app.runOnUiThread { vm.edit { p -> p.updateCell(p.tracks[0].cell(1)!!.region.id) { it.copy(follow = Follow(2)) } } }
        tap("Drum Kit, Scene 1"); move(1.0); assertEquals("Playing", state("Drum Kit, Scene 1")); assertEquals("Stopped", state("Drum Kit, Scene 2"))
        move(6.0); assertEquals("Stopping", state("Drum Kit, Scene 1")); assertEquals("Starting", state("Drum Kit, Scene 2")); picture("follow-grid-$size")
        move(9.0); assertEquals("Stopped", state("Drum Kit, Scene 1")); assertEquals("Playing", state("Drum Kit, Scene 2"))
        // Changed while it plays: it goes on now too.
        app.runOnUiThread { vm.edit { p -> p.updateCell(p.tracks[0].cell(2)!!.region.id) { it.copy(follow = Follow(1, FollowAction.Previous)) } } }; settle()
        move(12.5); assertEquals("Playing", state("Drum Kit, Scene 1"))
        tap("Stop Drum Kit"); move(16.5); assertEquals("Stopped", state("Drum Kit, Scene 1")); assertEquals("Stopped", state("Drum Kit, Scene 2"))
        move(30.0); assertNull(vm.jam!!.now(tracks[0].id, 30.0)!!.cell)
    }

    @Test fun `channels are grouped`() {
        band(); app.runOnUiThread { vm.tracksShown = false; vm.pane = Pane.Mixer; vm.edit { p -> p.updateTrack(p.tracks[1].id) { it.copy(gain = 0.4f) } } }; settle()
        app.onAllNodes(hasText("Drum Kit") and SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick)).let { it[it.fetchSemanticsNodes().size - 1] }.performSemanticsAction(SemanticsActions.OnLongClick); settle()
        press("Channel groups…"); press("New group…")
        app.onNode(hasSetTextAction()).performTextInput("Rhythm"); tap("Put Bass Guitar in the group"); tap("Link pan"); press("Fader for the group (VCA)"); picture("group-$size", dialog); press("Create")
        val g = vm.project.groups.single(); assertEquals("Rhythm", g.name); assertEquals(setOf(tracks[0].id, tracks[1].id), g.members); assertTrue(g.vca); assertFalse(GroupLink.Pan in g.links)
        val ratio = tracks[1].gain / tracks[0].gain
        slide("Drum Kit volume", 0.5f); assertEquals(ratio, tracks[1].gain / tracks[0].gain, 1e-4f); assertEquals(faderToGain(0.5f), tracks[0].gain, 1e-4f)
        app.runOnUiThread { vm.undo() }; settle(); assertEquals("both in one step", 0.4f, tracks[1].gain, 1e-6f)
        app.runOnUiThread { vm.redo() }; settle(); val own = tracks[1].gain
        push("Mute Bass Guitar"); assertEquals(listOf(true, true, false), tracks.map { it.muted }); push("Mute Drum Kit"); assertEquals(listOf(false, false, false), tracks.map { it.muted })
        app.onNode(hasScrollToKeyAction()).performScrollToKey("group ${g.id}"); settle()
        slide("Rhythm volume", 0.6f); assertEquals(own, tracks[1].gain, 0f); assertEquals(own * vm.project.groups[0].gain, vm.project.mixed().tracks[1].gain, 1e-6f)
        tap("Mute Rhythm"); assertTrue(vm.project.groups[0].muted); assertFalse(tracks[0].muted); picture("group-mixer-$size")
        tap("Change Rhythm"); press("Delete group"); assertTrue(vm.project.groups.isEmpty())
    }

    @Test fun `a controller is assigned by moving it`() {
        band()
        tap("Project menu"); press("MIDI learn"); picture("learn-$size")
        // What is touched is chosen, and does not move.
        app.runOnUiThread { vm.tracksShown = false; vm.pane = Pane.Mixer }; settle()
        val before = vm.project
        slide("Drum Kit volume", 0.2f); assertSame(before, vm.project); assertEquals(MidiTarget.control(tracks[0].id, null to VolumeParam), vm.learn.target); picture("learn-chosen-$size")
        cc(7, 30); assertEquals(1, vm.project.midi.size); assertNull(vm.learn.target); assertEquals(before.tracks, vm.project.tracks)
        cc(8, 30); assertEquals("nothing was chosen", 1, vm.project.midi.size)
        push("Mute Bass Guitar"); assertFalse(tracks[1].muted); cc(20, 127); cc(20, 0)
        app.onNode(hasContentDescription("Play") and !hasText("Play")).performClick(); settle(); assertTrue(SilentEngine.played.isEmpty() || !SilentEngine.playing); cc(21, 127)
        app.runOnUiThread { vm.tracksShown = true }; if (wide) tap("Live Loops") else { settle(); tap("Live Loops") }
        tap("Drum Kit, Scene 2"); assertNull(vm.jam); pad(36); tap("Launch Scene 1"); pad(37)
        app.onNode(hasText("All")).performClick(); settle(); picture("learn-all-$size", dialog)
        tap("Invert Drum Kit: Volume"); press("Close"); assertEquals(1f, vm.project.midi[0].from, 0f)
        press("Finish"); assertEquals(4, vm.project.midi.size); assertEquals(listOf(MidiDoes.Play), vm.learn.setup.links.map { it.target.does })
        // Then they move what they were given, from anywhere.
        cc(7, 127); assertEquals(0f, tracks[0].gain, 1e-4f); cc(7, 0); assertEquals(MaxGain, tracks[0].gain, 0.01f); cc(7, 64)
        val set = tracks[0].gain; app.runOnUiThread { vm.undo() }; settle(); assertNotEquals(set, tracks[0].gain); assertEquals("one turn is one step", before.tracks[0].gain, tracks[0].gain, 0f)
        cc(20, 127); assertTrue(tracks[1].muted); cc(20, 0); assertTrue(tracks[1].muted); cc(20, 127); assertFalse(tracks[1].muted)
        assertFalse(vm.learn.take(MidiSource(MidiKind.Control, 1, 7), 5))
        pad(36); assertEquals(tracks[0].cell(2)!!.region.id, vm.jam!!.turns.getValue(tracks[0].id)[0].cell)
        move(1.0); cc(21, 127); assertNull(vm.jam)
        // Picking up.
        app.runOnUiThread { vm.setMidi { it.copy(pickUp = true) }; vm.edit { p -> p.copy(midi = p.midi.map { l -> l.copy(from = 0f, to = 1f) }).updateTrack(p.tracks[0].id) { it.copy(gain = faderToGain(0.3f)) } } }; settle()
        val half = tracks[0].gain
        cc(7, 100); assertEquals(half, tracks[0].gain, 0f); cc(7, 90); assertEquals(half, tracks[0].gain, 0f); cc(7, 30); assertEquals(faderToGain(30 / 127f), tracks[0].gain, 1e-4f); cc(7, 80); assertEquals(faderToGain(80 / 127f), tracks[0].gain, 1e-4f)
        assertEquals("kept for every project", vm.learn.setup, MidiSetupFile(java.io.File(app.activity.filesDir, "midi.json")).load())
        app.runOnUiThread { vm.setMidi { MidiSetup() } }
    }

    @Test fun `cells are recorded while others play`() {
        band(); SilentEngine.wave = FloatArray(1000) { 0.5f }; SilentEngine.recorded = 10
        tap("Live Loops"); val audio = tracks[2].id
        tap("${tracks[2].name}, Scene 1, empty"); val rows = menuRows(); assertTrue("$rows", "Until tapped" in rows.first); app.runOnUiThread { }
        press("Add audio file…"); press("Cancel")
        tap("Drum Kit, Scene 1"); move(1.0)
        app.runOnUiThread { vm.recordHere(audio, 1, 2) }; wait { vm.cellTake != null }
        assertEquals("from the next bar, and a little longer than two", 4.0, SilentEngine.along.single().first, 0.0); assertTrue(SilentEngine.along[0].second in 12.0..13.0)
        val name = "${tracks[2].name}, Scene 1"
        assertEquals("Recording", state(name)); move(6.0); picture("record-cell-$size"); assertEquals(1, vm.project.tracks[2].cells.size + 1)
        // Just before it is full it is put on, from a copy, and then the whole of it.
        move(11.6); wait { vm.jam!!.early.isNotEmpty() }; assertEquals(12.0, vm.jam!!.next(audio, 11.6)!!.at, 0.0); assertNotNull(vm.cellTake)
        move(12.9); wait { tracks[2].cells.size == 1 && vm.jam!!.next(audio, 12.9) == null && vm.jam!!.now(audio, 12.9)!!.cell == tracks[2].cells[0].region.id }
        // The copy goes once it is not needed, though another cell is begun.
        val copy = vm.jam!!.early.values.single().cell.region.clip!!.file; assertTrue(java.io.File(vm.audio.dir, copy).exists())
        assertNull(vm.cellTake); assertEquals(8.0, tracks[2].cells[0].region.length, 0.0); assertEquals("Playing", state(name)); assertTrue(vm.live.playing); assertEquals("Playing", state("Drum Kit, Scene 1"))
        app.runOnUiThread { vm.undo() }; settle(); assertTrue("in one step", tracks[2].cells.isEmpty())
        app.mainClock.advanceTimeBy(100); ShadowLooper.idleMainLooper(6, java.util.concurrent.TimeUnit.SECONDS); wait { !java.io.File(vm.audio.dir, copy).exists() }
        // For as long as it takes: a tap ends it with the bar.
        SilentEngine.along.clear(); move(13.0)
        app.runOnUiThread { vm.recordHere(audio, 2, null) }; wait { vm.cellTake != null }; assertEquals(16.0, vm.cellTake!!.from, 0.0); assertNull(vm.cellTake!!.to)
        move(21.0); tap("${tracks[2].name}, Scene 2"); assertEquals(24.0, vm.cellTake!!.to!!, 0.0); assertTrue(SilentEngine.along.last().second in 24.0..25.0)
        move(25.0); wait { tracks[2].cells.size == 1 }; assertEquals(8.0, tracks[2].cells[0].region.length, 0.0)
        // Not after all.
        move(26.0); app.runOnUiThread { vm.recordHere(audio, 3, 1) }; wait { vm.cellTake != null }; tap("${tracks[2].name}, Scene 3"); wait { vm.cellTake == null }; assertEquals(1, tracks[2].cells.size)
        // Stopping keeps the bars there are.
        app.runOnUiThread { vm.recordHere(audio, 4, 8) }; wait { vm.cellTake != null }; val from = vm.cellTake!!.from
        move(from + 11); app.runOnUiThread { vm.stop() }; SilentEngine.playing = false; wait { tracks[2].cells.size == 2 }; assertEquals(12.0, tracks[2].cells[1].region.length, 0.0)
    }

    @Test fun `clocks are set`() {
        band(); tap("Project menu"); press("MIDI clock…"); press("Follow a clock"); assertTrue(vm.learn.setup.followClock); picture("clock-$size", dialog); press("Close")
        // A clock of 100 starts the song, and its tempo becomes that of the project.
        val start = System.nanoTime()
        fun tick(i: Int) = vm.clockIn.feed(0xF8, 0, start + i * 25_000_000L)
        vm.clockIn.feed(0xFA, 0, start); var sent = 0; SilentEngine.played = emptyList()
        wait { ShadowLooper.idleMainLooper(60, java.util.concurrent.TimeUnit.MILLISECONDS); while (sent * 25_000_000L < System.nanoTime() - start) tick(sent++); if (SilentEngine.played.isNotEmpty()) SilentEngine.playing = true; vm.project.bpm == 100 }
        assertEquals(0.0, SilentEngine.played[0], 0.0); assertTrue(vm.clockIn.present); assertTrue(app.onAllNodesWithText("MIDI CLOCK").fetchSemanticsNodes().isNotEmpty())
        vm.clockIn.feed(0xFC, 0, System.nanoTime()); wait { ShadowLooper.idleMainLooper(60, java.util.concurrent.TimeUnit.MILLISECONDS); SilentEngine.rate == 1.0 && !vm.clockIn.present }
        app.runOnUiThread { vm.setMidi { MidiSetup() } }
    }
}

class HandsOnWideTest : HandsOnViews("wide")
@Config(qualifiers = "w384dp-h832dp-xhdpi")
class HandsOnFoldedTest : HandsOnViews("folded")
