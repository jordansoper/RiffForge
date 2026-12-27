package com.riffforge

import androidx.compose.ui.test.*
import com.riffforge.model.Instrument
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.annotation.Config

/** The dialogs for sounds, templates and sharing on a phone and a tablet. A dialog that never comes to rest fails here. */
class EverydayViewsTest : AppTest() {
    private fun type(text: String) { app.onAllNodes(hasSetTextAction()).let { it[it.fetchSemanticsNodes().size - 1] }.performTextReplacement(text); settle() }

    private fun everyday(size: String) {
        tap("Family Strings"); tap("Harp"); press("Create")
        app.runOnUiThread { vm.browsing = true }; settle()
        type("violin"); picture("$size-sound-search", app.onNode(isDialog())); tap("Use Chamber Violin"); tap("Add Chamber Violin to favourites")
        press("Clear"); tap("Sounds: Favourites"); app.onNodeWithContentDescription("Use Chamber Violin").assertIsSelected()
        press("Save this sound…"); type("Mine"); press("Save"); app.onNodeWithContentDescription("Use Mine").assertExists()
        picture("$size-sound-mine", app.onNode(isDialog())); press("Done")

        app.runOnUiThread { vm.sharing = true }; settle(); press("Share with nearby devices"); press("Not in the list? Type its address"); type("192.168.1.20")
        picture("$size-share", app.onNode(isDialog())); app.runOnUiThread { vm.share(false) }; settle(); press("Close")

        // Naming things: a dialog of its own each.
        tap("Harp options"); press("Rename"); type("Lead"); press("Rename"); assertEquals("Lead", vm.project.tracks[0].name)
        tap("Lead options"); press("New folder…"); type("Group"); press("Create"); assertEquals("Group", vm.project.stacks[0].name)
        tap("Project menu"); press("Projects"); tap("Save this project as a template"); type("Own"); press("Save"); press("Close")
        tap("Project menu"); press("Projects"); picture("$size-projects", app.onNode(isDialog())); tap("New project from a template"); press("Orchestra")
        assertEquals(13, vm.project.tracks.size); assertEquals(Instrument.Flute, vm.project.tracks[0].instrument)
        picture("$size-orchestra")
    }
    @Test fun `unfolded, sounds, sharing and templates`() = everyday("unfolded")
    @Test @Config(qualifiers = "w384dp-h832dp-xhdpi") fun `folded, sounds, sharing and templates`() = everyday("folded")
}
