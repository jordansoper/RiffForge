package com.riffforge

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.Density
import com.riffforge.audio.AudioController
import com.riffforge.audio.Guests
import com.riffforge.model.*
import com.riffforge.platform.Host
import com.riffforge.platform.PluginPrograms
import com.riffforge.storage.FoundPlugin
import com.riffforge.storage.PluginList
import com.riffforge.storage.PluginShelf
import com.riffforge.ui.*
import com.riffforge.ui.theme.RiffForgeTheme
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import kotlin.math.abs
import kotlin.math.sqrt

/** Plug-ins from other makers, with those of cpp/guest/tests: one lets sound through 64 samples late, the other plays a sine as well. */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class)
class GuestTest {
    private val home = File(System.getProperty("riffforge.tests"), "Gäste ${System.nanoTime()}").apply { mkdirs() }
    private val vm by lazy { ui { System.setProperty("riffforge.home", home.path); DawViewModel(Host()).also { it.addingTrack = false } } }

    private fun <T> ui(f: () -> T): T { var r: Result<T>? = null; if (SwingUtilities.isEventDispatchThread()) return f(); SwingUtilities.invokeAndWait { r = runCatching(f) }; return r!!.getOrThrow() }
    private fun until(what: String, seconds: Int = 20, f: () -> Boolean) { val end = System.nanoTime() + seconds * 1_000_000_000L; while (!ui(f)) { assertTrue("in time: $what", System.nanoTime() < end); Thread.sleep(10) } }

    private fun found(): List<FoundPlugin> {
        vm; ui { Guests.scan() }; until("scan") { Guests.scanning.value == null && Guests.list.value.scanned }
        return Guests.list.value.files.flatMap { it.found }
    }
    private fun of(format: PluginFormat, plays: Boolean) = found().first { it.format == format && it.plays == plays }
    private fun live(t: Long) = Guests.live.value.values.single { it.name.startsWith("Test") && Guests.live.value.entries.any { e -> e.value === it && e.key.channel == t } }
    private fun slot(t: Long) = vm.project.track(t)!!.effects.single { it.hosted != null }
    private fun running(t: Long) = until("running") { Guests.live.value.any { it.key.channel == t && it.value.status.value == Guests.Status.Running && it.value.params.value.isNotEmpty() } && slot(t).hosted!!.let { it.state != null && it.knobs.isNotEmpty() } }

