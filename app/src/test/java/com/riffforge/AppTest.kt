package com.riffforge

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import com.riffforge.ui.DawViewModel
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.*
import org.robolectric.util.ReflectionHelpers
import java.io.File

/** Stands in for the audio engine, which has its own tests: calls do nothing, and every knob runs from 0.01 to 1. */
@Implements(className = "com.riffforge.audio.NativeEngine", isInAndroidSdk = false)
class SilentEngine {
    @Implementation fun fxRanges(out: FloatArray) { for (i in out.indices) out[i] = listOf(0.01f, 1f, 0.5f)[i % 3] }
    @Implementation fun isPlaying() = playing
    @Implementation fun position() = position
    @Implementation fun loadSample(path: String): String? = null
    @Implementation fun waveform(path: String) = wave
    @Implementation fun transients(path: String) = hits
    @Implementation fun pitches(path: String) = pitch
    @Implementation fun renderFlex(path: String, name: String, plan: DoubleArray): String? { flexed += name; return null }
    companion object {
        /** What there is to hear in every audio file. */
        @Volatile var wave: FloatArray? = null
        @Volatile var hits: DoubleArray? = null
        @Volatile var pitch: FloatArray? = null
        val flexed: MutableList<String> = java.util.Collections.synchronizedList(ArrayList())
        /** Where the song is, for a test that plays or records. */
        @Volatile var playing = false
        @Volatile var position = 0.0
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
abstract class AppTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()
    protected val vm get() = ViewModelProvider(app.activity)[DawViewModel::class.java]

    // The playhead is polled on every frame, so the app is never idle: time moves only when told to.
    @Before fun start() { app.mainClock.autoAdvance = false; settle() }
    /** AndroidX keeps the first application it sees, which would open the last test's files. */
    @After fun forget() { SilentEngine.playing = false; SilentEngine.position = 0.0; SilentEngine.wave = null; SilentEngine.flexed.clear(); ReflectionHelpers.setStaticField(ViewModelProvider.AndroidViewModelFactory::class.java, "_instance", null) }
    protected fun settle() = app.mainClock.advanceTimeBy(600)
    protected fun tap(text: String) { app.onNode(hasContentDescription(text) or hasText(text)).performSemanticsAction(SemanticsActions.OnClick); settle() }
    protected fun press(text: String) { app.onNodeWithText(text).performClick(); settle() }
    protected fun picture(name: String, of: SemanticsNodeInteraction = app.onAllNodes(isRoot())[0]) {
        val file = File("build/screens/$name.png").apply { parentFile!!.mkdirs() }
        file.outputStream().use { of.captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
