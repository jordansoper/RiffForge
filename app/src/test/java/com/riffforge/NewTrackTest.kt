package com.riffforge

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import com.riffforge.model.EffectType
import com.riffforge.model.Instrument
import com.riffforge.ui.DawViewModel
import org.junit.Assert.*
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.*
import org.robolectric.util.ReflectionHelpers
import java.io.File

/** Stands in for the audio engine, which has its own tests: calls do nothing, and every knob runs from 0.01 to 1. */
@Implements(className = "com.riffforge.audio.NativeEngine", isInAndroidSdk = false)
class SilentEngine {
    @Implementation fun fxRanges(out: FloatArray) { for (i in out.indices) out[i] = listOf(0.01f, 1f, 0.5f)[i % 3] }
    companion object {
        /** Creates the object without loading the library. */
        @JvmStatic @Implementation fun __staticInitializer__() {
            val type = Class.forName("com.riffforge.audio.NativeEngine", false, Thread.currentThread().contextClassLoader)
            ReflectionHelpers.setStaticField(type, "INSTANCE", ReflectionHelpers.callConstructor(type))
        }
    }
}

/** The real app, from first launch. Pictures of it go to build/screens. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], shadows = [SilentEngine::class], instrumentedPackages = ["com.riffforge.audio"], qualifiers = "w840dp-h960dp-xhdpi")
class NewTrackTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()
    private val vm get() = ViewModelProvider(app.activity)[DawViewModel::class.java]

    // The playhead is polled on every frame, so the app is never idle: time moves only when told to.
    @Before fun start() { app.mainClock.autoAdvance = false; settle() }
    /** AndroidX keeps the first application it sees, which would open the last test's files. */
    @After fun forget() = ReflectionHelpers.setStaticField(ViewModelProvider.AndroidViewModelFactory::class.java, "_instance", null)
    private fun settle() = app.mainClock.advanceTimeBy(600)
    private fun tap(text: String) { app.onNode(hasContentDescription(text) or hasText(text)).performSemanticsAction(SemanticsActions.OnClick); settle() }
    private fun press(text: String) { app.onNodeWithText(text).performClick(); settle() }
    private fun picture(name: String, of: SemanticsNodeInteraction = app.onAllNodes(isRoot())[0]) {
        val file = File("build/screens/$name.png").apply { parentFile!!.mkdirs() }
        file.outputStream().use { of.captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun walkThrough(size: String) {
        app.onNodeWithText("New track").assertExists()
        assertTrue(vm.project.tracks.isEmpty())
        app.onNodeWithText("Plug-ins: empty channel strip").assertExists()
        picture("$size-dialog", app.onNode(isDialog()))
        press("Create")
        app.onNodeWithText("New track").assertDoesNotExist()
        assertEquals(listOf("Electric Guitar" to 0), vm.project.tracks.map { it.name to it.effects.size })

        app.onNodeWithContentDescription("Add track").performClick(); settle()
        tap("Drum Kit"); tap("Plug-in Compressor"); tap("Plug-in Reverb"); tap("More tracks")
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
        tap("Plug-in Amp"); tap("Grand Piano")
        app.onNodeWithText("Plug-ins: empty channel strip").assertExists()
        press("Cancel")
        assertTrue(vm.project.tracks.isEmpty())
    }
}
