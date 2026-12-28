package com.riffforge

import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import com.riffforge.storage.decodeProject
import com.riffforge.storage.encodeProject
import com.riffforge.model.*
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.shadows.ShadowLooper
import org.robolectric.annotation.Config
import java.io.File

/** Fades, crossfades, punch recording and stems, in the app itself. */
class AudioEditingTest : AppTest() {
    private val regions get() = vm.project.tracks[0].regions.sortedBy { it.start }
    private val lanes get() = app.onNodeWithContentDescription("Arrangement.", substring = true)
    private fun beat(b: Double, y: Float) = with(app.density) { Offset((b * 22.dp.toPx()).toFloat(), y * density) }
    private fun set(name: String, x: Float) { app.onNodeWithContentDescription("$name length").performSemanticsAction(SemanticsActions.SetProgress) { it(x) }; settle() }

    /** Two regions of one ten-second recording, edge to edge. At 120 bpm that is twenty beats. */
    private fun audio() {
        SilentEngine.wave = FloatArray(1001) { if (it == 0) 10f else 0.3f + 0.6f * ((it / 25) % 4) / 4f }
        listOf("a.wav", "b.wav").forEach { File(vm.audio.dir, it).apply { parentFile!!.mkdirs() }.writeBytes(ByteArray(44)) }
        tap("Audio"); press("Create")
        val id = vm.project.tracks[0].id
        vm.edit { p -> p.addClip(id, AudioClip("a.wav", 1.0), 0.0, 4.0).addClip(id, AudioClip("b.wav", 2.0), 8.0, 4.0) }
        wait { "b.wav" in com.riffforge.audio.AudioController.waveforms.value }
        vm.selectRegion(regions[0].id); settle()
    }

    private fun fade(size: String) {
        audio()
        lanes.performTouchInput { down(beat(0.0, 8f) + Offset(4f, 0f)); repeat(4) { moveBy(Offset(12.dp.toPx(), 0f)) }; up() }; settle()
        assertEquals("the handle was dragged about two beats", 2.2, regions[0].fadeIn!!.length, 0.3)
        assertEquals("and the region stayed", 0.0 to 8.0, regions[0].start to regions[0].end)
        tap("Region actions"); tap("Fades and crossfade…")
        set("Fade out", 0.5f); tap("Fade out Even power")
        assertEquals(EvenPower, regions[0].fadeOut!!.curve)
        set("Crossfade with the next region", 0.5f); val wide = regions[0].end - regions[1].start
        assertEquals("a second", 2.0, wide, 0.01); assertEquals(9.0, regions[0].end, 0.01)
        set("Crossfade with the next region", 0.9f); set("Crossfade with the next region", 0.5f)
        assertEquals("trying lengths does not move the join", 9.0, regions[0].end, 0.01)
        picture("$size-fades", app.onNode(isDialog()))
        press("Done"); picture("$size-crossfade")
        vm.undo(); assertEquals(8.0, regions[0].end, 1e-9)
    }
    @Test fun `unfolded, fades and crossfades`() = fade("unfolded")
    @Test @Config(qualifiers = "w384dp-h832dp-xhdpi") fun `folded, fades and crossfades`() = fade("folded")

    private fun punch(size: String) {
        audio()
        if (size == "folded") { tap("Project menu"); press("Punch recording") } else tap("Punch recording")
        app.onNodeWithContentDescription("Punch lane", substring = true).performTouchInput { down(beat(9.0, 14f)); repeat(5) { moveBy(Offset((0.8 * 22.dp.toPx()).toFloat(), 0f)) }; up() }; settle()
        assertEquals(9.0 to 13.0, vm.project.punchStart to vm.project.punchEnd)
        vm.countIn = false; vm.stop(); SilentEngine.position = 5.0; settle()
        SilentEngine.recorded = 4
        vm.toggleRecord(); ShadowLooper.idleMainLooper()
        wait { vm.recording }
        assertEquals(listOf(4.0, 0.0, 8.0, 15.0), SilentEngine.played)
        SilentEngine.playing = true; SilentEngine.position = 14.0; settle(); picture("$size-punch")
        SilentEngine.playing = false; vm.stop(); wait { regions.any { it.isFolder } }
        val r = regions.single { it.isFolder }
        assertEquals("the recording goes only over its own part", 8.0 to 16.0, r.start to r.end)
        assertEquals(3, r.compParts().size); assertEquals(1.0 to 5.0, r.compParts()[1].let { it.first to it.second })
        picture("$size-punched")
    }
    @Test fun `unfolded, a passage is recorded over`() = punch("unfolded")
    @Test @Config(qualifiers = "w384dp-h832dp-xhdpi") fun `folded, a passage is recorded over`() = punch("folded")

