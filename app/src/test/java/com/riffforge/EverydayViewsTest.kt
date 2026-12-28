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
        instrument("Strings", "Harp"); press("Create")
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
        tap("Project menu"); press("Projects"); tap("More for this project"); press("Save as template…"); type("Own"); press("Save"); press("Close")
        tap("Project menu"); press("Projects"); picture("$size-projects", app.onNode(isDialog())); tap("New project from"); press("Template…"); press("Orchestra")
        assertEquals(13, vm.project.tracks.size); assertEquals(Instrument.Flute, vm.project.tracks[0].instrument)
        picture("$size-orchestra")
    }
    @Test fun `any project is renamed where it is listed`() {
        fun listed(f: () -> Boolean) { val end = System.nanoTime() + 5_000_000_000L; while (!f()) { assertTrue("in time", System.nanoTime() < end); Thread.sleep(10); settle() } }
        press("Create"); val first = vm.currentProjectId
        app.runOnUiThread { vm.renameProject("First"); vm.newProject(); vm.renameProject("Second"); vm.addingTrack = false }; settle()
        tap("Project menu"); press("Projects"); listed { vm.projects.map { it.name }.toSet() == setOf("First", "Second") }
        val was = vm.projects.single { it.id == first }.modified
        tap("Rename First"); type("Night drive"); press("Rename"); listed { vm.projects.any { it.name == "Night drive" } }
        assertEquals("Second", vm.project.name); assertEquals(was, vm.projects.single { it.id == first }.modified)
        tap("Rename Second"); type("Day drive"); press("Rename"); assertEquals("Day drive", vm.project.name)
        listed { vm.projects.any { it.name == "Day drive" } }; settle(); app.onNode(hasText("Day drive") and hasAnyAncestor(isDialog())).assertExists(); picture("projects-renamed", app.onNode(isDialog()))
        app.runOnUiThread { vm.openProject(first) }; settle()
        assertEquals("Night drive", vm.project.name); assertEquals(1, vm.project.tracks.size)
    }

    @Test fun `unfolded, sounds, sharing and templates`() = everyday("unfolded")
    @Test @Config(qualifiers = "w384dp-h832dp-xhdpi") fun `folded, sounds, sharing and templates`() = everyday("folded")
}
