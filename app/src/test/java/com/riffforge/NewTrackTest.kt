package com.riffforge

import androidx.compose.ui.test.*
import com.riffforge.model.EffectType
import com.riffforge.model.Instrument
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.annotation.Config

class NewTrackTest : AppTest() {
    private fun walkThrough(size: String) {
        app.onNodeWithText("New track").assertExists()
        assertTrue(vm.project.tracks.isEmpty())
        app.onNodeWithText("Plug-ins: empty channel strip").assertExists()
        picture("$size-dialog", app.onNode(isDialog()))
        press("Create")
        app.onNodeWithText("New track").assertDoesNotExist()
        assertEquals(listOf("Electric Guitar" to 0), vm.project.tracks.map { it.name to it.effects.size })

        app.onNodeWithContentDescription("Add track").performClick(); settle()
        tap("Family Drums"); tap("Drum Kit"); tap("Plug-in Compressor"); tap("Plug-in Reverb"); tap("More tracks")
        app.onNodeWithText("Plug-ins: Compressor → Reverb").assertExists()
        press("Create")
        assertEquals(listOf("Electric Guitar", "Drum Kit", "Drum Kit 2"), vm.project.tracks.map { it.name })
        assertEquals(listOf(EffectType.Compressor, EffectType.Reverb), vm.project.tracks[2].effects.map { it.type })
        picture("$size-tracks")
        vm.undo()
        assertEquals(1, vm.project.tracks.size)
    }

    @Test fun `unfolded, tracks hold only what is chosen`() = walkThrough("unfolded")
    @Test @Config(qualifiers = "w384dp-h832dp-xhdpi") fun `folded, tracks hold only what is chosen`() = walkThrough("folded")

    @Test fun `audio tracks offer amps only for an instrument input`() {
        tap("Audio")
        app.onNodeWithContentDescription("Load a preset").assertDoesNotExist()
        tap("Guitar or bass"); tap("Load a preset")
        press("Glass Clean"); press("Create")
        val t = vm.project.tracks.single()
        assertEquals(Instrument.Audio, t.instrument); assertEquals("Guitar In", t.name); assertEquals(4, t.effects.size)
    }

    @Test fun `changing the instrument empties the strip, and cancel adds nothing`() {
        tap("Plug-in Amp"); tap("Family Keys")
        app.onNodeWithContentDescription("Grand Piano").assertIsSelected()
        app.onNodeWithText("Plug-ins: empty channel strip").assertExists()
        press("Cancel")
        assertTrue(vm.project.tracks.isEmpty())
    }
}