    private fun several(size: String) {
        instrument("Keys", "Grand Piano"); press("Create"); val keys = vm.track!!.id
        vm.edit { p -> p.addTrack(Instrument.Audio, "Voice").addTrack(Instrument.Audio, "Guitar").addTrack(Instrument.Audio, "Other") }; settle()
        val (voice, guitar, other) = vm.project.tracks.filter { it.instrument == Instrument.Audio }.map { it.id }
        vm.setTrack(null, guitar) { it.copy(input = AudioInput(2, true)) }
        tap("Arm Voice for recording"); vm.arm(guitar); settle()
        assertEquals(setOf(voice, guitar), vm.armed)
        vm.monitor(voice); vm.monitor(guitar); assertEquals(setOf(voice, guitar), vm.monitored)
        // A selected instrument is recorded beside what is armed.
        vm.selectTrack(keys); settle(); picture("$size-armed")
        vm.countIn = false; SilentEngine.recorded = 4; SilentEngine.position = 0.0
        vm.toggleRecord(); ShadowLooper.idleMainLooper(); wait { vm.recording }
        assertEquals(listOf(0, 2 or 256), SilentEngine.taken)
        SilentEngine.playing = true; SilentEngine.position = 1.0; settle(); vm.noteOn(vm.track!!, 60, 0.8f, Articulation.Open); SilentEngine.position = 2.0; settle(); vm.noteOff(vm.track!!, 60)
        picture("$size-recording-several")
        SilentEngine.playing = false; vm.stop(); wait { vm.project.track(guitar)!!.regions.isNotEmpty() }
        val p = vm.project
        assertEquals(1, p.track(keys)!!.regions.flatMap { it.notes }.size); assertTrue(p.track(other)!!.regions.isEmpty())
        val v = p.track(voice)!!.regions.single(); val g = p.track(guitar)!!.regions.single()
        assertNotEquals(v.clip!!.file, g.clip!!.file); assertEquals("a pair of inputs is as long as one", v.length, g.length, 1e-6)
        vm.undo(); assertTrue("both are one step", vm.project.track(voice)!!.regions.isEmpty() && vm.project.track(guitar)!!.regions.isEmpty())
        // With nothing armed, the selected track.
        vm.arm(voice); vm.arm(guitar); vm.selectTrack(other); settle(); assertEquals(listOf(other), vm.recordsAudio.map { it.id })
        vm.selectTrack(keys); settle(); assertTrue(vm.recordsAudio.isEmpty())
        vm.monitor(voice, false); assertEquals(setOf(guitar), vm.monitored); vm.monitor(null); assertTrue(vm.monitored.isEmpty())
        vm.selectTrack(guitar); settle(); picture("$size-input")
        assertEquals(guitar, decodeProject(encodeProject(vm.project)).tracks.single { it.input == AudioInput(2, true) }.id)
    }
    @Test fun `unfolded, several tracks are recorded at once`() = several("unfolded")
    @Test @Config(qualifiers = "w384dp-h832dp-xhdpi") fun `folded, several tracks are recorded at once`() = several("folded")

