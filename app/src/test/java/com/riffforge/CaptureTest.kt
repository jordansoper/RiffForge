package com.riffforge

import com.riffforge.model.*
import com.riffforge.storage.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class CaptureTest {
    @Test fun `metadata is read when present and optional when not`() {
        val i = parseCaptureInfo("""{"architecture":"LSTM","sample_rate":48000,"metadata":{"name":"x","gear_make":"Acme","gear_model":"100","gear_type":"amp_cab","tone_type":"hi_gain","modeled_by":null}}""")
        assertEquals("Acme 100 · hi gain", i.summary); assertEquals(true, i.includesCabinet); assertEquals(48000.0, i.sampleRate!!, 0.0)
        val bare = parseCaptureInfo("""{"architecture":"WaveNet"}""")
        assertEquals("", bare.summary); assertNull(bare.includesCabinet); assertNull(bare.sampleRate)
        assertThrows(IllegalArgumentException::class.java) { parseCaptureInfo("{}") }
    }

    @Test fun `presets only use bundled captures and fit the engine`() {
        val bundled = File("src/main/assets/captures").list()!!.toSet()
        ChainPresets.flatMap { it.effects }.mapNotNull { it.capture }.forEach { assertTrue(it in bundled) }
        assertTrue(ChainPresets.all { it.effects.size <= MaxInserts })
        bundled.forEach { parseCaptureInfo(File("src/main/assets/captures", it).readText()) }
    }

    @Test fun `projects saved by 0_2 still open`() {
        val old = encodeProject(demoProject())
        assertFalse("capture" in old || "tuning" in old)  // defaults are omitted, so this is the old format
        assertEquals(demoProject(), decodeProject(old))
    }
}
