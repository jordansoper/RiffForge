package com.riffforge

import com.riffforge.platform.*
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import com.riffforge.ui.theme.RiffForgeTheme
import org.junit.Assert.*
import org.junit.Test

/** The page of RiffForge-fex. What it measures is tried by fex/test.sh, on a real processor. */
class FexTestTest : AppTest() {
    private fun reading(gaps: Double = 0.0, nearly: Double = 41.0) = BenchReading(doubleArrayOf(600.0, 300000.0, gaps, 0.0, 0.0, 48000.0, 96.0, 192.0, 1.0, 6.2, 18.0, 27.0, 64.0, 6.0, 11.0, 40.0, 25.0, nearly, 88.0, 1.0))

    @Test fun `the app itself has none of it`() {
        assertNull(PluginPrograms.file); assertTrue(PluginPrograms.formats.isEmpty())
        tap("Project menu"); app.onNodeWithText("Windows plug-in test…").assertDoesNotExist()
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
    @Test fun `paths are given as Windows has them`() {
        assertEquals("Z:\\data\\a b\\c.vst3", Wine.windows("/data/a b/c.vst3")); assertEquals("clap", Wine.windows("clap"))
    }
}
