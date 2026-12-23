package com.riffforge

import androidx.compose.ui.test.*
import com.riffforge.model.*
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.annotation.Config

class StackViewsTest : AppTest() {
    private fun band() {
        app.runOnUiThread {
            vm.addingTrack = false
            vm.edit { p ->
                val all = listOf(Instrument.Guitar, Instrument.Bass, Instrument.Drums, Instrument.Piano).fold(p) { q, i -> q.addTrack(i) }
                all.tracks.fold(all) { q, t -> q.addNote(t.id, Note(0, t.slot * 4.0, 6.0, 40 + t.slot * 3)) }
            }
        }
        settle()
    }

    private fun walkThrough(size: String) {
        band()
        tap("Electric Guitar options"); press("New track stack…")
        tap("Put Drum Kit in the stack".also { app.onNodeWithContentDescription(it).performScrollTo() })
        picture("$size-stack-dialog", app.onNode(isDialog()))
        press("Create")
        val s = vm.project.stacks.single()
        assertEquals(StackKind.Summing, s.kind); assertEquals(listOf("Sum 1", "Electric Guitar", "Drum Kit", "Bass Guitar", "Grand Piano"), vm.lines.map { it.stack?.name ?: it.track!!.name })
        app.onNodeWithContentDescription("Drum Kit track").assertExists()
        picture("$size-stack")
        tap("Close Sum 1")
        app.onNodeWithContentDescription("Drum Kit track").assertDoesNotExist()
        picture("$size-stack-closed")
        tap("Mute Sum 1"); assertTrue(vm.project.buses[0].muted); tap("Solo Sum 1"); assertTrue(vm.project.stacks[0].soloed)
        tap("Sum 1 options"); press("Change to Folder Stack")
        assertTrue(vm.project.buses.isEmpty()); assertTrue(vm.project.stacks[0].muted)
        tap("Open Sum 1")
        tap("Mixer"); picture("$size-stack-mixer")
    }

    @Test fun `unfolded, tracks are stacked`() = walkThrough("unfolded")
    @Test @Config(qualifiers = "w384dp-h832dp-xhdpi") fun `folded, tracks are stacked`() = walkThrough("folded")

    private fun external(size: String) {
        tap("External MIDI")
        app.onNodeWithText("Plug-ins: empty channel strip").assertDoesNotExist()
        tap("MIDI channel"); press("Channel 3")
        picture("$size-external-dialog", app.onNode(isDialog()))
        press("Create")
        val t = vm.project.tracks.single()
        assertEquals(Instrument.ExternalMidi, t.instrument); assertEquals(2, t.midiOut.channel); assertNull(t.output)
        if (size == "folded") tap("Plug-ins")
        app.onNodeWithText("Connect a synth", substring = true).assertExists()
        tap("More early"); assertEquals(1, vm.track!!.midiOut.earlyMs)
        app.runOnUiThread { vm.setTrack(null, t.id) { it.copy(midiOut = it.midiOut.copy(device = "Volca Keys", program = 38)) } }; settle()
        app.onNodeWithText("Not connected.", substring = true).assertExists()
        picture("$size-external")
        tap("Mixer"); app.onNodeWithText("MIDI ch 3").assertExists()
    }
    @Test fun `unfolded, an external track is set up`() = external("unfolded")
    @Test @Config(qualifiers = "w384dp-h832dp-xhdpi") fun `folded, an external track is set up`() = external("folded")

    @Test fun `rows line up with automation showing`() {
        band()
        app.runOnUiThread { vm.addStack(vm.project.tracks.take(2).map { it.id }.toSet(), StackKind.Folder); vm.edit { it.addBus("Verb") }; vm.automating = true }
        settle()
        assertEquals(listOf("Folder 1", "Electric Guitar", "Bass Guitar", "Drum Kit", "Grand Piano", "Verb", "Stereo Out"), vm.lines.map { it.stack?.name ?: it.track!!.name })
        picture("unfolded-stack-automation")
    }
}
