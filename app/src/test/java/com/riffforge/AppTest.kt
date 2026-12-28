package com.riffforge

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import com.riffforge.model.Articulation
import com.riffforge.ui.DawViewModel
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.*
import org.robolectric.util.ReflectionHelpers
import java.io.File

/** Smallest, largest and default of every SynthParam, read from the engine's source. */
fun synthTable(): List<List<Float>> = File("src/main/cpp/core/Synth.cpp").readText().substringAfter("kSynthRanges = {{").substringBefore("}};").lines().filterNot { it.trim().startsWith("//") }
    .joinToString("").let { t -> Regex("\\{([^{}]*)\\}").findAll(t).map { m -> m.groupValues[1].split(",").map { it.trim().toFloat() } }.toList() }

/** Stands in for the audio engine, which has its own tests: calls do nothing, and every knob runs from 0.01 to 1. */
@Implements(className = "com.riffforge.audio.NativeEngine", isInAndroidSdk = false)
class SilentEngine {
    @Implementation fun wavetable(table: Int, position: Float, out: FloatArray) { for (i in out.indices) out[i] = kotlin.math.sin(6.2832f * (i / 256f + position * kotlin.math.sin(6.2832f * i / 256f) / 3)) }
    @Implementation fun spectrum(out: FloatArray) { heard?.invoke()?.let { it.copyInto(out) } }
    @Implementation fun fxRanges(out: FloatArray) { for (i in out.indices) out[i] = listOf(0.01f, 1f, 0.5f)[i % 3] }
    /** The real ones. */
    @Implementation fun synthRanges(out: FloatArray) { synthTable().flatten().forEachIndexed { i, v -> out[i] = v } }
    @Implementation fun setDrum(target: Long, track: Int, note: Int, kit: Int, piece: Int, mute: Boolean, values: FloatArray?) { if (values == null) drums -= track to note else drums[track to note] = Triple(kit, piece, mute) to values.toList() }
    @Implementation fun noteOn(track: Int, note: Int, velocity: Float, articulation: Int, technique: FloatArray): Boolean { struck += note; how += Articulation.entries[articulation]; return true }
    @Implementation fun noteOff(track: Int, note: Int): Boolean { lifted += note; return true }
    @Implementation fun isPlaying() = playing
    @Implementation fun setMetronome(on: Boolean) { clicking = on }
    @Implementation fun setClick(level: Float, sound: Int, division: Int, accent: Boolean) { click = listOf(level, sound, division, accent) }
    @Implementation fun setRouting(target: Long, track: Int, bus: Int, sends: FloatArray) { if (target == 0L) routed[track] = sends.toList() }
    @Implementation fun position() = position
    @Implementation fun loadSample(path: String, notes: Boolean): String? = null
    @Implementation fun waveform(path: String) = wave
    @Implementation fun transients(path: String) = hits
    @Implementation fun pitches(path: String) = pitch
    @Implementation fun renderFlex(path: String, name: String, plan: DoubleArray): String? { flexed += name; return null }
    @Implementation fun setInput(on: Boolean, channels: Int): Boolean { opened = channels; return true }
    @Implementation fun play(position: Double, countIn: Double, record: Boolean, recordFrom: Double, recordTo: Double): Boolean { played = listOf(position, countIn, recordFrom, recordTo); return true }
    @Implementation fun record(from: Double, to: Double): Boolean { along += from to to; return true }
    @Implementation fun setRate(to: Double) { rate = to }
    @Implementation fun startRecording(paths: Array<String>, inputs: IntArray): String? { paths.forEachIndexed { i, p -> File(p).writeBytes(ByteArray(44 + 4 * 48000 * recorded * if (inputs[i] and 256 != 0) 2 else 1)) }; taken = inputs.toList(); return null }
    @Implementation fun createOffline() = 1L
    /** Only channel 0 makes a sound. */
    @Implementation fun renderOffline(handle: Long, path: String, start: Double, seconds: Double, tail: Boolean, bits: Int, channels: IntArray, files: Array<String>, peaks: FloatArray): String? {
        rendered = path to channels.toList()
        files.forEachIndexed { i, f -> File(f).run { if (name == "bounce.part") writeBytes(ByteArray(44 + 3 * 48000 * 8).also { it[22] = 2 }) else writeText("$bits") }; peaks[i] = if (channels[i] == 0) 1.5f else 0f }
        return null
    }
    companion object {
        /** The file for the mix and the channels of the last export. */
        @Volatile var rendered: Pair<String, List<Int>>? = null
        /** What the last start of playback asked for, and how many seconds a recording lasts. */
        @Volatile var played = emptyList<Double>()
        @Volatile var recorded = 0
        /** What was to be recorded while the song plays, and how fast time goes. */
        val along = java.util.concurrent.CopyOnWriteArrayList<Pair<Double, Double>>()
        @Volatile var rate = 1.0
        @Volatile var clicking = false
        /** What the spectrum shows. */
        @Volatile var heard: (() -> FloatArray)? = null
        @Volatile var click = emptyList<Any>()
        /** The levels each channel is sent to the buses with. */
        val routed: MutableMap<Int, List<Float>> = java.util.concurrent.ConcurrentHashMap<Int, List<Float>>()
        /** The inputs that were recorded last, and how many were opened. */
        @Volatile var taken = emptyList<Int>()
        @Volatile var opened = 0
        /** What there is to hear in every audio file. */
        @Volatile var wave: FloatArray? = null
        @Volatile var hits: DoubleArray? = null
        @Volatile var pitch: FloatArray? = null
        /** The pieces of kits that were set, by channel and key, and every note played by hand. */
        val drums: MutableMap<Pair<Int, Int>, Pair<Triple<Int, Int, Boolean>, List<Float>>> = java.util.concurrent.ConcurrentHashMap<Pair<Int, Int>, Pair<Triple<Int, Int, Boolean>, List<Float>>>()
        val struck: MutableList<Int> = java.util.Collections.synchronizedList(ArrayList())
        val lifted: MutableList<Int> = java.util.Collections.synchronizedList(ArrayList())
        /** How each of them was. */
        val how: MutableList<Articulation> = java.util.Collections.synchronizedList(ArrayList())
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
    @After fun forget() { SilentEngine.playing = false; SilentEngine.position = 0.0; SilentEngine.along.clear(); SilentEngine.rate = 1.0; SilentEngine.wave = null; SilentEngine.flexed.clear(); SilentEngine.struck.clear(); SilentEngine.how.clear(); SilentEngine.lifted.clear(); SilentEngine.routed.clear(); ReflectionHelpers.setStaticField(ViewModelProvider.AndroidViewModelFactory::class.java, "_instance", null) }
    protected fun settle() = app.mainClock.advanceTimeBy(600)
    protected fun tap(text: String) { app.onNode(hasContentDescription(text) or hasText(text)).performSemanticsAction(SemanticsActions.OnClick); settle() }
    protected fun press(text: String) { app.onNodeWithText(text).performClick(); settle() }
    /** Chooses one for a new track. */
    protected fun instrument(family: String, name: String) { tap("Choose instrument"); tap(family); tap(name) }
    /** The rows of the menu that is open, which cannot be pictured, and whether all of it fits the screen without scrolling. */
    protected fun menuRows(): Pair<List<String>, Boolean> {
        val rows = app.onAllNodes(hasClickAction() and hasAnyAncestor(isPopup())).fetchSemanticsNodes()
        val text = rows.map { n -> n.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)?.joinToString("") { it.text }.orEmpty() }
        return text to rows.all { it.boundsInWindow.height >= 44 * app.density.density }
    }
    protected fun picture(name: String, of: SemanticsNodeInteraction = app.onAllNodes(isRoot())[0]) {
        val file = File("build/screens/$name.png").apply { parentFile!!.mkdirs() }
        file.outputStream().use { of.captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
