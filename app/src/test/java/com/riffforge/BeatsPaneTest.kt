package com.riffforge

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import com.riffforge.model.*
import com.riffforge.ui.Pane
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.annotation.Config

class BeatsPaneTest : AppTest() {
    private fun there(text: String) { app.onNode(hasContentDescription(text)).performSemanticsAction(SemanticsActions.OnClick); settle() }
    private fun down() { app.onAllNodes(isRoot())[0].performTouchInput { swipe(androidx.compose.ui.geometry.Offset(3f, height * 0.88f), androidx.compose.ui.geometry.Offset(3f, height * 0.55f), 400) }; settle(); settle() }

    private fun make(size: String) {
        press("Cancel")
        vm.edit { it.addTrack(Instrument.Piano).addTrack(Instrument.Drums) }; vm.selectTrack(vm.project.tracks[0].id); settle()
        app.onNodeWithContentDescription("Beats").assertDoesNotExist()
        vm.selectTrack(vm.project.tracks[1].id); settle(); tap("Beats"); assertEquals(Pane.Chords, vm.pane)
        there("Style Metal"); there("Beat Gallop"); assertEquals("Gallop", vm.drums.beat!!.name); assertTrue(vm.hearing)
        picture("$size-beats-1")
        app.onNodeWithContentDescription("Fill Down the toms").assertDoesNotExist(); there("Fills of 4 beats"); there("Fill Down the toms"); there("Suggested fills"); there("Fill Hands and feet"); down(); down(); picture("$size-beats-2"); down(); down(); down(); app.onNodeWithContentDescription("Play the beat and fills").assertIsDisplayed(); picture("$size-beats-3")
        tap("Put in the song on Drum Kit")
        assertEquals(listOf("Gallop", "Hands and feet", "Gallop", "Hands and feet"), vm.project.tracks[1].regions.map { it.name }); assertEquals("Gallop", vm.region!!.name)
        // Another time signature brings its own beats, and the song along.
        there("Meter"); app.onAllNodes(hasText("7/8") and hasClickAction())[0].performSemanticsAction(SemanticsActions.OnClick); settle()
        there("Beat Metal seven"); app.onNodeWithContentDescription("Beat Gallop").assertDoesNotExist()
        tap("Put in the song on Drum Kit")
        assertEquals(TimeSignature(7, 8), vm.project.timeSignature); assertEquals("Metal seven", vm.project.tracks[1].regions[0].name)
        // Edited steps can be kept.
        there("Edit the beat's steps"); there("Kick row options"); press("Fill every step"); app.onNodeWithText("Metal seven, edited").assertExists()
        picture("$size-beats-4")
        app.runOnUiThread { vm.saveGroove(vm.drums.beat!!.copy(name = "Mine")) }; settle(); there("Beat Mine, your own"); assertEquals("Mine", vm.drums.beat!!.name)
        there("Forget your beat Mine"); assertTrue(vm.kitBag.isEmpty())
        // The editor offers the beats too.
        vm.pane = Pane.Roll; settle(); there("Choose a beat"); press("Metal: Double kick seven"); assertEquals("Double kick seven", vm.region!!.name); assertTrue(vm.region!!.notes.isNotEmpty())
    }
    @Test fun `unfolded, beats and fills go in the song`() = make("unfolded")
    @Test @Config(qualifiers = "w384dp-h832dp-xhdpi") fun `folded, beats and fills go in the song`() = make("folded")

    @Test fun `what is changed is heard while it plays`() {
        press("Cancel"); vm.edit { it.addTrack(Instrument.Drums) }; vm.selectTrack(vm.project.tracks[0].id); settle(); tap("Beats")
        vm.clock = { android.os.SystemClock.uptimeMillis() * 1_000_000 }
        fun wait(ms: Long): List<Int> { SilentEngine.struck.clear(); org.robolectric.shadows.ShadowLooper.idleMainLooper(ms, java.util.concurrent.TimeUnit.MILLISECONDS); settle(); return SilentEngine.struck.toList() }
        tap("Play the beat and fills"); assertEquals("all", vm.drums.playing); app.onNodeWithContentDescription("Stop playback").assertIsDisplayed()
        // Eight bars at 120 are sixteen seconds, and then it starts again.
        wait(17000); assertTrue(wait(4000).count { it == 38 } in 3..5)
        there("Style Metal"); there("Beat Double kick"); assertEquals("all", vm.drums.playing)
        val kicks = wait(4000).count { it == 36 }; assertTrue("$kicks", kicks >= 28)
        there("Edit the beat's steps"); there("Kick row options"); press("Clear"); assertTrue(wait(1500).none { it == 36 })
        there("Meter"); app.onAllNodes(hasText("7/8") and hasClickAction())[0].performSemanticsAction(SemanticsActions.OnClick); settle(); assertEquals("all", vm.drums.playing); assertTrue(wait(4000).isNotEmpty())
        tap("Stop playback"); assertFalse(vm.hearing); assertTrue(wait(3000).isEmpty())
        tap("Play the beat and fills"); vm.pane = Pane.Mixer; settle(); assertFalse(vm.hearing)
    }
}
