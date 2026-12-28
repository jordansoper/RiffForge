package com.riffforge

import androidx.compose.ui.test.*
import com.riffforge.model.Instrument
import com.riffforge.model.addBus
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.annotation.Config

class NewTrackTest : AppTest() {
    private fun walkThrough(size: String) {
        app.onNodeWithText("New track").assertExists()
        assertTrue(vm.project.tracks.isEmpty())
        picture("$size-dialog", app.onNode(isDialog()))
        press("Create")
        app.onNodeWithText("New track").assertDoesNotExist()
        assertEquals(listOf("Electric Guitar" to 0), vm.project.tracks.map { it.name to it.effects.size })

        app.onNodeWithContentDescription("Add track").performClick(); settle()
        instrument("Drums", "Jazz Kit"); app.onNodeWithContentDescription("Tuning", substring = true).assertDoesNotExist(); tap("More tracks")
        app.onNodeWithText("2 tracks").assertExists()
        press("Create")
        assertEquals(listOf("Electric Guitar", "Jazz Kit", "Jazz Kit 2"), vm.project.tracks.map { it.name })
        picture("$size-tracks")
        vm.undo()
        assertEquals(1, vm.project.tracks.size)
    }

    @Test fun `unfolded, tracks hold only what is chosen`() = walkThrough("unfolded")
    @Test @Config(qualifiers = "w384dp-h832dp-xhdpi") fun `folded, tracks hold only what is chosen`() = walkThrough("folded")

    @Test fun `audio tracks are named for their input`() {
        tap("Audio"); app.onNodeWithContentDescription("Audio: Mic or Line").assertIsSelected()
        app.onNodeWithContentDescription("Choose instrument").assertDoesNotExist()
        tap("Audio: Guitar or Bass"); press("Create")
        val t = vm.project.tracks.single()
        assertEquals(Instrument.Audio, t.instrument); assertEquals("Guitar In", t.name); assertTrue(t.effects.isEmpty())
    }

    @Test fun `each card keeps its choice, and cancel adds nothing`() {
        tap("Session Player: Keyboard Player"); picture("player-dialog", app.onNode(isDialog()))
        // A keyboard player is not offered a guitar.
        tap("Choose instrument"); app.onNodeWithText("Guitars").assertDoesNotExist(); tap("Keys"); tap("Electric Piano")
        tap("MIDI"); app.onNodeWithText("Electric Guitar ▾").assertExists()
        tap("Session Player"); app.onNodeWithContentDescription("Session Player: Keyboard Player").assertIsSelected()
        app.onNodeWithText("Electric Piano ▾").assertExists()
        press("Cancel")
        assertTrue(vm.project.tracks.isEmpty())
    }

    @Test fun `an output is asked for only when there is a bus`() {
        app.onNodeWithContentDescription("Choose output").assertDoesNotExist(); press("Cancel")
        app.runOnUiThread { vm.edit { it.addBus() }; vm.addingTrack = true }; settle()
        tap("Choose output"); tap(vm.project.buses[0].name); press("Create")
        assertEquals(vm.project.buses[0].slot, vm.project.tracks.single().output)
    }
}
