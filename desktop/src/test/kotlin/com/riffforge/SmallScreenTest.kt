package com.riffforge

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.Density
import com.riffforge.model.*
import com.riffforge.platform.Host
import com.riffforge.ui.*
import com.riffforge.ui.theme.RiffForgeTheme
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/** Dialogs with a text field on screens they fill, where Robolectric cannot show them. */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class)
class SmallScreenTest {
    private fun folder(name: String, size: Size) = runSkikoComposeUiTest(size, Density(2f)) {
        System.setProperty("riffforge.home", File(System.getProperty("riffforge.tests"), "small ${System.nanoTime()}").path)
        val vm = runOnUiThread { DawViewModel(Host()) }
        runOnUiThread { vm.addingTrack = false; vm.edit { p -> (1..12).fold(p) { q, _ -> q.addTrack(Instrument.Guitar) } } }
        setContent { RiffForgeTheme { StackDialog(vm, null, StackKind.Folder) {} } }
        waitForIdle()
        onNode(hasSetTextAction()).performTextInput("Rhythm")
        onNodeWithContentDescription("Put Electric Guitar 12 in it").performScrollTo().performClick()
        waitForIdle()
        onNodeWithText("Rhythm").assertIsDisplayed(); onNodeWithContentDescription("Put Electric Guitar 12 in it").assertIsDisplayed()
        File(System.getProperty("riffforge.pictures")).run { mkdirs(); ImageIO.write(onAllNodes(isRoot()).let { it[it.fetchSemanticsNodes().size - 1] }.captureToImage().toAwtImage(), "png", File(this, "$name.png")) }
        onNodeWithText("Create").assertIsDisplayed().performClick(); waitForIdle()
        runOnUiThread { assertEquals("Rhythm", vm.project.stacks.single().name); assertEquals(listOf("Electric Guitar 12"), vm.project.members(vm.project.stacks[0]).map { it.name }) }
    }

    @Test fun foldedUpright() = folder("small-folder-upright", Size(768f, 1664f))
    @Test fun foldedOnItsSide() = folder("small-folder-side", Size(1664f, 768f))
}
