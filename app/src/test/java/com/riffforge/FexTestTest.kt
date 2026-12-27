package com.riffforge

import com.riffforge.platform.*
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import com.riffforge.ui.theme.RiffForgeTheme
import org.junit.Assert.*
import org.junit.Test

/** The page of RiffForge-fex. What it measures is tried by fex/test.sh, on a real processor. */
class FexTestTest : AppTest() {
    private fun reading(gaps: Double = 0.0, nearly: Double = 41.0) = BenchReading(doubleArrayOf(600.0, 300000.0, gaps, 0.0, 0.0, 48000.0, 96.0, 192.0, 1.0, 6.2, 18.0, 27.0, 64.0, 6.0, 11.0, 40.0, 25.0, nearly, 88.0, 1.0))

    @Test fun `the app itself has none of it`() {
        assertNull(PluginPrograms.file); assertTrue(PluginPrograms.formats.isEmpty())
        tap("Project menu"); app.onNodeWithText("Windows plug-ins…").assertDoesNotExist()
    }
    @Test fun `it judges as the plan says`() {
        assertTrue(FexTest.verdict(reading()).all { it.second })
        assertEquals(listOf(false, true, true), FexTest.verdict(reading(gaps = 1.0)).map { it.second })
        assertEquals(listOf(true, false, true), FexTest.verdict(reading(nearly = 50.0)).map { it.second })
    }
    @Test fun `the page shows what was measured`() {
        try {
            app.activity.runOnUiThread { FexTest.reading = reading(gaps = 2.0); FexTest.over = true; app.activity.setContent { RiffForgeTheme { FexDialog {} } } }
            settle()
            app.onNodeWithText("✗ No gaps").assertExists(); app.onNodeWithText("✓ Less than half of the time for each block").assertExists(); app.onNodeWithText("Copy the report").assertExists()
            picture("fex test", app.onNode(isDialog()))
        } finally { FexTest.reading = null; FexTest.over = false }
    }
    @Test fun `windows float over the app and are touched`() {
        val w = WineScreen.Window(1).apply { left = 100; top = 60; width = 200; height = 120
            picture = android.graphics.Bitmap.createBitmap(200, 120, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.rgb(200, 90, 40)) } }
        var below = 0
        try {
            app.activity.runOnUiThread { WineScreen.windows += w; app.activity.setContent { RiffForgeTheme { WithWindows { Box(Modifier.fillMaxSize().clickable { below++ }) } } } }
            settle()
            val shown = app.onNodeWithContentDescription("Window of a Windows program")
            fun said() = generateSequence { WineScreen.words.poll() }.filter { !it.startsWith("move") }.toList()
            said()
            shown.performTouchInput { down(center); advanceEventTime(50); up() }; app.waitForIdle()
            assertEquals(listOf("down 200 120", "up 200 120"), said())
            shown.performTouchInput { down(center) }; app.mainClock.advanceTimeBy(700); shown.performTouchInput { up() }; app.waitForIdle()
            assertEquals(listOf("down 200 120", "up 200 120", "right 200 120"), said())
            assertEquals("what is below was touched", 0, below)
            app.onNodeWithContentDescription("Type into the Windows program").performClick(); settle()
            app.onNode(hasSetTextAction()).performTextInput("Abc"); app.waitForIdle()
            assertEquals(listOf("text Abc"), said())
            app.onNode(hasSetTextAction()).performTextClearance(); app.waitForIdle()
            assertEquals(listOf("key 8"), said())
            picture("fex window")
        } finally { WineScreen.windows.clear(); WineScreen.words.clear() }
    }
    @Test fun `it reads what the test of drawing says`() {
        assertEquals(Wine.Draws("zink Vulkan 1.3(Xclipse)", "4.6 (Core Profile) Mesa", 4.5), Wine.draws("zink Vulkan 1.3(Xclipse)|4.6 (Core Profile) Mesa|4.5\n"))
        assertNull(Wine.draws("")); assertNull(Wine.draws("none"))
    }
    @Test fun `paths are given as Windows has them`() {
        assertEquals("Z:\\data\\a b\\c.vst3", Wine.windows("/data/a b/c.vst3")); assertEquals("clap", Wine.windows("clap"))
    }
}