    @Test fun `notes outside the punch range are not kept`() {
        instrument("Keys", "Grand Piano"); press("Create"); val t = vm.track!!
        vm.edit { p -> p.addNote(t.id, Note(0, 0.0, 16.0, 40, 0.5f)).copy(punchOn = true, punchStart = 4.0, punchEnd = 8.0) }
        vm.toggleMidiTakes(); vm.countIn = false; vm.toggleRecord(); SilentEngine.playing = true
        for (b in listOf(1, 5, 7, 9)) { SilentEngine.position = b.toDouble(); settle(); vm.noteOn(vm.track!!, 60 + b, 0.8f, Articulation.Open); SilentEngine.position = b + 1.5; settle(); vm.noteOff(vm.track!!, 60 + b) }
        SilentEngine.playing = false; vm.stop(); settle()
        val r = regions.single(); assertTrue(r.isFolder)
        val new = r.takes.last(); assertEquals(4.0 to 4.0, r.start + new.start to new.length)
        assertEquals(listOf(65, 67), new.notes.map { it.pitch }); assertEquals("cut off at the end of the range", 4.0, new.notes.last().end, 1e-9)
    }

    private fun wait(done: () -> Boolean) { repeat(50) { if (done()) return; Thread.sleep(40); ShadowLooper.idleMainLooper(); settle() }; fail("Still waiting. ${vm.message}") }

    private fun stems(size: String) {
        val root = File(app.activity.cacheDir, "chosen").apply { deleteRecursively(); mkdirs() }
        Folder.root = root
        Robolectric.buildContentProvider(Folder::class.java).create(ProviderInfo().apply {
            authority = "test.folder"; exported = true; grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"; writePermission = readPermission
        })
        instrument("Keys", "Grand Piano"); press("Create"); tap("Add track"); instrument("Strings", "String Section"); press("Create")
        vm.edit { p -> p.tracks.fold(p) { q, t -> q.addNote(t.id, Note(0, 0.0, 1.0, 40, 0.5f)) } }
        tap("Project menu"); press("Export audio"); tap("Export every track"); tap("32-bit")
        picture("$size-stems", app.onNode(isDialog()))
        press("Cancel")
        val tree = DocumentsContract.buildTreeDocumentUri("test.folder", "root")
        vm.exportStems(tree, StemKind.Tracks, false, 24); wait { vm.export == null }
        assertEquals("" to listOf(0, 1), SilentEngine.rendered)
        val names = root.walk().filter { it.isFile }.map { it.relativeTo(root).path }.toList()
        assertEquals("silent ones are not worth a file", listOf("${vm.project.name.fileName()} tracks/01 ${vm.project.tracks[0].name}.wav"), names)
        settle(); org.robolectric.shadows.ShadowToast.getTextOfLatestToast().let { assertTrue(it, it.startsWith("1 file saved. 1 of them went over")) }
        assertFalse(File(app.activity.cacheDir, "stems").exists())
    }
    @Test fun `unfolded, stems go to a folder`() = stems("unfolded")
    @Test @Config(qualifiers = "w384dp-h832dp-xhdpi") fun `folded, stems go to a folder`() = stems("folded")

    /** A folder as another app would offer it. */
    class Folder : DocumentsProvider() {
        companion object { lateinit var root: File }
        private fun file(id: String) = if (id == "root") root else File(root, id)
        override fun onCreate() = true
        override fun queryRoots(projection: Array<String>?): Cursor = MatrixCursor(arrayOf("root_id"))
        override fun queryDocument(id: String, projection: Array<String>?): Cursor = MatrixCursor(arrayOf("document_id"))
        override fun queryChildDocuments(parent: String, projection: Array<String>?, order: String?): Cursor = MatrixCursor(arrayOf("document_id"))
        override fun isChildDocument(parent: String, id: String) = true
        override fun createDocument(parent: String, type: String, name: String): String {
            val f = File(file(parent), name)
            if (type == DocumentsContract.Document.MIME_TYPE_DIR) f.mkdirs() else f.createNewFile()
            return f.relativeTo(root).path
        }
        override fun openDocument(id: String, mode: String, signal: CancellationSignal?) = ParcelFileDescriptor.open(file(id), ParcelFileDescriptor.parseMode(mode))
    }
}