    private fun export(p: Project): FloatArray {
        val f = File(home, "out.wav"); assertNull(AudioController.Export().run(p, f, 0.0, 4.0, false, 32))
        val b = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN); b.position(44)
        return FloatArray(b.remaining() / 8) { val l = b.float; b.float; l }
    }
    private fun level(x: FloatArray, from: Int = 0, to: Int = x.size) = sqrt((from until to).sumOf { x[it].toDouble() * x[it] } / (to - from))

    /** A track with a note of A from the first beat to the third. */
    private fun track(i: Instrument): Long = ui {
        vm.edit { it.copy(tracks = emptyList()).addTrack(i) }; val id = vm.project.tracks[0].id
        vm.selectTrack(id); vm.edit { p -> p.updateTrack(id) { it.copy(regions = listOf(Region(5000, 0.0, 4.0, notes = listOf(Note(5001, 1.0, 2.0, 69, 1f))))) } }
        id
    }

    @Test fun `they are found, and those that cannot be read are not in the way`() {
        val all = found()
        assertEquals(setOf("Test Gain" to false, "Test Tone" to true), all.filter { it.format == PluginFormat.Clap }.map { it.name to it.plays }.toSet())
        assertEquals(setOf("Test VST3 Gain" to false, "Test VST3 Tone" to true), all.filter { it.format == PluginFormat.Vst3 }.map { it.name to it.plays }.toSet())
        val bad = File(home, "bad").apply { mkdirs(); File(this, "broken.clap").writeText("no") }
        val shelf = PluginShelf(File(home, "list.json")); val looked = ArrayList<String>()
        val list = shelf.scan(PluginList(folders = listOf(bad.path)), false) { looked += it }
        assertNotNull(list.files.single { it.path.endsWith("broken.clap") }.error)
        shelf.save(list); assertEquals(list, shelf.load())
        looked.clear(); assertEquals(list, shelf.scan(shelf.load(), false) { looked += it }.let { n -> n.copy(files = n.files.map { f -> list.files.find { it.path == f.path } ?: f }) }); assertTrue("$looked", looked.none { ".clap" in it || ".vst3" in it })
        if ("Mac" in System.getProperty("os.name")) {
            val units = all.filter { it.format == PluginFormat.Au }; println("${units.size} Audio Units: ${units.take(5).map { it.name }}")
            assertTrue(units.any { it.id.isNotEmpty() && !it.plays })
        }
    }

    @Test fun `the program runs from a package that lost its mark`() {
        val real = PluginPrograms.file!!; val packed = File(home, "packed").apply { mkdirs() }.let { real.copyTo(File(it, real.name)) }; packed.setExecutable(false)
        val run = PluginPrograms.runnable(packed, File(home, "own"))!!; assertTrue(run.canExecute())
        assertEquals(run, PluginPrograms.runnable(packed, File(home, "own")))
        val p = ProcessBuilder(run.path, "scan", "clap", File(System.getProperty("riffforge.plugins"), "riffforge-test.clap").path).start().apply { outputStream.close() }
        assertTrue(p.inputStream.bufferedReader().readText().startsWith("found\t")); assertNull(PluginPrograms.runnable(File(home, "none"), home))
    }

    @Test fun `one between a track and the mix is heard in time and in tune with its knobs`() {
        for (format in listOf(PluginFormat.Clap, PluginFormat.Vst3)) {
            val f = of(format, false); val id = track(Instrument.Lead)
            val dry = export(vm.project); assertTrue(level(dry) > 0.005)
            ui { vm.addPlugin(f, false) }; running(id)
            assertEquals(64, live(id).latency.value); assertEquals("Gain", slot(id).hosted!!.knobs[0]!!.name)
            val same = export(vm.project)
            val off = dry.indices.maxOf { abs(dry[it] - same[it]) }; println("$format differs by at most $off"); assertTrue("$off", off < 1e-4f)
            ui { vm.setControl(vm.project.track(id)!!, slot(id).type to 0, 0.25f, "knob") }
            val half = export(vm.project); assertEquals("$format", 0.5, level(half) / level(dry), 0.02)
            // Up during the note.
            ui { vm.edit { p -> p.updateTrack(id) { it.withAutomation(slot(id).type to 0, listOf(AutomationPoint(0.0, 0f), AutomationPoint(4.0, 1f))) } } }
            val rising = export(vm.project); assertTrue(level(rising, 26000, 34000) < 0.8 * level(rising, 60000, 70000))
            ui { vm.edit { it.copy(tracks = emptyList()) } }; until("gone") { Guests.live.value.isEmpty() }
        }
    }

    /** Apple's own, which every Mac has. */
    @Test fun `Audio Units play and change sound`() {
        if ("Mac" !in System.getProperty("os.name")) return
        val units = found().filter { it.format == PluginFormat.Au }; fun unit(name: String) = units.firstOrNull { name in it.name } ?: error("No $name in ${units.map { it.name }}")
        val id = track(Instrument.Lead); val dry = export(vm.project)
        ui { vm.addPlugin(unit("AULowpass"), false) }; until("running") { Guests.live.value.values.any { it.status.value == Guests.Status.Running } && slot(id).hosted!!.let { it.state != null && it.knobs.isNotEmpty() } }
        ui { vm.setControl(vm.project.track(id)!!, slot(id).type to 0, 0f, "knob") }
        val dull = export(vm.project); assertTrue("${level(dry)} ${level(dull)}", level(dull) < 0.5 * level(dry))
        ui { vm.setEffects(id) { emptyList() }; vm.addPlugin(unit("DLSMusicDevice"), true) }; until("plays") { Guests.live.value.values.any { it.status.value == Guests.Status.Running } && slot(id).hosted!!.state != null }
        val x = export(vm.project); val first = x.indices.first { abs(x[it]) > 1e-3f }; assertTrue("$first", first in 23900..26000); assertTrue(level(x, 26000, 50000) > 1e-3)
        ui { vm.edit { it.copy(tracks = emptyList()) } }
    }

    @Test fun `one plays a track, on time`() = playsATrack(PluginFormat.Clap)
    @Test fun `one of the other kind does too`() = playsATrack(PluginFormat.Vst3)
    private fun playsATrack(format: PluginFormat) {
        val f = of(format, true); val id = track(Instrument.Lead)
        ui { vm.addPlugin(f, true) }; running(id)
        val t = vm.project.track(id)!!; assertEquals(Instrument.Plugin, t.instrument); assertEquals(f.name, t.player!!.label)
        val x = export(vm.project)
        val first = x.indices.first { abs(x[it]) > 1e-3f }; println("starts at $first"); assertTrue("$first", first in 24000..24040)
        val mid = x.copyOfRange(30000, 54000); assertEquals(220.0, (1 until mid.size).count { mid[it - 1] < 0 && mid[it] >= 0 }.toDouble(), 1.0)
        assertTrue(level(x, 74000, 90000) < 1e-5)
        // Another plays instead, and the effects after it stay.
        ui { vm.setEffects(id) { it + newEffect(EffectType.Eq) }; vm.addPlugin(f, true) }
        assertEquals(listOf(true, false), vm.project.track(id)!!.effects.map { it.hosted != null })
        // A chain does not take the player away.
        ui { vm.setTrack(null, id) { it.withChain(listOf(newEffect(EffectType.Delay))) } }; assertEquals(f.name, vm.project.track(id)!!.player!!.label)
        running(id)
        // Frozen, it rests. Unfrozen, it is back.
        ui { vm.freeze(listOf(id)) }; until("frozen") { vm.export == null && vm.project.track(id)!!.frozen != null }; until("rests") { Guests.live.value.isEmpty() }
        ui { vm.undo() }; running(id)
    }

    @Test fun `its settings are the project's, and other steps can be undone without them`() {
        val f = of(PluginFormat.Clap, false); val id = track(Instrument.Lead)
        ui { vm.addPlugin(f, false) }; running(id)
        val fresh = slot(id).hosted!!.state!!
        // A parameter turned past the knobs, as its own window would.
        ui { vm.setTrack(null, id) { it.withKnob(slot(id).type, 0, null) } }
        ui { vm.setTrack(null, id) { it.copy(name = "Later") } }
        ui { Guests.turn(live(id), live(id).params.value[0].id, 0.75f) }
        until("said") { slot(id).hosted!!.state != fresh }; val louder = slot(id).hosted!!.state
        until("shown") { live(id).params.value[0].text == "x 1.50" }
        ui { vm.undo() }; assertNotEquals("Later", vm.project.track(id)!!.name); assertEquals(louder, slot(id).hosted!!.state)
        ui { vm.undo() }; assertEquals("Gain", slot(id).hosted!!.knobs[0]!!.name); assertEquals(louder, slot(id).hosted!!.state)
        // It has them again after it fails and is started again.
        val l = live(id); ui { Guests.crash(l) }; until("stopped") { l.status.value == Guests.Status.Stopped }
        until("told") { vm.message?.contains("stopped working") == true }
        ui { Guests.restart(l) }; until("again") { l.status.value == Guests.Status.Running && l.params.value.isNotEmpty() }
        until("as it was") { l.params.value[0].text == "x 1.50" }
        // A knob that is undone turns back in the plug-in.
        ui { vm.setControl(vm.project.track(id)!!, slot(id).type to 0, 0.1f, "k") }; until("turned") { live(id).params.value[0].text == "x 0.20" }
        ui { vm.setControl(vm.project.track(id)!!, slot(id).type to 0, 0.4f, "j") }; until("turned") { live(id).params.value[0].text == "x 0.80" }
        ui { vm.undo() }; until("turned back") { live(id).params.value[0].text == "x 0.20" }
        // All of it goes with the project.
        ui { Guests.turn(live(id), live(id).params.value[0].id, 0.5f); vm.saveNow() }
        val kept = slot(id).hosted!!; assertNotEquals(louder, kept.state)
        ui { val p = vm.currentProjectId; vm.newProject(Project("Other")); assertTrue(Guests.live.value.isEmpty()); vm.openProject(p) }
        running(id); assertEquals(kept.state, slot(id).hosted!!.state)
        assertFalse("no file is named", File(home, "projects").walk().filter { it.isFile }.any { "riffforge-test" in it.readText() })
    }

    @Test fun `one goes to another track beside those there`() {
        val f = of(PluginFormat.Clap, false); val id = track(Instrument.Lead)
        ui { vm.addPlugin(f, false); vm.addPlugin(f, false); vm.edit { it.addTrack(Instrument.Pad) } }
        val other = vm.project.tracks[1].id; val (one, two) = vm.project.track(id)!!.effects
        assertNotEquals(one.type, two.type)
        ui { vm.edit { p -> p.updateTrack(id) { it.withAutomation(two.type to 0, listOf(AutomationPoint(0.0, 0.5f))) } }; vm.selectTrack(other); vm.addPlugin(f, false); vm.putEffect(vm.project.track(id)!!, two.type, vm.project.track(other)!!, true) }
        val there = vm.project.track(other)!!; assertEquals(2, there.effects.size); assertEquals(2, there.effects.map { it.type }.toSet().size)
        assertEquals(there.effects[1].type, there.automation.single().effect); assertEquals(1, vm.project.track(id)!!.effects.size)
        until("all run") { Guests.live.value.size == 3 && Guests.live.value.values.all { it.status.value == Guests.Status.Running } }
        ui { vm.edit { it.copy(tracks = emptyList()) } }; until("gone") { Guests.live.value.isEmpty() }
    }

    private fun pages(where: String, size: Size) = runSkikoComposeUiTest(size, Density(2f)) {
        fun picture(name: String) = File(System.getProperty("riffforge.pictures")).run { mkdirs(); ImageIO.write(onAllNodes(isRoot()).let { it[it.fetchSemanticsNodes().size - 1] }.captureToImage().toAwtImage(), "png", File(this, "$name-$where.png")) }
        val f = of(PluginFormat.Clap, true); val id = track(Instrument.Lead)
        ui { vm.addPlugin(f, true) }; running(id)
        setContent { RiffForgeTheme { PluginView(vm); vm.pluginList?.let { PluginBrowser(vm, it) { vm.pluginList = null } } } }; waitForIdle()
        onNodeWithContentDescription("Take Gain off the knobs").assertIsDisplayed(); picture("guest")
        onNodeWithContentDescription("Take Gain off the knobs").performClick(); waitForIdle(); assertNull(slot(id).hosted!!.knobs[0])
        onNodeWithContentDescription("Give Gain a knob").performClick(); waitForIdle(); assertEquals("Gain", slot(id).hosted!!.knobs[0]!!.name)
        val l = live(id); ui { Guests.crash(l) }; until("stopped") { l.status.value == Guests.Status.Stopped }; waitForIdle(); picture("guest-stopped")
        onNodeWithContentDescription("Start Test Tone again").performClick(); until("again") { l.status.value == Guests.Status.Running }
        ui { vm.pluginList = false }; mainClock.advanceTimeBy(1000); until("scan") { Guests.scanning.value == null }; waitForIdle(); picture("guest-list")
        onNodeWithText("Search by name, maker or kind").performTextInput("test gain"); waitForIdle()  // a Mac has many of its own
        onNodeWithContentDescription("Use Test Gain, CLAP").performClick(); waitForIdle(); assertEquals(listOf("Test Tone", "Test Gain"), vm.project.track(id)!!.effects.map { it.label })
        ui { vm.setEffects(id) { l -> l.map { it.copy(hosted = it.hosted!!.copy(id = "com.nobody.nothing", name = "Nothing")) } } }; waitForIdle(); onAllNodes(hasText("It is not on this computer", substring = true)).onFirst().assertExists(); picture("guest-missing")
        ui { vm.edit { it.copy(tracks = emptyList()) } }
    }
    @Test fun folded() = pages("folded", Size(768f, 1664f))
    @Test fun unfolded() = pages("unfolded", Size(1680f, 1300f))

    private fun choosing(where: String, size: Size) = runSkikoComposeUiTest(size, Density(2f)) {
        fun picture(name: String) = File(System.getProperty("riffforge.pictures")).run { mkdirs(); ImageIO.write(onAllNodes(isRoot()).let { it[it.fetchSemanticsNodes().size - 1] }.captureToImage().toAwtImage(), "png", File(this, "$name-$where.png")) }
        System.setProperty("riffforge.emulated", "yes")
        try {
            val gain = of(PluginFormat.Clap, false); ui { vm.edit { it.copy(tracks = emptyList()) } }; var open by mutableStateOf(true)
            setContent { RiffForgeTheme { PluginView(vm); if (open) NewTrackDialog(vm) { open = false }; if (vm.browsing) SoundBrowser(vm) { vm.browsing = false }; vm.pluginList?.let { PluginBrowser(vm, it) { vm.pluginList = null } } } }
            fun tap(about: String, which: Int = 0) { onAllNodesWithContentDescription(about)[which].performScrollTo().performClick(); waitForIdle() }
            waitForIdle(); tap("Choose instrument"); picture("kinds-native"); onNodeWithText("Guitars").assertExists()
            onNodeWithContentDescription("Kind Emulated (Windows)").performClick(); until("scan") { Guests.scanning.value == null }; waitForIdle(); picture("kinds-emulated")
            onNodeWithText("Guitars").assertDoesNotExist(); onNodeWithText("Test Gain").assertDoesNotExist()
            onNodeWithText("Test Tone").performClick(); waitForIdle(); onNodeWithText("Test Tone ▾").assertExists(); picture("kinds-chosen")
            // Each choice keeps its own, and only some players can play one.
            tap("Session Player: Bass Player"); tap("Choose instrument"); onNodeWithContentDescription("Kind Native").assertDoesNotExist(); onAllNodesWithText(Instrument.Bass.label).onLast().performClick(); waitForIdle()
            tap("MIDI: Software Instrument"); onNodeWithText("Test Tone ▾").assertExists()
            onNodeWithText("Create").performClick(); waitForIdle()
            val t = vm.project.tracks.single(); assertEquals("Test Tone", t.name); assertEquals("Test Tone", t.player!!.label); assertNull(vm.pluginList); assertEquals(1, t.effects.size)
            ui { vm.addPlugin(gain, false) }; waitForIdle()
            // The menu that adds an effect has both kinds too, and so do the sounds.
            tap("Add plug-in"); waitForIdle(); onNodeWithText("Dynamics").assertExists(); picture("kinds-menu")
            onNodeWithContentDescription("Kind Emulated (Windows)").performClick(); until("scan") { Guests.scanning.value == null }; waitForIdle(); onNodeWithText("Dynamics").assertDoesNotExist(); picture("kinds-menu-emulated")
            onAllNodesWithText("Test Gain").onLast().performClick(); waitForIdle(); assertEquals(3, vm.project.tracks.single().effects.size)
            tap("Change sound"); onNodeWithContentDescription("Kind Emulated (Windows)").performClick(); waitForIdle(); assertEquals(true, vm.pluginList); picture("kinds-instruments")
            onNodeWithContentDescription("Kind Native").performClick(); waitForIdle(); assertTrue(vm.browsing); assertNull(vm.pluginList)
            ui { vm.edit { it.copy(tracks = emptyList()) } }
        } finally { System.clearProperty("riffforge.emulated") }
    }
    @Test fun `native and emulated are apart, folded`() = choosing("folded", Size(768f, 1664f))
    @Test fun `native and emulated are apart, unfolded`() = choosing("unfolded", Size(1680f, 1900f))

    @Test fun `the program is there`() { assertNotNull(PluginPrograms.file) }
}
