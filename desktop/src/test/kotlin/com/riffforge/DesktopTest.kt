package com.riffforge

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.input.key.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.riffforge.audio.AudioController
import com.riffforge.audio.NativeEngine
import com.riffforge.desktop.Chord
import com.riffforge.desktop.Command
import com.riffforge.desktop.Desktop
import com.riffforge.desktop.Keymap
import com.riffforge.desktop.Shortcuts
import com.riffforge.model.*
import com.riffforge.platform.Host
import com.riffforge.platform.NativeDesktop
import com.riffforge.platform.toast
import com.riffforge.share.*
import com.riffforge.storage.AudioLibrary
import com.riffforge.storage.CaptureLibrary
import com.riffforge.storage.ProjectStore
import com.riffforge.storage.WavFile
import com.riffforge.ui.*
import com.riffforge.ui.theme.RiffForgeTheme
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.imageio.ImageIO
import kotlin.math.abs

/** The desktop app with its real engine, on no screen. The folder has a name that takes more than ASCII to write. */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
class DesktopTest {
    @get:Rule val app = createComposeRule()
    private lateinit var host: Host
    private lateinit var home: File
    private val vm by lazy { app.runOnUiThread { DawViewModel(host) } }
    private var keys: Shortcuts? = null

    @Before fun home() {
        home = File(System.getProperty("riffforge.tests"), "Ünï 音 ${System.nanoTime()}"); System.setProperty("riffforge.home", home.path)
        host = Host()
        app.mainClock.autoAdvance = false  // the app polls on every frame, so it is never idle
    }
    /** The engine outlives a test, and with it the place it stopped at. */
    @After fun rewind() { AudioController.stopTransport(); AudioController.seek(0.0) }
    /** The last thing the app told the user, which it shows and forgets. */
    private fun said() = toast.value
    private fun settle() = app.mainClock.advanceTimeBy(600)
    private fun until(seconds: Int, f: () -> Boolean) {
        val end = System.nanoTime() + seconds * 1_000_000_000L
        while (!f()) { assertTrue("in time", System.nanoTime() < end); app.mainClock.advanceTimeByFrame(); Thread.sleep(5) }
        app.runOnUiThread {}  // whatever made it so has finished
    }

    private fun show() {
        vm  // made before the screen is
        app.setContent { Desktop(host, vm) { keys = it } }
        app.runOnUiThread { vm.addingTrack = false }; settle()
    }
    private fun press(key: Key, ctrl: Boolean = false, up: Boolean = true) = app.runOnUiThread {
        val took = keys!!.first(KeyEvent(key, KeyEventType.KeyDown, isCtrlPressed = ctrl && !mac, isMetaPressed = ctrl && mac))
        if (up) keys!!.first(KeyEvent(key, KeyEventType.KeyUp))
        took
    }
    private val mac = "Mac" in System.getProperty("os.name")
    private fun arrangement() = app.onNode(hasContentDescription("Arrangement.", substring = true))
    private fun picture(name: String) = File(System.getProperty("riffforge.pictures")).run { mkdirs(); ImageIO.write(app.onAllNodes(isRoot()).let { it[it.fetchSemanticsNodes().size - 1] }.captureToImage().toAwtImage(), "png", File(this, "$name.png")) }

    /** A drum track with a region of notes on the first two beats. */
    private fun drums(): Region = app.runOnUiThread {
        vm.addTracks(1, Instrument.Drums, null, emptyList(), Tuning("Standard", emptyList()), null)
        val r = vm.newRegionAt(vm.trackId!!, 0.0).let { vm.region!! }
        vm.edit { p -> p.updateRegion(r.id) { it.copy(notes = listOf(Note(1, 0.0, 0.5, 36, 1f), Note(2, 1.0, 0.5, 38, 1f))) } }
        vm.region!!
    }

