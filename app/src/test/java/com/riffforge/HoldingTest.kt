package com.riffforge

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import com.riffforge.model.*
import com.riffforge.ui.Pane
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.annotation.Config

/** Holding a finger on things, taking it back, and the arpeggiator and newer plug-ins on the screen. */
abstract class HoldingTests(private val name: String) : AppTest() {
    private fun hold(description: String, at: (androidx.compose.ui.unit.IntSize) -> Offset = { Offset(it.width / 2f, it.height / 2f) }) {
        app.onAllNodes(hasContentDescription(description, substring = true))[0].performTouchInput { longClick(at(androidx.compose.ui.unit.IntSize(visibleSize.width, visibleSize.height))) }
        settle()
    }
    protected fun has(text: String) = app.onAllNodes(hasText(text) or hasContentDescription(text)).fetchSemanticsNodes().isNotEmpty()
    protected fun fresh() {
        app.runOnUiThread { vm.edit { Project(name = "Test").addTrack(Instrument.Lead).addTrack(Instrument.Piano).let { p -> p.addNote(p.tracks[0].id, Note(0, 0.0, 2.0, 60, 1f)).addNote(p.tracks[1].id, Note(0, 0.0, 2.0, 64, 1f)) } } }
        settle()
    }

    @Test fun holdingARegionOffersToDeleteIt() {
        fresh()
        val first = vm.project.tracks[0].regions[0]
        hold("Arrangement.") { Offset(40f, 60f) }
        assertEquals(first.id, vm.regionId)
        assertTrue(has("Split region at playhead")); picture("hold-region-$name", app.onAllNodes(isRoot()).onLast())
        tap("Delete region")
        assertTrue(vm.project.tracks[0].regions.isEmpty()); assertFalse(has("Split region at playhead"))
        picture("deleted-$name")
        tap("Undo deleting a region of ${vm.project.tracks[0].name}")
        assertEquals(first, vm.project.tracks[0].regions[0]); assertFalse(has("UNDO"))
        tap("Redo"); assertTrue(vm.project.tracks[0].regions.isEmpty())
        tap("Undo"); assertEquals(1, vm.project.tracks[0].regions.size)
    }

    @Test fun regionsAreCutCopiedRepeatedAndTransposed() {
        fresh()
        val track = { vm.project.tracks[0] }; val first = track().regions[0]
        val menu = { hold("Arrangement.") { Offset(40f, 60f) } }
        menu(); tap("Repeat…"); tap("Repeat 3 times"); tap("More"); picture("repeat-$name", app.onNode(isDialog())); press("Repeat")
        assertEquals(List(5) { first.start + it * first.length }, track().regions.map { it.start })
        assertEquals(5, track().regions.flatMap { r -> r.notes.map { it.id } }.toSet().size)
        tap("Undo"); assertEquals(listOf(first), track().regions)
        menu(); tap("Transpose…"); tap("Octave down"); tap("Semitone up"); picture("transpose-$name", app.onNode(isDialog())); press("Transpose")
        assertEquals(49, track().regions[0].notes[0].pitch); tap("Undo")
        menu(); tap("Copy"); hold("Arrangement.") { Offset(it.width - 20f, 60f) }; tap("Paste region here")
        assertEquals(2, track().regions.size); assertEquals(60, track().regions[1].notes[0].pitch); assertTrue(track().regions[1].start >= first.end); assertEquals(track().regions[1].id, vm.regionId)
        tap("Undo")
        menu(); tap("Cut"); assertTrue(track().regions.isEmpty())
        app.runOnUiThread { vm.pasteRegion(vm.project.tracks[1], 8.0) }; settle()
        assertEquals(listOf(0.0, 8.0), vm.project.tracks[1].regions.map { it.start })
    }

    @Test fun holdingATrackOffersToDeleteIt() {
        fresh()
        val second = vm.project.tracks[1]
        hold("${second.name} track") { Offset(it.width * 0.5f, 20f) }
        assertEquals(second.id, vm.trackId); picture("hold-track-$name", app.onAllNodes(isRoot()).onLast())
        tap("Delete track")
        assertEquals(1, vm.project.tracks.size)
        app.mainClock.advanceTimeBy(7000); assertFalse("it goes away", has("UNDO"))
        tap("Undo"); assertEquals(second, vm.project.tracks[1])
    }

