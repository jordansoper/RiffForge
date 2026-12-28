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

    /** Folded, a dialog with a text field never comes to rest in these tests, so there the dialog is left out. */
    private fun make(kind: StackKind, name: String?, vararg tracks: String) { app.runOnUiThread { vm.addStack(vm.project.tracks.filter { it.name in tracks }.map { it.id }.toSet(), kind, name) }; settle() }

    private fun walkThrough(size: String) {
        band()
        if (size == "folded") make(StackKind.Summing, null, "Electric Guitar", "Drum Kit") else {
            tap("Electric Guitar options"); press("New summing stack…")
            tap("Put Drum Kit in it".also { app.onNodeWithContentDescription(it).performScrollTo() })
            picture("$size-stack-dialog", app.onNode(isDialog()))
            press("Create")
        }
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

    private fun folders(size: String) {
        band()
        if (size == "folded") make(StackKind.Folder, "Rhythm", "Electric Guitar", "Bass Guitar") else {
            tap("Project menu"); press("New folder…")
            app.onNodeWithText("Create").assertIsNotEnabled()
            app.onNode(hasSetTextAction()).performTextInput("Rhythm")
            listOf("Electric Guitar", "Bass Guitar").forEach { app.onNodeWithContentDescription("Put $it in it").performScrollTo(); tap("Put $it in it") }
            picture("$size-folder-dialog", app.onNode(isDialog()))
            press("Create")
        }
        fun lines() = vm.lines.map { it.stack?.name ?: it.track!!.name }
        assertEquals(StackKind.Folder, vm.project.stacks.single().kind); assertTrue(vm.project.buses.isEmpty())
        assertEquals(listOf("Rhythm", "Electric Guitar", "Bass Guitar", "Drum Kit", "Grand Piano"), lines())
        picture("$size-folder")
        tap("Rhythm options"); press("Choose its tracks…")
        tap("Put Electric Guitar in Rhythm"); tap("Put Grand Piano in Rhythm"); press("Done")
        assertEquals(listOf("Rhythm", "Bass Guitar", "Grand Piano", "Electric Guitar", "Drum Kit"), lines())
        tap("Close Rhythm"); tap("Rhythm options"); press("New track in it…")
        app.onNodeWithText("New track in Rhythm").assertExists(); press("Create")
        assertEquals(listOf("Rhythm", "Bass Guitar", "Grand Piano", "Electric Guitar 2", "Electric Guitar", "Drum Kit"), lines())
        assertEquals("Electric Guitar 2", vm.track!!.name); assertFalse(vm.addingTrack); assertNull(vm.addingInto)
        app.runOnUiThread { vm.undo() }; settle(); assertEquals(4, vm.project.tracks.size)
    }
    @Test fun `unfolded, tracks go in folders`() = folders("unfolded")
    @Test @Config(qualifiers = "w384dp-h832dp-xhdpi") fun `folded, tracks go in folders`() = folders("folded")

    private fun external(size: String) {
        tap("MIDI: External MIDI")
        app.onNodeWithContentDescription("Choose instrument").assertDoesNotExist()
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