    private fun samples(f: File, channels: Int): List<FloatArray> {
        val b = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN); b.position(44)
        val n = b.remaining() / 4 / channels; val out = List(channels) { FloatArray(n) }
        for (i in 0 until n) for (c in 0 until channels) out[c][i] = b.float
        return out
    }

    @Test fun logicProjectsOpen() {
        show(); val before = vm.currentProjectId
        fun tap(text: String) { app.onNode(hasContentDescription(text) or hasText(text)).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); settle() }
        tap("Project menu"); tap("Projects"); tap("New project from"); tap("Logic Pro project…"); picture("logic-choose")
        app.onNodeWithText("Choose folder").assertExists(); tap("Cancel"); tap("Close")
        app.runOnUiThread { vm.openLogic(NightSong.folder(File(home, "logic"))) }; until(20) { vm.filing == null && vm.fromLogic != null }; settle()
        assertNotEquals(before, vm.currentProjectId); assertEquals(3, vm.project.tracks.size); assertEquals("Night", vm.project.name)
        app.onNodeWithText("“Night” is open").assertExists(); app.onNodeWithText("Lost.wav", substring = true).assertExists(); picture("logic-report")
        app.onNodeWithText("OK").performClick(); settle(); assertNull(vm.fromLogic); picture("logic-project")
        val open = vm.currentProjectId
        app.runOnUiThread { vm.openLogic(File(home, "nothing").apply { mkdirs() }) }; until(10) { vm.filing == null }; settle()
        assertTrue("${said()}", "no Logic Pro project" in said()!!); assertEquals(open, vm.currentProjectId)
    }

    @Test fun engineRunsAndTellsTheTime() {
        AudioController.start()
        val end = System.nanoTime() + 3_000_000_000L; while (AudioController.clock() == null && System.nanoTime() < end) Thread.sleep(20)
        Assume.assumeTrue("this computer has somewhere to play", AudioController.clock() != null)
        val a = AudioController.clock()!!
        assertTrue("the clock is Java's", abs(a.at - System.nanoTime()) < 1_000_000_000L)
        assertTrue(NativeDesktop.system().isNotEmpty())
        AudioController.stop()
    }

    @Test fun soundFilesAreDecoded() {
        for (ending in listOf("wav", "flac", "ogg", "mp3", "aiff")) {
            val from = File(home, "tone é.$ending").apply { writeBytes(DesktopTest::class.java.getResourceAsStream("/tone.$ending")!!.readBytes()) }
            val out = File(home, "out.wav"); WavFile(out).use { host.decode(from, it) }
            val channels = if (ending == "wav" || ending == "aiff") 1 else 2
            val x = samples(out, channels); val seconds = if (ending == "aiff") 0.5 else 1.0
            assertEquals(ending, seconds, x[0].size / 48000.0, 0.06)
            // A tone of 440 Hz goes up through zero as often.
            val mid = x[0].copyOfRange(4800, 19200); val turns = (1 until mid.size).count { mid[it - 1] < 0 && mid[it] >= 0 }
            assertEquals(ending, if (channels == 2) 132 else turns.also { assertTrue("$ending $it", it in 130..200) }, turns.let { if (channels == 2 && abs(it - 132) <= 1) 132 else it })
        }
        val no = File(home, "no.wav").apply { writeText("nothing") }
        assertTrue(runCatching { AudioLibrary(File(home, "audio")).import(host, no) }.exceptionOrNull()!!.message!!.contains("not supported"))
    }

    @Test fun songIsExportedWithSound() {
        show(); drums()
        val to = File(home, "Söng.wav")
        app.runOnUiThread { vm.exportAudio(to, false, 24) }
        until(60) { vm.export == null }; settle()
        assertEquals("Audio file saved", said())
        val b = to.readBytes(); var peak = 0
        for (i in 44 until b.size - 2 step 3) peak = maxOf(peak, abs((b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8) or (b[i + 2].toInt() shl 16)))
        assertTrue("peak $peak", peak > 400_000)
        app.runOnUiThread { vm.exportStems(home, StemKind.Tracks, false, 16) }
        until(60) { home.walk().count { it.extension == "wav" && it.parentFile != home } > 0 && vm.export == null }
    }

    @Test fun mouse() {
        show(); val r = drums(); settle()
        arrangement().performMouseInput { moveTo(Offset(40f, 30f)); press(MouseButton.Secondary); release(MouseButton.Secondary) }
        settle()
        picture("desktop-menu"); app.onNodeWithText("Repeat…").assertExists()
        app.runOnUiThread { assertEquals(r.id, vm.regionId) }
        app.onNodeWithText("Copy").performClick(); settle(); app.runOnUiThread { assertEquals(1, vm.regionClipboard.size); vm.duplicateRegion() }; settle()
        app.runOnUiThread { assertEquals(2, vm.track!!.regions.size) }
        // A box, drawn from an empty place, and an empty click that lets go of what is in it.
        arrangement().performMouseInput { moveTo(Offset(700f, 200f)); press(); moveTo(Offset(400f, 100f)); moveTo(Offset(10f, 20f)); release() }; settle()
        app.runOnUiThread { assertEquals(2, vm.picked?.size) }; picture("desktop-box")
        Thread.sleep(400)
        arrangement().performMouseInput { moveTo(Offset(800f, 30f)); press(); release() }; settle()
        app.runOnUiThread { assertNull(vm.picked) }
        // An empty box selects nothing, and one move straight down does not begin to scroll.
        arrangement().performMouseInput { moveTo(Offset(800f, 80f)); press(); moveTo(Offset(810f, 120f)); moveTo(Offset(820f, 160f)); release() }; settle()
        app.runOnUiThread { assertNull(vm.picked) }
        val grid = app.onNode(hasContentDescription("Note grid.", substring = true))
        app.runOnUiThread { vm.selectRegion(r.id); vm.tool = Tool.Select }; settle()
        val view = app.runOnUiThread { vm.editorView!! }; val was = view.beat(300f)
        grid.performMouseInput { moveTo(Offset(300f, 60f)); scroll(4f, ScrollWheel.Horizontal) }; settle()
        app.runOnUiThread { assertTrue(view.beat(300f) > was) }
    }

    @Test fun keysAreCommands() {
        show(); drums()
        press(Key.D, ctrl = true); app.runOnUiThread { assertEquals(2, vm.track!!.regions.size) }
        press(Key.Z, ctrl = true); app.runOnUiThread { assertEquals(1, vm.track!!.regions.size) }
        press(Key.Y, ctrl = true); app.runOnUiThread { assertEquals(2, vm.track!!.regions.size) }
        press(Key.A, ctrl = true); press(Key.Delete); app.runOnUiThread { assertEquals(0, vm.track!!.regions.size); assertNull(vm.picked) }
        press(Key.Z, ctrl = true)
        // With notes chosen, the same keys are for them.
        app.runOnUiThread { vm.track!!.regions[0].let { r -> vm.selectRegion(r.id); vm.notes = setOf(r.notes[0].id) } }
        press(Key.C, ctrl = true); press(Key.X, ctrl = true); app.runOnUiThread { assertEquals(1, vm.region!!.notes.size) }
        press(Key.V, ctrl = true); app.runOnUiThread { assertEquals(2, vm.region!!.notes.size) }
        press(Key.C); app.runOnUiThread { assertTrue(vm.project.loopOn) }
        // Letters typed into a field are only letters.
        app.runOnUiThread { keys!!.typing = true }
        assertFalse(press(Key.C)); app.runOnUiThread { assertTrue(vm.project.loopOn); keys!!.typing = false }
    }

    @Test fun regionsAreCutAndMerged() {
        show(); val r = drums()
        press(Key.I); settle(); app.runOnUiThread { assertTrue(vm.scissors) }
        val beat = 22f  // dp, and there is one pixel to each
        arrangement().performMouseInput { moveTo(Offset(beat * 8 + 3, 30f)) }; settle(); picture("desktop-scissors")
        app.runOnUiThread { assertEquals("only shown", 1, vm.track!!.regions.size) }
        arrangement().performMouseInput { press(); release() }; settle()
        app.runOnUiThread { assertEquals(listOf(r.start, r.start + 8), vm.track!!.regions.map { it.start }.sorted()) }
        press(Key.T); settle(); app.runOnUiThread { assertFalse(vm.scissors); vm.notes = emptySet() }
        app.runOnUiThread { vm.pickAll() }; press(Key.J, ctrl = true); settle()
        app.runOnUiThread { assertEquals(1, vm.track!!.regions.size); assertEquals(r.length, vm.track!!.regions[0].length, 0.0) }
        // The playhead only moves where there is something to play through.
        assertTrue(press(Key.T, ctrl = true)); settle(); assertTrue(said()!!.contains("playhead"))
    }

    @Test fun recordingsAreMixedAsTheySound() {
        val dir = File(host.files, "audio").apply { mkdirs() }
        for ((name, level) in listOf("A.wav" to 0.25f, "B.wav" to 0.5f)) WavFile(File(dir, name)).use { it.write(listOf(FloatArray(48000) { level })) }
        show()
        app.runOnUiThread {
            vm.edit { p -> p.addTrack(Instrument.Audio).let { q -> val t = q.tracks.last().id; q.updateTrack(t) { it.copy(gain = 0.3f, pan = 0.5f) }.addClip(t, AudioClip("A.wav"), 1.0, 1.0).addClip(t, AudioClip("B.wav"), 4.0, 1.0) } }
            vm.startPicking(); vm.pickAll(); vm.mergeRegions()
        }
        until(30) { vm.export == null }; settle()
        val one = app.runOnUiThread { vm.project.tracks.last().regions.single() }
        assertEquals(1.0, one.start, 0.0); assertEquals(5.0, one.length, 0.0)
        val x = samples(File(dir, one.clip!!.file), 2)
        // Two beats a second: the second begins a second and a half after the first. The fader and pan are left to the track.
        for (c in x) { assertEquals(0.25f, c[24000], 0.01f); assertEquals(0f, c[60000], 0.001f); assertEquals(0.5f, c[72000 + 24000], 0.01f) }
        assertEquals(2.5, x[0].size / 48000.0, 0.02)
    }

    @Test fun `a line over a recording is heard, stretched and cut too`() {
        val dir = File(host.files, "audio").apply { mkdirs() }
        WavFile(File(dir, "L.wav")).use { it.write(listOf(FloatArray(48000) { 0.5f * kotlin.math.sin(it * 2 * Math.PI.toFloat() / 48) })) }
        show()
        app.runOnUiThread {
            vm.edit { p ->
                val c = AudioClip("L.wav", levels = listOf(LevelPoint(0.2, 0f), LevelPoint(0.4, -20f)))
                var q = p.addTrack(Instrument.Audio); val t = q.tracks.last().id
                q = q.addClip(t, c, 0.0, 1.0).addClip(t, c, 4.0, 1.0)
                val (a, b) = q.tracks.last().regions
                // The first is cut in the middle of the slope, the second plays at half speed.
                q.stretchRegion(b.id, 2.0).splitRegion(a.id, 0.6)
            }
            vm.startPicking(); vm.pickAll(); vm.mergeRegions()
        }
        until(30) { vm.export == null }; settle()
        val x = samples(File(dir, app.runOnUiThread { vm.project.tracks.last().regions.single() }.clip!!.file), 2)[0]
        fun peak(t: Double) = (0 until 480).maxOf { kotlin.math.abs(x[(t * 48000).toInt() + it]) }
        assertEquals(0.5f, peak(0.1), 0.01f); assertEquals(0.158f, peak(0.295), 0.012f); assertEquals(0.05f, peak(0.6), 0.003f)
        assertEquals(0.5f, peak(2.2), 0.05f); assertEquals(0.158f, peak(2.595), 0.03f); assertEquals(0.05f, peak(3.2), 0.01f)
    }

    @Test fun fieldsTakeTheLettersThemselves() {
        show(); drums()
        app.runOnUiThread { assertFalse(keys!!.typing) }
        app.onNode(hasContentDescription("Tempo", substring = true)).performClick(); settle()
        app.onNode(hasSetTextAction()).performClick(); settle()
        until(3) { keys!!.typing }
        app.onNodeWithText("Cancel").performClick(); until(3) { !keys!!.typing }
    }

    @Test fun lettersPlayNotes() {
        show(); drums()
        press(Key.K, ctrl = true); app.runOnUiThread { assertTrue(keys!!.piano) }
        assertTrue(press(Key.A, up = false)); press(Key.X); app.runOnUiThread { assertEquals(60, keys!!.lowest) }
        assertTrue(app.runOnUiThread { keys!!.first(KeyEvent(Key.A, KeyEventType.KeyUp)) })  // the note it began, not one of the new octave
        settle(); picture("desktop-piano"); app.onNodeWithContentDescription("Musical typing keyboard").assertIsDisplayed()
        app.onNodeWithContentDescription("Typing piano").performMouseInput { moveTo(Offset(5f, 100f)); press() }; settle()
        app.runOnUiThread { assertEquals(setOf(60), keys!!.down) }
        app.onNodeWithContentDescription("Typing piano").performMouseInput { release() }; settle(); app.runOnUiThread { assertTrue(keys!!.down.isEmpty()) }
        press(Key.K, ctrl = true); settle(); app.onNodeWithContentDescription("Musical typing keyboard").assertDoesNotExist()
    }

    @Test fun shortcutsCanBeChanged() {
        show(); drums()
        press(Key.Six); app.runOnUiThread { assertEquals(Pane.Plugins, vm.pane); keys!!.showPage() }; settle(); picture("desktop-shortcuts")
        // While the page is open the keys are not commands.
        assertFalse(press(Key.C)); app.runOnUiThread { assertFalse(vm.project.loopOn) }
        app.onNodeWithContentDescription("Shortcut for Cycle on or off: C").performScrollTo().performClick(); settle()
        press(if (mac) Key.MetaLeft else Key.CtrlLeft); app.runOnUiThread { assertNotNull("held keys wait for another", keys!!.asking) }
        press(Key.R); settle(); picture("desktop-shortcuts-changed")
        app.onNodeWithContentDescription("Shortcut for Record: None").assertExists(); app.onNodeWithText("It was Record", substring = true).assertExists()
        // Kept for the next time.
        assertEquals(Command.Cycle, Keymap(host.settings).find(Chord(Key.R)))
        assertEquals(Command.Cycle, Keymap(Host().settings).find(Chord(Key.R)))
        app.onNodeWithContentDescription("Shortcut for Metronome: K").performScrollTo().performClick(); settle(); press(Key.Escape); settle()
        app.onNodeWithContentDescription("Shortcut for Metronome: K").assertExists()
        app.onNodeWithText("Close").performClick(); settle()
        press(Key.R); app.runOnUiThread { assertTrue(vm.project.loopOn); assertFalse(vm.recording) }; assertFalse(press(Key.C))
        app.runOnUiThread { keys!!.map.reset(Command.Record); assertEquals(Command.Record, keys!!.map.find(Chord(Key.R))); keys!!.map.resetAll(); assertFalse(keys!!.map.anyChanged) }
        assertFalse(Keymap(Host().settings).anyChanged)
    }

    @Test fun everyShortcutIsOneCommand() {
        val all = Command.entries.flatMap { it.usual }; assertEquals(all.size, all.distinct().size)
        all.forEach { assertEquals(it, Chord.read(it.saved())) }
    }

    @Test fun settingsShowDevicesAndKeys() {
        app.setContent { RiffForgeTheme { SettingsDialog {} } }; settle(); picture("desktop-settings")
        app.onAllNodesWithText("System default").assertCountEquals(2)
        app.onNodeWithText("Musical typing keyboard").assertExists()
    }

    @Test fun `a project goes to another device and comes back`() {
        drums(); app.runOnUiThread { vm.renameProject("Night drive") }
        val r = java.util.Random(3); WavFile(File(vm.audio.dir, "Voice.wav")).use { it.write(listOf(FloatArray(48000) { r.nextFloat() / 4 })) }
        app.runOnUiThread { vm.placeAudio("Voice.wav") }
        show(); until(10) { "Voice.wav" in vm.project.audioFiles() }
        // The other device: the same code with its own files, and answers given here.
        val far = File(home, "far"); val store = ProjectStore(far); val audio = AudioLibrary(File(far, "audio"))
        val desk = object : Desk {
            override val free = true
            override fun find(id: String) = store.load(id)?.let { it to store.modified(id) }
            override fun place(id: String?, p: Project, modified: Long) = (id ?: store.newId()).also { store.save(it, p, modified) }
        }
        val tab = Nearby("far", "Galaxy Tab", "Android", host.version, Shelves(audio, CaptureLibrary(File(far, "captures"))), desk).apply { open() }
        try {
            app.runOnUiThread { vm.sharing = true }; settle()
            app.onNodeWithText("Share with nearby devices").performClick(); settle()
            until(10) { vm.nearby.peers.value.any { it.name == "Galaxy Tab" } }; settle(); picture("share-devices")
            app.onNodeWithText("Galaxy Tab").performClick()
            until(10) { tab.state.value is ShareState.Check && vm.nearby.state.value is ShareState.Check }; settle(); picture("share-code")
            val there = tab.state.value as ShareState.Check
            app.onNodeWithText(there.code).assertExists()
            there.answer(true); app.onNodeWithText("Same code, send").performClick()
            until(15) { vm.nearby.state.value is ShareState.Ended && tab.state.value is ShareState.Ended }; settle(); picture("share-done")
            assertTrue("${vm.nearby.state.value}", (vm.nearby.state.value as ShareState.Ended).good)
            val id = vm.currentProjectId; assertEquals(vm.project, store.load(id)); assertEquals(listOf("Voice.wav"), audio.list())

            // Changed there and sent back, it takes the place of the one that is open.
            tab.cancel(); app.onNodeWithText("Close").performClick(); settle()
            val changed = store.load(id)!!.copy(bpm = 87)
            tab.send("127.0.0.1:${vm.nearby.port}", id, changed, System.currentTimeMillis())
            until(10) { vm.nearby.state.value is ShareState.Check && tab.state.value is ShareState.Check }; settle(); picture("share-incoming")
            (tab.state.value as ShareState.Check).answer(true); app.onNodeWithText("Same code, accept").performClick()
            until(10) { vm.nearby.state.value is ShareState.Clash }; settle(); picture("share-clash")
            app.onNodeWithText("Replace").performClick()
            until(15) { vm.nearby.state.value is ShareState.Ended }; settle()
            assertTrue("${vm.nearby.state.value}", (vm.nearby.state.value as ShareState.Ended).good)
            assertEquals(id, vm.currentProjectId); assertEquals(changed, vm.project); assertEquals(listOf("Voice.wav"), vm.audio.list())
            app.onNodeWithText("Close").performClick(); settle()
            assertEquals(ShareState.Idle, vm.nearby.state.value)
        } finally { tab.close(); app.runOnUiThread { vm.share(false) } }
    }

    @Test fun `tracks are dragged and coloured, and sounds, settings and templates kept`() {
        app.runOnUiThread { listOf(Instrument.Drums, Instrument.Bass, Instrument.Piano).forEach { vm.addTracks(1, it, null, emptyList(), it.standardTuning, null) } }
        show()
        fun names() = vm.project.tracks.map { it.name }
        fun tap(d: String) { app.onNodeWithContentDescription(d).performClick(); settle() }
        fun say(t: String) { app.onNodeWithText(t).performClick(); settle() }
        val (a, b, c) = names()

        // By its icon, past the one below; it is one step to undo.
        val row = with(app.density) { vm.lineHeight.toPx() }
        app.onNodeWithTag("move $a", useUnmergedTree = true).performTouchInput { down(center); repeat(8) { moveBy(androidx.compose.ui.geometry.Offset(0f, row * 1.2f / 8)) } }
        settle(); assertNotNull(vm.drop); picture("drag-track")
        app.onNodeWithTag("move $a", useUnmergedTree = true).performTouchInput { up() }; settle()
        assertEquals(listOf(b, a, c), names()); assertNull(vm.drop)
        app.runOnUiThread { vm.undo() }; settle(); assertEquals(listOf(a, b, c), names())

        tap("$b options"); say("Colour…"); picture("track-colour"); tap("Red")
        assertEquals(8, vm.project.tracks[1].color)

        // Sounds: found by name, marked, and one of one's own.
        app.runOnUiThread { vm.selectTrack(vm.project.tracks[1].id); vm.browsing = true }; settle()
        app.onNodeWithText("Search all sounds").performTextInput("growl"); settle()
        tap("Use Growling Bass"); tap("Add Growling Bass to favourites"); picture("sound-search")
        say("Clear"); tap("Sounds: Favourites"); app.onNodeWithContentDescription("Use Growling Bass").assertExists()
        tap("Save the sound of $b"); app.onAllNodes(hasSetTextAction()).let { it[it.fetchSemanticsNodes().size - 1] }.performTextReplacement("My growl"); settle(); say("Save"); picture("sound-mine")
        app.onNodeWithContentDescription("Use My growl").assertExists(); say("Done")
        assertEquals(setOf("Growling Bass"), vm.kept.favourites); assertEquals(vm.project.tracks[1].effects, vm.kept.sounds.single().effects)

        // A plug-in's settings, kept and used on another channel.
        val comp = EffectSlot(EffectType.Compressor, values = mapOf(0 to -31f))
        app.runOnUiThread { vm.setEffects(vm.project.tracks[1].id) { listOf(comp) }; vm.effect = EffectType.Compressor; vm.patchOpen = false; vm.openPlugins() }; settle()
        tap("Compressor settings"); say("Save these settings…"); app.onNode(hasSetTextAction()).performTextReplacement("Squash"); settle(); say("Save")
        tap("Chain presets"); say("Save this chain…"); app.onNode(hasSetTextAction()).performTextReplacement("Bass chain"); settle(); say("Save")
        app.runOnUiThread { vm.selectTrack(vm.project.tracks[2].id); vm.setEffects(vm.trackId!!) { listOf(EffectSlot(EffectType.Compressor)) }; vm.effect = EffectType.Compressor }; settle()
        tap("Compressor settings"); picture("own-settings"); say("Squash"); assertEquals(-31f, vm.track!!.effects.single().values[0])
        app.runOnUiThread { vm.setEffects(vm.trackId!!) { emptyList() } }; settle()
        tap("Chain presets"); say("Bass chain"); assertEquals(listOf(comp), vm.track!!.effects)
        // All of it is there at the next start.
        assertEquals(vm.kept, com.riffforge.storage.SoundShelfFile(File(host.files, "sounds.json")).load())

        // A template, and a project made from it.
        tap("Project menu"); say("Projects"); picture("projects"); tap("More for this project"); say("Save as template…"); app.onNode(hasSetTextAction()).performTextReplacement("Trio"); settle(); picture("save-template"); say("Save")
        until(5) { vm.templates.any { it.name == "Trio" } }; val old = vm.currentProjectId
        tap("New project from"); say("Template…"); until(5) { vm.templates.isNotEmpty() }; settle(); picture("templates"); say("Trio")
        assertNotEquals(old, vm.currentProjectId); assertEquals(listOf(a, b, c), names()); assertEquals(8, vm.project.tracks[1].color)
    }

    @Test fun `a project is saved as a file and opened again`() {
        drums(); app.runOnUiThread { vm.renameProject("Night drive") }
        val r = java.util.Random(3); WavFile(File(vm.audio.dir, "Voice.wav")).use { it.write(listOf(FloatArray(48000) { r.nextFloat() / 4 })) }
        app.runOnUiThread { vm.placeAudio("Voice.wav") }
        show(); until(10) { "Voice.wav" in vm.project.audioFiles() }
        assertEquals("Night drive.riffforge", vm.projectFileName)
        val f = File(home, vm.projectFileName); val p = vm.project; val id = vm.currentProjectId
        app.runOnUiThread { vm.saveProjectFile(f) }; until(10) { vm.filing == null }; assertTrue(f.length() > 100_000)
        // Beside the one that is here.
        app.runOnUiThread { vm.openProjectFile(f) }; until(10) { vm.filing == null && vm.currentProjectId != id }
        assertEquals(p, vm.project); assertEquals(listOf("Voice.wav"), vm.audio.list())
        // In its own place once both are gone, with its recording.
        val second = vm.currentProjectId
        app.runOnUiThread { vm.deleteProject(id) }; until(10) { vm.projects.none { it.id == id } }
        app.runOnUiThread { vm.deleteProject(second) }; until(10) { vm.audio.list().isEmpty() && vm.currentProjectId != second }
        app.runOnUiThread { vm.openProjectFile(f) }; until(10) { vm.filing == null && vm.currentProjectId == id }
        assertEquals(p, vm.project); assertEquals(listOf("Voice.wav"), vm.audio.list())
        f.writeText("something else"); app.runOnUiThread { vm.openProjectFile(f) }; until(10) { vm.filing == null }; settle()
        assertEquals("This is not a RiffForge project file.", said()); assertEquals(p, vm.project)
    }

    @Test fun `projects are restored from a folder`() {
        drums(); app.runOnUiThread { vm.renameProject("Night drive") }
        show(); val folder = File(home, "copies").apply { mkdirs() }; val id = vm.currentProjectId; val p = vm.project
        fun saveAs(name: String) { app.runOnUiThread { vm.saveProjectFile(File(folder, name)) }; until(10) { vm.filing == null }; settle(); said() }
        fun restore(): String? { app.runOnUiThread { vm.restoreFrom(folder) }; until(10) { vm.filing == null }; settle(); return said() }
        assertEquals("There are no project files in this folder.", restore())
        saveAs("Night drive.riffforge"); assertEquals("The projects in this folder are here already.", restore())
        // A newer copy of the same project, beside the old one, and a file that is something else.
        Thread.sleep(20); app.runOnUiThread { vm.edit { it.copy(bpm = 87) } }; saveAs("Night drive (1).riffforge"); val newer = vm.project; assertNotEquals(p, newer)
        File(folder, "Bad.riffforge").writeText("something else")
        app.runOnUiThread { vm.deleteProject(id) }; until(10) { vm.currentProjectId != id && vm.projects.none { it.id == id } }
        assertEquals("1 project is back in Projects. 1 file could not be read.", restore())
        assertEquals(1, vm.projects.count { it.name == "Night drive" }); app.runOnUiThread { vm.openProject(id) }; settle(); assertEquals(newer, vm.project)
    }

    private fun memory() = File("/proc/self/status").takeIf { it.exists() }?.readLines()?.first { it.startsWith("RssAnon") }?.filter { it.isDigit() }?.toLong()?.div(1024)

    @Test fun `an hour of audio plays without being held in memory`() {
        show()
        // Each second has a level of its own, so that it can be told which one is heard.
        val names = List(2) { "Long $it.wav" }
        names.forEach { n -> WavFile(File(vm.audio.dir, n)).use { w -> repeat(1800) { s -> w.write(listOf(FloatArray(48000) { i -> (0.05f + 0.1f * (s % 5)) * kotlin.math.sin(i * 0.1f) })) } } }
        System.gc(); val before = memory()
        app.runOnUiThread { names.forEach { vm.placeAudio(it) } }
        until(30) { AudioController.waveforms.value.keys.containsAll(names) }
        assertEquals(1800f, AudioController.waveforms.value.getValue(names[0])[0], 0.01f)
        app.runOnUiThread { AudioController.play(1700.0 * 2) }; Thread.sleep(500); app.runOnUiThread { AudioController.stopTransport() }
        System.gc(); val used = memory()?.minus(before!!)
        println("two half hours of audio take $used MB")  // held in memory they took 660
        assertTrue("$used MB", used == null || used < 150)
        // An export reads it too, from the middle.
        val out = File(home, "part.wav"); val r = AudioController.Export().run(vm.project, out, 3001.0 * 2, 3002.0 * 2, false, 32)
        assertNull(r); assertTrue(out.length() > 48000 * 8)
        val peak = samples(out, 2)[0].maxOf { kotlin.math.abs(it) }; assertTrue("$peak", peak < 0.001f)  // the song is over by then
        assertNull(AudioController.Export().run(vm.project, out, 1003.0 * 2, 1004.0 * 2, false, 32))
        val level = samples(out, 2)[0].let { x -> kotlin.math.sqrt(x.sumOf { (it * it).toDouble() } / x.size) }; assertTrue("$level", level > 0.1)
    }

    @Test fun `sixty-four tracks stay quick to work with`() {
        app.runOnUiThread { vm.addTracks(8, Instrument.Drums, null, emptyList(), Tuning("Standard", emptyList()), null) }
        show()
        fun cost(): Double {
            val times = List(12) { i -> app.runOnUiThread { vm.edit { p -> p.updateTrack(p.tracks[3].id) { it.copy(gain = 0.3f + i * 0.01f) } } }; val t = System.nanoTime(); app.mainClock.advanceTimeByFrame(); app.onNodeWithText("Editor").fetchSemanticsNode(); (System.nanoTime() - t) / 1e6 }
            return times.sorted()[6]
        }
        val few = cost()
        app.runOnUiThread { vm.addTracks(MaxTracks - 8, Instrument.Drums, null, emptyList(), Tuning("Standard", emptyList()), null) }; settle()
        assertEquals(64, vm.project.tracks.size)
        val many = cost(); picture("tracks-64")
        app.onNodeWithText("Mixer").performClick(); settle(); val mixer = cost(); picture("mixer-64")
        println("a frame after an edit: $few ms with 8 tracks, $many with 64, $mixer with the mixer")
        assertTrue("$many", many < 100 && mixer < 150)
        app.onNodeWithContentDescription("Add track").assertIsNotEnabled()
    }

    /** Whether the engine runs and has something to listen to. Here, that may be a device that plays and hears nothing. */
    private fun sounds(): Boolean {
        AudioController.start(); val end = System.nanoTime() + 5_000_000_000L
        while (AudioController.clock() == null && System.nanoTime() < end) Thread.sleep(20)
        // An open device may take a while more to ask for its first sound.
        val first = AudioController.clock()?.at ?: return false; while (System.nanoTime() < end) { if (AudioController.clock().let { it != null && it.at > first + 50_000_000 }) return true; Thread.sleep(20) }
        return false
    }

    @Test fun `a cell is recorded, and goes on playing`() {
        show(); Assume.assumeTrue("this computer has somewhere to play", sounds())
        app.runOnUiThread {
            vm.countIn = false
            vm.addTracks(1, Instrument.Drums, null, emptyList(), Tuning("Standard", emptyList()), null); vm.addTracks(1, Instrument.Audio, null, emptyList(), Tuning("Standard", emptyList()), null)
            vm.edit { p -> p.copy(bpm = 160).putCell(p.tracks[0].id, 1, Region(0, 0.0, 4.0, listOf(Note(0, 0.0, 0.5, 36)))) }
            vm.showGrid(true)
        }
        settle()
        val audio = vm.project.tracks[1].id
        app.runOnUiThread { vm.tapCell(vm.project.tracks[0].id, vm.project.tracks[0].cells[0]) }; until(5) { vm.live.playing && vm.live.beat > 0.5 }
        app.runOnUiThread { vm.recordHere(audio, 1, 1) }; until(5) { vm.cellTake != null || said() != null }
        Assume.assumeTrue("there is something to record", said() == null)
        val from = vm.cellTake!!.from; assertTrue("$from", from > 0 && from % 4 == 0.0)
        until(10) { vm.project.track(audio)!!.cells.isNotEmpty() && vm.jam?.now(audio, vm.live.beat)?.cell == vm.project.track(audio)!!.cells[0].region.id }
        val c = vm.project.track(audio)!!.cells[0]; assertEquals(4.0, c.region.length, 0.0)
        // It began the moment it was full, with a copy that is not in the library, and playback never jumped.
        assertEquals(from + 4, vm.jam!!.now(audio, vm.live.beat)!!.at, 1e-9); assertTrue(vm.jam!!.early.isNotEmpty())
        assertEquals(listOf(c.region.clip!!.file), vm.audio.list())
        val seconds = (File(vm.audio.dir, c.region.clip!!.file).length() - 44) / 4.0 / 48000
        println("recorded $seconds s, late by ${c.region.clip!!.offset} s"); assertEquals(1.5 + c.region.clip!!.offset, seconds, 0.05)
        until(5) { vm.live.beat > from + 9 }; assertTrue(vm.live.playing)
        app.runOnUiThread { vm.stop() }; until(5) { !vm.live.playing }
    }

    @Test fun `the song keeps time with a clock`() {
        show(); Assume.assumeTrue("this computer has somewhere to play", sounds())
        app.runOnUiThread { vm.addTracks(1, Instrument.Drums, null, emptyList(), Tuning("Standard", emptyList()), null); vm.setMidi { it.copy(followClock = true) } }
        val start = System.nanoTime() + 20_000_000; val period = 60e9 / 131.4 / 24; var on = true; var late = 0L
        // A busy computer wakes this thread late, so ticks say when they were due, as those of a driver do. HandsOnTest has uneven ones.
        val sender = kotlin.concurrent.thread {
            vm.clockIn.feed(0xFA, 0, start)
            var i = 0
            while (on) { val at = start + (i * period).toLong(); val wait = at - System.nanoTime(); if (wait > 0) Thread.sleep(wait / 1_000_000, (wait % 1_000_000).toInt()); late = maxOf(late, System.nanoTime() - at); vm.clockIn.feed(0xF8, 0, at); i++ }
        }
        try {
            until(5) { vm.live.playing }
            var off = 1.0; val end = System.nanoTime() + 7_000_000_000L
            until(10) { AudioController.clock()?.let { c -> off = c.beat - (c.at - start) / period / 24 }; System.nanoTime() > end }
            val said = "off by $off beats, playing ${AudioController.clock()?.playing}, tempo ${vm.project.bpm}, ticks up to ${late / 1_000_000} ms late"; println("the song is $said")
            // A clock that stands still for half a second has stopped, as far as anyone can tell.
            Assume.assumeTrue("this computer can send a clock: $said", late < 400_000_000)
            assertTrue(said, abs(off) < 0.05);
            until(10) { abs(vm.project.bpm - 131.4) < 1 }
        } finally { on = false; sender.join() }
        vm.clockIn.feed(0xFC, 0, System.nanoTime()); until(5) { !vm.live.playing }
        app.runOnUiThread { vm.setMidi { MidiSetup() } }
    }

    @Test fun `every patch of the synthesizer is heard, about as loud as the others`() {
        val step = 4.0
        val p = Project(bpm = 120).addTrack(Instrument.Synth)
        val low = setOf("Bass", "Sub", "Growl", "Acid")
        val levels = SynthPatches.map { patch ->
            val root = if (low.any { it in patch.name }) 36 else 60
            val song = p.updateTrack(p.tracks[0].id) { it.copy(synth = patch.values, regions = listOf(Region(5, 0.0, step, notes = listOf(0, 4, 7).mapIndexed { i, n -> Note(10L + i, 0.0, 3.0, root + n, 0.9f) }))) }
            val f = File(home, "patch.wav"); assertNull(AudioController.Export().run(song, f, 0.0, step, false, 32))
            val x = samples(f, 2)[0]
            // The loudest fifth of a second.
            val db = 10 * kotlin.math.log10((0 until x.size / 9600).maxOf { k -> (k * 9600 until (k + 1) * 9600).sumOf { x[it].toDouble() * x[it] } / 9600 } + 1e-12)
            patch.name to db
        }
        levels.forEach { println("patch %-20s %.1f dB".format(it.first, it.second)) }
        assertEquals(emptyList<String>(), levels.filter { it.second !in -30.0..-8.0 }.map { it.toString() })
    }

    @Test fun `a frozen track sounds the same until it is changed`() {
        show()
        app.runOnUiThread { vm.addTracks(1, Instrument.Synth, null, listOf(EffectSlot(EffectType.Delay), EffectSlot(EffectType.Reverb)), Tuning("Standard", emptyList()), null) }
        val id = app.runOnUiThread { vm.trackId!! }
        app.runOnUiThread {
            vm.newRegionAt(id, 4.0); val r = vm.region!!
            vm.edit { p -> p.updateRegion(r.id) { it.copy(notes = listOf(Note(1, 0.0, 0.5, 60, 1f), Note(2, 1.5, 1.0, 67, 0.6f))) }.updateTrack(id) { it.copy(pan = 0.4f, gain = 0.6f).withAutomation(null to VolumeParam, listOf(AutomationPoint(4.0, 0.3f), AutomationPoint(8.0, 0.8f))) } }
        }
        fun mix(n: String) = File(home, "$n.wav").let { f -> assertNull(AudioController.Export().run(vm.project, f, 0.0, 12.0, false, 32)); samples(f, 2) }
        val before = mix("before")
        assertTrue(before[0].maxOf { kotlin.math.abs(it) } > 0.02f)
        app.runOnUiThread { vm.freeze(listOf(id)) }; until(30) { vm.export == null && vm.project.track(id)!!.frozen != null }
        val file = File(vm.audio.dir, vm.project.track(id)!!.frozen!!.file)
        assertTrue(file.isFile); assertTrue(vm.audio.list().isEmpty()); settle(); picture("frozen")
        val after = mix("after")
        val off = before.indices.maxOf { c -> before[c].indices.maxOf { kotlin.math.abs(before[c][it] - after[c][it]) } }
        println("frozen differs by at most $off"); assertTrue("$off", off < 0.002f)
        // The engine has a recording to play, and nothing to work out.
        val played = vm.project.withFrozen().track(id)!!
        assertEquals(Instrument.Audio, played.instrument); assertTrue(played.effects.isEmpty())
        // The fader is still there to move; a note is not.
        app.runOnUiThread { vm.setControl(vm.project.track(id)!!, null to PanParam, -0.2f, "pan"); vm.setTrack(null, id) { it.copy(name = "Cold", muted = true) } }
        assertNotNull(vm.project.track(id)!!.frozen)
        app.runOnUiThread { vm.keyDown(60, 100) }; assertTrue(vm.message.orEmpty() + said().orEmpty(), "Cold is frozen" in vm.message.orEmpty() + said().orEmpty())
        app.runOnUiThread { vm.toggleRecord() }; assertFalse(vm.recording)
        app.runOnUiThread { vm.edit { p -> p.updateRegion(vm.project.track(id)!!.regions[0].id) { r -> r.copy(notes = r.notes.drop(1)) } } }
        assertNull(vm.project.track(id)!!.frozen)
        app.runOnUiThread { vm.undo() }; assertNotNull(vm.project.track(id)!!.frozen); assertTrue(file.isFile)
        app.runOnUiThread { vm.edit { it.copy(bpm = 90) } }; assertNull(vm.project.track(id)!!.frozen)
    }

    private fun tips() = app.onAllNodesWithTag("tip").fetchSemanticsNodes().map { n -> n.config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString("") { it.text } to n.boundsInWindow }

    @Test fun `resting the mouse on something says what it is and its key`() {
        show(); val cycle = app.onNodeWithContentDescription("Cycle"); val was = vm.project.loopOn
        cycle.performMouseInput { enter(center) }; app.mainClock.advanceTimeBy(300); assertTrue(tips().isEmpty())
        app.mainClock.advanceTimeBy(500); val (text, at) = tips().single()
        assertEquals("Loop part of the song", text); assertTrue(at.top >= cycle.fetchSemanticsNode().boundsInWindow.bottom); app.onNodeWithTag("tip", true).assertExists(); picture("tip")
        cycle.performMouseInput { moveTo(center + Offset(2f, 2f)) }; settle(); assertEquals(1, tips().size)
        cycle.performMouseInput { exit(Offset(-400f, -400f)) }; settle(); assertTrue(tips().isEmpty())
        // Pressing is not hindered, and needs no more telling.
        cycle.performMouseInput { enter(center); press(); release() }; settle(); assertEquals(!was, vm.project.loopOn); assertTrue(tips().isEmpty())
        cycle.performMouseInput { exit(Offset(-400f, -400f)) }
        assertEquals("C", keys!!.map.forControl("Cycle")); keys!!.map.set(Command.Cycle, Chord(Key.Q)); assertEquals("Q", keys!!.map.forControl("Cycle")); assertNull(keys!!.map.forControl("Play in time"))
    }

    @Test fun `only the innermost thing under the mouse speaks`() {
        show(); app.runOnUiThread { vm.edit { it.addTrack(Instrument.Guitar) } }; settle(); val t = vm.project.tracks.first()
        app.onAllNodesWithContentDescription("Mute ${t.name}")[0].performMouseInput { enter(center) }; settle(); settle()
        assertEquals(listOf("Mute ${t.name}"), tips().map { it.first })
        app.onAllNodesWithContentDescription("Mute ${t.name}")[0].performMouseInput { exit(Offset(-300f, -300f)) }; settle()
        app.onNodeWithContentDescription("${t.name} track").performMouseInput { enter(Offset(60f, 12f)) }; settle(); settle()
        assertEquals(listOf("${t.name}: right-click for options"), tips().map { it.first })
        app.onNodeWithContentDescription("${t.name} track").performMouseInput { exit(Offset(-300f, -300f)) }
        // Of the arrangement, only where there is a region.
        app.runOnUiThread { vm.newRegionAt(t.id, 0.0) }; settle()
        arrangement().performMouseInput { enter(Offset(20f, 20f)) }; settle(); settle()
        assertEquals(listOf("Double-click to edit, right-click for options"), tips().map { it.first })
        arrangement().performMouseInput { moveTo(Offset(20f, 190f)) }; settle(); settle(); assertTrue(tips().isEmpty())
    }
}
