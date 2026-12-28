package com.riffforge

import android.app.Application
import androidx.compose.ui.test.*
import androidx.test.core.app.ApplicationProvider
import com.riffforge.model.*
import com.riffforge.ui.*
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.annotation.Config
import java.io.File

/** The bar above the fretboard: favourites, a menu for each kind of technique, and where the rest went. */
abstract class TechniqueMenus(private val size: String) : AppTest() {
    protected fun guitar(of: Instrument = Instrument.Guitar) {
        app.runOnUiThread { vm.addingTrack = false; vm.edit { Project().addTrack(of, "Guitar") }; vm.selectTrack(vm.project.tracks[0].id); vm.pane = Pane.Play; vm.tracksShown = false }; settle()
    }
    protected fun has(description: String) = app.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty()
    /** The window of a menu goes a moment after the menu does. */
    protected fun assertClosed() { app.waitForIdle(); app.onAllNodes(isPopup()).fetchSemanticsNodes(); settle(); app.onNode(isPopup()).assertDoesNotExist() }
    protected fun menu(name: String) = picture("$size-$name", app.onNode(isPopup()))

    @Test fun `techniques are chosen from favourites and menus`() {
        guitar(); picture("$size-techniques")
        tap("Palm mute"); assertEquals(Articulation.PalmMute, vm.articulation)
        // A favourite is set at once, and its menu closes.
        tap("Vibrato: None"); tap("Vibrato: Wide"); assertEquals(Vibrato.Wide, vm.expression.vibrato); assertClosed()
        // Several can be set in a menu while it is open.
        tap("Pitch techniques"); tap("Whammy: Dive"); tap("Bend: Bend"); tap("By: ½ step"); menu("pitch")
        assertEquals(Whammy.Dive, vm.expression.whammy); assertEquals(1f, vm.expression.bendBy, 0f); assertEquals(Bend.Up, vm.expression.bend)
    }

    @Test fun `striking a note differently closes the menu, and clearing sets everything back`() {
        guitar()
        tap("Attack techniques"); tap("Pinch harmonic"); assertEquals(Articulation.Pinch, vm.articulation); assertClosed()
        app.onNodeWithText("Attack: Pinch ▾").assertExists()
        app.runOnUiThread { vm.changeExpression { it.copy(rake = true, letRing = true) } }; settle(); app.onNodeWithText("Strum: 2 on ▾").assertExists()
        tap("Clear techniques"); assertEquals(Articulation.Open, vm.articulation); assertEquals(Expression(), vm.expression); assertFalse(has("Clear techniques"))
    }

    @Test fun `favourites are chosen and kept`() {
        guitar(); assertFalse(has("Rake"))
        tap("Strum techniques"); tap("Edit favourites"); tap("Favourite: Rake"); menu("favourites"); tap("Edit favourites")
        assertEquals(Skill.Rake, vm.favourites.skills.last())
        val file = File(ApplicationProvider.getApplicationContext<Application>().filesDir, "techniques.json")
        assertTrue(file.readText(), "Rake" in file.readText())
        app.runOnUiThread { vm.toggleFavourite(Skill.Rake) }; settle(); assertFalse(Skill.Rake in vm.favourites.skills)
        // One that this version does not know is passed over.
        assertEquals(listOf(Skill.Tap), FavouriteSkills(listOf("Whistle", "Tap", "Tap")).skills)
    }

    @Test fun `the surface, tuning and wheels are in the menu of the instrument`() {
        guitar(); assertFalse(has("Tuning: Standard E"))
        tap("Instrument setup"); assertTrue(has("Tuning: Standard E")); assertTrue(has("Pitch and mod wheels")); repeat(2) { tap("Pitch and mod wheels") }; menu("setup")
        tap("Switch to keyboard"); assertClosed(); assertTrue(has("Piano keyboard")); assertTrue(has("Attack techniques")); assertFalse(has("Power chord"))
        tap("Instrument setup"); tap("Switch to fretboard"); assertClosed(); assertTrue(has("Fretboard")); assertTrue(has("Power chord"))
        tap("Instrument setup"); tap("Tuning: Standard E"); tap("Drop D  (D2 A2 D3 G3 B3 E4)"); assertEquals("Drop D", vm.track!!.currentTuning.name)
    }

    @Test fun `clearing selected notes is one step`() {
        guitar(); val id = vm.trackId!!
        app.runOnUiThread { vm.edit { it.addNote(id, Note(0, 0.0, 1.0, 45, articulation = Articulation.PalmMute, expression = Expression(letRing = true))) }; val r = vm.project.tracks[0].regions[0]; vm.selectRegion(r.id); vm.selectNotes { true }; vm.pane = Pane.Roll }; settle()
        picture("$size-techniques-editor")
        tap("Clear techniques"); val note = { vm.project.tracks[0].regions[0].notes.single() }
        assertEquals(Articulation.Open, note().articulation); assertEquals(Expression(), note().expression)
        app.runOnUiThread { vm.undo() }; settle(); assertEquals(Articulation.PalmMute, note().articulation); assertTrue(note().expression.letRing)
    }

    @Test fun `a bass has no power chords`() { guitar(Instrument.Bass); assertTrue(has("Pitch techniques")); assertFalse(has("Power chord")) }
}

@Config(qualifiers = "w940dp-h840dp-xhdpi")
class TechniqueMenusTest : TechniqueMenus("wide")

@Config(qualifiers = "w384dp-h800dp-xhdpi")
class TechniqueMenusPhoneTest : TechniqueMenus("phone")