    @Test fun settingsTellTheVersion() {
        fresh()
        val info = app.activity.packageManager.getPackageInfo(app.activity.packageName, 0)
        tap("Project menu"); tap("Settings")
        app.onNode(hasText("Version") and hasText("${info.versionName} (beta)")).assertExists(); assertTrue(has("Build")); picture("settings-$name", app.onAllNodes(isDialog()).onLast())
        val dialogs = { app.onAllNodes(isDialog()).fetchSemanticsNodes().size }; val before = dialogs()
        tap("Open-source licences"); assertEquals(before + 1, dialogs())
    }

    @Test fun holdingAnEmptyLaneOffersARegion() {
        fresh()
        val size = vm.project.tracks[0].regions.size
        hold("Arrangement.") { Offset(it.width - 20f, 60f) }
        tap("New region here")
        assertEquals(size + 1, vm.project.tracks[0].regions.size)
    }

    @Test fun dragsAndTapsStillWork() {
        fresh()
        val node = app.onAllNodes(hasContentDescription("Arrangement.", substring = true))[0]
        node.performTouchInput { down(Offset(40f, 60f)); moveBy(Offset(60f, 0f)); moveBy(Offset(120f, 0f)); up() }; settle()
        assertTrue(vm.project.tracks[0].regions[0].start > 0); assertFalse(has("Delete region"))
    }
}

class HoldingTest : HoldingTests("wide") {
    private fun open(p: Pane) { app.runOnUiThread { vm.pane = p }; settle() }

    @Test fun theArpeggiatorIsSetOnThePlugInsPage() {
        fresh(); app.runOnUiThread { vm.selectTrack(vm.project.tracks[0].id) }; open(Pane.Plugins)
        tap("Add plug-in"); tap("Arpeggiator")
        assertEquals(Arpeggiator(), vm.track!!.arp)
        tap("Rate 1/8"); tap("Order Up and down"); tap("Octaves 2"); picture("arpeggiator")
        assertEquals(Arpeggiator(rate = ArpRate.Eighth, order = ArpOrder.UpDown, octaves = 2), vm.track!!.arp)
        open(Pane.Mixer); assertTrue(has("Arpeggiator")); open(Pane.Plugins)
        tap("Write notes into regions"); assertFalse(vm.track!!.arp!!.on); assertEquals(4, vm.track!!.regions[0].notes.size)
        tap("Undo"); assertEquals(1, vm.track!!.regions[0].notes.size)
        tap("Remove Arpeggiator"); assertNull(vm.track!!.arp)
        open(Pane.Play); tap("Arpeggiator"); tap("Latch"); assertTrue(vm.track!!.arp!!.latch); picture("arp-play")
    }

    @Test fun mixerStripsCanBeHeld() {
        fresh(); app.runOnUiThread { vm.edit { it.addBus() } }; open(Pane.Mixer)
        val bus = vm.project.buses[0]
        app.onAllNodes(hasText(bus.name)).onLast().performTouchInput { longClick(Offset(visibleSize.width / 2f, visibleSize.height - 24f)) }; settle()
        tap("Delete bus"); assertTrue(vm.project.buses.isEmpty())
    }

    @Test fun newPlugInsOpenAndShowTheirWork() {
        fresh(); app.runOnUiThread { vm.selectTrack(MasterId) }; open(Pane.Plugins)
        tap("Presets"); tap("Loud and Clean")
        assertEquals(listOf(EffectType.Eq, EffectType.Multiband, EffectType.Limiter), vm.track!!.effects.map { it.type })
        for (t in listOf(EffectType.Multiband, EffectType.Limiter)) { app.runOnUiThread { vm.effect = t }; settle(); assertTrue(has("Gain reduction")); picture("plugin-${t.name}") }
        app.runOnUiThread { vm.setEffects(MasterId) { listOf(newEffect(EffectType.Filter), newEffect(EffectType.Tremolo), newEffect(EffectType.Image)) } }; settle(); picture("plugin-Filter")
        tap("Type High pass"); assertEquals(2f, vm.track!!.effects[0].values[7])
    }
}

@Config(qualifiers = "w384dp-h832dp-xhdpi")
class FoldedHoldingTest : HoldingTests("folded")
