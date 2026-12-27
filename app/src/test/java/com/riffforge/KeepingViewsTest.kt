package com.riffforge

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import com.riffforge.model.*
import com.riffforge.ui.*
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

abstract class KeepingViews(private val size: String) : AppTest() {
    private fun wait(until: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!until()) { check(System.currentTimeMillis() < end) { "Nothing happened." }; Thread.sleep(10); ShadowLooper.idleMainLooper(); settle() }
        settle()
    }
    private val dialog get() = app.onNode(isDialog())
    private val wide get() = size == "wide"
    private val tracks get() = vm.project.tracks
    private fun hold(what: String) { app.onNodeWithContentDescription(what).performSemanticsAction(SemanticsActions.OnLongClick); settle() }
    private fun band() {
        app.runOnUiThread {
            vm.addingTrack = false
            vm.edit { p -> listOf(Instrument.Guitar, Instrument.Bass, Instrument.Audio).fold(p) { a, i -> a.addTrack(i) }.addBus() }
            vm.selectTrack(tracks[0].id)
        }
        settle()
    }
    private fun note(pitch: Int) { app.runOnUiThread { vm.noteOn(tracks[0], pitch, 0.8f, Articulation.Open) }; Thread.sleep(30); app.runOnUiThread { vm.noteOff(tracks[0], pitch) }; settle() }
    private fun move(to: Double) { SilentEngine.playing = true; SilentEngine.position = to; settle() }

    @Test fun `a plug-in goes to another track`() {
        band(); app.runOnUiThread { vm.setEffects(tracks[0].id) { listOf(EffectSlot(EffectType.Eq), EffectSlot(EffectType.Delay)) }; vm.tracksShown = false; vm.pane = Pane.Plugins; vm.effect = EffectType.Eq }; settle()
        app.onAllNodes(hasText(EffectType.Eq.label) and SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick)).onFirst().performSemanticsAction(SemanticsActions.OnLongClick); settle()
        press("Move to another track…"); picture("put-$size", dialog); tap("To ${tracks[1].name}")
        assertEquals(listOf(EffectType.Delay), tracks[0].effects.map { it.type }); assertEquals(listOf(EffectType.Eq), tracks[1].effects.map { it.type })
        app.runOnUiThread { vm.undo() }; settle(); assertEquals(2, tracks[0].effects.size); assertTrue(tracks[1].effects.isEmpty())
        // From the mixer.
        app.runOnUiThread { vm.pane = Pane.Mixer }; settle()
        app.onAllNodes(hasText("Delay") and SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick)).onFirst().performSemanticsAction(SemanticsActions.OnLongClick); settle()
        press("Copy to another track…"); tap("To ${vm.project.master.name}")
        assertEquals(2, tracks[0].effects.size); assertEquals(listOf(EffectType.Delay), vm.project.master.effects.map { it.type })
    }

    @Test fun `a send leaves before the fader`() {
        band(); val bus = vm.project.buses[0]
        app.runOnUiThread { vm.tracksShown = false; vm.pane = Pane.Mixer; vm.setTrack(null, tracks[0].id) { it.copy(sends = mapOf(bus.slot to 0.5f)) } }; settle()
        press("Sends 1")
        app.onNodeWithContentDescription("Send ${tracks[0].name} to ${bus.name} before the fader").assertIsDisplayed().assertWidthIsAtLeast(32.dp)
        tap("Send ${tracks[0].name} to ${bus.name} before the fader")
        assertEquals(setOf(bus.slot), tracks[0].preSends); wait { SilentEngine.routed[tracks[0].slot]?.get(bus.slot - MaxTracks) == -0.5f }
    }

    @Test fun `the click is set`() {
        band(); hold("Metronome"); tap("Sound: Woodblock"); tap("Clicks: Triplets"); tap("Count-in: 2 bars"); tap("Only while recording"); picture("click-$size", dialog); tap("First beat stands out"); press("Close")
        assertEquals(listOf(1f, 1, 3, false), SilentEngine.click); assertEquals(Click(sound = ClickSound.Wood, division = 3, accent = false, onlyRecording = true, countBars = 2), vm.click)
        app.runOnUiThread { if (!vm.metronome) vm.toggleMetronome() }; settle(); assertFalse(SilentEngine.clicking)
        app.runOnUiThread { vm.countIn = true; vm.toggleRecord() }; settle(); assertTrue(SilentEngine.clicking); assertEquals(8.0, SilentEngine.played[1], 1e-9)
        app.runOnUiThread { vm.stop() }; settle(); wait { !vm.recording }; assertFalse(SilentEngine.clicking)
        assertEquals(vm.click, DawViewModel(rememberedHost()).click)
    }
    private fun rememberedHost() = vm.javaClass.getDeclaredField("host").apply { isAccessible = true }.get(vm) as com.riffforge.platform.Host

    @Test fun `what was just played is kept`() {
        band(); assertFalse(vm.canKeep)
        note(60); note(64); assertTrue(vm.canKeep)
        app.runOnUiThread { vm.tracksShown = false; vm.pane = Pane.Play }; settle(); picture("keep-$size")
        tap("Keep what was just played")
        val r = tracks[0].regions.single(); assertEquals(listOf(60, 64), r.notes.map { it.pitch }); assertEquals(0.0, r.start, 0.0); assertFalse(vm.canKeep)
        app.runOnUiThread { vm.undo() }; settle(); assertTrue(tracks[0].regions.isEmpty())
        // Along with the song, on the beat where it was.
        app.runOnUiThread { vm.playFrom(0.0) }; move(9.0); note(67); move(13.0)
        app.runOnUiThread { vm.keepPlayed() }; settle(); assertEquals(8.0, tracks[0].regions.single().start, 1e-9); assertEquals(1.0, tracks[0].regions.single().notes.single().start, 0.2)
        app.runOnUiThread { vm.stop() }; SilentEngine.playing = false; settle()
        // With the grid open, into a cell. What is recorded needs no keeping.
        app.runOnUiThread { vm.showGrid(true) }; settle(); note(62); app.runOnUiThread { vm.keepPlayed() }; settle(); assertEquals(62, tracks[0].cells.single().region.notes.single().pitch)
        app.runOnUiThread { vm.showGrid(false); note0() ; vm.countIn = false; vm.toggleRecord() }; settle(); assertFalse(vm.canKeep)
        app.runOnUiThread { vm.stop() }; settle()
    }
    private fun note0() { vm.noteOn(tracks[0], 50, 0.8f, Articulation.Open); vm.noteOff(tracks[0], 50) }

    @Test fun `a project goes back to a version`() {
        band(); tap("Project menu"); press("Versions…"); tap("Save this version")
        app.onNode(hasSetTextAction()).performTextInput("Three tracks"); press("Save"); wait { vm.versions.size == 1 }
        app.runOnUiThread { vm.edit { p -> p.deleteTrack(p.tracks[2].id) } }; settle(); picture("versions-$size", dialog)
        press("Three tracks"); press("Go back"); wait { tracks.size == 3 }
        app.runOnUiThread { vm.listVersions() }; wait { vm.versions.size == 2 }; assertEquals("Before going back", vm.versions[0].label); assertEquals(2, vm.versions[0].tracks)
        val name = vm.project.name
        tap("Project menu"); press("Versions…"); press("Before going back"); press("Open as a copy"); wait { tracks.size == 2 }; assertEquals("$name, Before going back", vm.project.name)
        app.runOnUiThread { vm.listVersions() }; wait { vm.versions.isEmpty() }
    }
}

class KeepingViewsTest : KeepingViews("wide")

@Config(qualifiers = "w384dp-h832dp-xhdpi")
class KeepingFoldedTest : KeepingViews("folded")
