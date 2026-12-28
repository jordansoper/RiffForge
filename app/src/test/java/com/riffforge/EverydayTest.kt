package com.riffforge

import com.riffforge.model.*
import com.riffforge.share.*
import com.riffforge.storage.*
import com.riffforge.ui.fits
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Moving tracks, templates, project files and what the player keeps for every project. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class EverydayTest {
    @get:Rule val folder = TemporaryFolder()

    private fun tracks(n: Int) = (1..n).fold(Project()) { p, i -> p.addTrack(Instrument.Piano, "T$i") }
    private fun Project.id(n: String) = channels.first { it.name == n }.id
    private fun Project.names() = tracks.joinToString(" ") { it.name.drop(1) + if (it.stack != null) "*" else "" }

    @Test fun `a track goes where it is dropped`() {
        val p = tracks(4)
        assertEquals("2 3 1 4", p.dropLine(p.id("T1"), 3).names()); assertEquals("4 1 2 3", p.dropLine(p.id("T4"), 0).names()); assertEquals("2 3 4 1", p.dropLine(p.id("T1"), 4).names())
        for (at in listOf(1, 2)) assertEquals(p, p.dropLine(p.id("T2"), at))
    }

    @Test fun `a track joins the stack it is dropped in, and leaves it`() {
        // Lines: 1, the stack, 2*, 3*, 4, 5.
        val q = tracks(5); val p = q.addStack(setOf(q.id("T2"), q.id("T3")), StackKind.Summing)!!; val s = p.stacks[0]
        assertEquals("1 2* 3* 4 5", p.names())
        val joined = p.dropLine(p.id("T5"), 3); assertEquals("1 2* 5* 3* 4", joined.names()); assertEquals(s.bus, joined.track(p.id("T5"))!!.output)
        assertEquals("5 1 2* 3* 4", p.dropLine(p.id("T5"), 0).names())
        assertEquals("1 3* 2* 4 5", p.dropLine(p.id("T2"), 4).names())
        val left = p.dropLine(p.id("T2"), 5); assertEquals("1 3* 4 2 5", left.names()); assertNull(left.track(p.id("T2"))!!.output)
        assertEquals("1 2* 3 4 5", p.dropLine(p.id("T3"), 4).names())
        assertEquals("1 2* 3* 5 4", p.dropLine(p.id("T5"), 4).names())
        // The stack itself, by its bus. Dropped among another's tracks it goes below them.
        val line = p.lines()[1].id
        assertEquals("4 2* 3* 5 1".split(' ').sorted(), p.dropLine(line, 6).names().split(' ').sorted()); assertEquals("1 4 5 2* 3*", p.dropLine(line, 6).names()); assertEquals("2* 3* 1 4 5", p.dropLine(line, 0).names())
        val two = p.addStack(setOf(p.id("T4"), p.id("T5")), StackKind.Folder)!!
        assertEquals("1 4* 5* 2* 3*", two.dropLine(line, 6).names())
        // Every drop leaves whole stacks and all tracks.
        for (l in two.lines()) for (at in 0..two.lines().size) {
            val r = two.dropLine(l.id, at); assertEquals(5, r.tracks.size); assertEquals(r.tracks.map { it.id }, r.lines().mapNotNull { x -> x.track?.takeIf { it.instrument.isTrack }?.id })
        }
    }

    @Test fun `starters are whole projects`() {
        for (s in Starters) { val p = s.build(); assertTrue(s.name, p.tracks.size in 4..MaxTracks); assertEquals(p.tracks.size, p.tracks.distinctBy { it.name }.size); assertEquals(p, decodeProject(encodeProject(p))); assertTrue(p.tracks.all { it.regions.isEmpty() }) }
        assertEquals(3, Starters.first { it.name == "Orchestra" }.build().stacks.size)
    }

    @Test fun `templates keep the tracks, and their audio is not deleted`() {
        val store = ProjectStore(folder.root)
        val p = Project("Song", bpm = 99, chords = listOf(ChordChange(0.0, Chord(0, ChordType.entries[0])))).addTrack(Instrument.Audio, "Voice").let { it.updateTrack(it.tracks[0].id) { t -> t.copy(color = 9, regions = listOf(Region(5, 0.0, 4.0, clip = AudioClip("a.wav")))) } }
        store.save("p1", p)
        store.saveTemplate(p.asTemplate("Bare", false)); val bare = store.template(store.templates().single().id)!!
        assertEquals(listOf(99, 9, 0, 0), listOf(bare.bpm, bare.tracks[0].color, bare.tracks[0].regions.size, bare.chords.size))
        store.saveTemplate(p.asTemplate("Full", true)); store.saveTemplate(p.asTemplate("full", true).copy(bpm = 50))
        assertEquals(listOf("Bare", "full"), store.templates().map { it.name }); val full = store.templates()[1].id
        assertEquals(50, store.template(full)!!.bpm); assertEquals(1, store.list().size)
        assertEquals(emptySet<String>(), store.delete("p1")); assertEquals(setOf("a.wav"), store.deleteTemplate(full))
    }

    @Test fun `what the player keeps comes back`() {
        val f = File(folder.root, "sounds.json"); val slot = EffectSlot(EffectType.Compressor, values = mapOf(0 to -20f, SidechainParam to 4f))
        val s = SoundShelf(setOf("Drum Kit"), listOf(SavedSound("Mine", Instrument.Synth, listOf(slot), mapOf(SynthParam.entries[0] to 1f))), listOf(SavedChain("C", listOf(slot.portable()))), listOf(SavedSettings("S", slot)))
        assertTrue(SoundShelfFile(f).save(s)); assertEquals(s, SoundShelfFile(f).load()); assertFalse(SidechainParam in slot.portable().values)
        f.writeText("{broken"); assertEquals(SoundShelf(), SoundShelfFile(f).load()); assertTrue(folder.root.list()!!.any { "unreadable" in it })
    }

    @Test fun `sounds are found by what they are made of`() {
        fun found(s: String) = SoundLibrary.filter { it.fits(s) }.map { it.name }
        assertTrue("Glass Clean Guitar" in found("clean gui")); assertTrue(found("brass").containsAll(listOf("Trumpet", "Tuba"))); assertTrue(found("reverb").isNotEmpty()); assertEquals(emptyList<String>(), found("kazoo"))
    }

    // --- Project files ---------------------------------------------------------------------------

    private inner class Here(name: String) { val home = folder.newFolder(name); val audio = AudioLibrary(File(home, "audio")); val captures = CaptureLibrary(File(home, "captures").apply { mkdirs() }); val shelves = Shelves(audio, captures)
        fun wav(name: String, seed: Long) = WavFile(File(audio.dir, name)).use { w -> val r = java.util.Random(seed); w.write(listOf(FloatArray(40_000) { r.nextFloat() })) }
        fun files() = audio.dir.list()!!.sorted() + captures.dir.list()!!.sorted() }
    private fun song() = Project("Song").addTrack(Instrument.Audio, "Voice", listOf(EffectSlot(EffectType.Neural, capture = "amp.nam"))).let { it.updateTrack(it.tracks[0].id) { t -> t.copy(regions = listOf(Region(5, 0.0, 4.0, clip = AudioClip("a.wav")), Region(6, 4.0, 4.0, clip = AudioClip("b.wav")))) } }
    private fun packed(from: Here, app: String = "1.0") = ByteArrayOutputStream().also { from.wav("a.wav", 1); from.wav("b.wav", 2); File(from.captures.dir, "amp.nam").writeText("{amp}"); ProjectFile.write(it, "p7", song(), 1234, app, from.shelves) }.toByteArray()

    @Test fun `a project file holds everything`() {
        val from = Here("a"); val to = Here("b"); val bytes = packed(from); to.wav("a.wav", 9); to.wav("other.wav", 2)
        val u = ProjectFile.read(ByteArrayInputStream(bytes), "1.0", to.shelves)
        assertEquals("p7" to 1234L, u.id to u.modified); assertEquals(listOf("a (2).wav", "other.wav"), u.project.tracks[0].regions.map { it.clip!!.file })
        assertEquals(listOf("a (2).wav", "a.wav", "other.wav", "amp.nam"), to.files())
        assertArrayEquals(File(from.audio.dir, "a.wav").readBytes(), File(to.audio.dir, "a (2).wav").readBytes())
        // Opened where it was made, it uses the files that are there.
        assertEquals(song(), ProjectFile.read(ByteArrayInputStream(bytes), "1.0", from.shelves).project); assertEquals(3, from.files().size)
    }

    @Test fun `a bad file is refused and leaves nothing`() {
        val to = Here("b"); val bytes = packed(Here("a"))
        fun says(b: ByteArray, app: String = "1.0"): String { val e = runCatching { ProjectFile.read(ByteArrayInputStream(b), app, to.shelves) }.exceptionOrNull(); assertTrue("$e", e is ShareException); assertEquals(emptyList<String>(), to.files()); return e!!.message!! }
        assertTrue("not a RiffForge" in says("hello".encodeToByteArray())); assertTrue("not a RiffForge" in says(ByteArray(0)))
        assertTrue("newer" in says(bytes, "0.9"))
        for (cut in listOf(bytes.size / 3, bytes.size * 2 / 3)) says(bytes.copyOf(cut))
        fun again(f: (String, ByteArray) -> ByteArray?) = ByteArrayOutputStream().also { o -> ZipOutputStream(o).use { z -> ZipInputStream(ByteArrayInputStream(bytes)).use { i -> while (true) { val e = i.nextEntry ?: break; f(e.name, i.readBytes())?.let { z.putNextEntry(ZipEntry(e.name)); z.write(it) } } } } }.toByteArray()
        assertTrue("missing" in says(again { n, b -> b.takeIf { n != "files/1" } }))
        assertTrue("damaged" in says(again { n, b -> if (n == "files/0") b.also { it[500] = (it[500] + 1).toByte() } else b }))
        assertTrue("damaged" in says(again { n, b -> if (n == "files/0") b + b else b }))
    }

    // --- Copies outside the app ------------------------------------------------------------------

    private inner class Drawer : Outside {
        val files = LinkedHashMap<String, Pair<String, ByteArray>>(); var made = 0; var full = false
        override val where = "Documents/RiffForge"
        override fun put(name: String, old: String?, write: (java.io.OutputStream) -> Unit): String {
            val out = ByteArrayOutputStream(); write(out); if (full) throw java.io.IOException("No space")
            files.remove(old); return "${++made}".also { files[it] = name to out.toByteArray() }
        }
        override fun has(ref: String) = ref in files
        override fun delete(ref: String) { files.remove(ref) }
    }

    @Test fun `every project has one copy, as new as itself`() {
        val here = Here("a"); packed(here); val out = Drawer(); val book = File(here.home, "copies.json")
        fun copies() = Copies(book, out, here.shelves, "1.0")
        copies().keep("p7", 1000) { song() }
        assertEquals("Song.riffforge", out.files.values.single().first); assertTrue(copies().holds("p7", 1000)); assertFalse(copies().holds("p7", 2000))
        copies().keep("p7", 1000) { fail("it is there already"); null }
        // Renamed: the new one takes the old one's place.
        copies().keep("p7", 2000) { song().copy(name = "Tune") }; assertEquals(listOf("Tune.riffforge"), out.files.values.map { it.first })
        // One that fails leaves the last, and is tried again.
        out.full = true; assertNotNull(runCatching { copies().keep("p7", 3000) { song() } }.exceptionOrNull()); assertEquals(listOf("Tune.riffforge"), out.files.values.map { it.first })
        out.full = false; assertFalse(copies().holds("p7", 3000)); copies().keep("p7", 3000) { song() }; assertEquals(1, out.files.size)
        // One that the user has deleted is made again, and there is none of an empty project.
        out.files.clear(); copies().keep("p7", 3000) { song() }; assertEquals(1, out.files.size); copies().keep("p8", 1) { null }; assertEquals(1, out.files.size)
        // It can be opened where nothing else is left.
        val bytes = out.files.values.single().second; assertEquals("p7" to 3000L, ProjectFile.about(ByteArrayInputStream(bytes))); assertNull(ProjectFile.about(ByteArrayInputStream(ByteArray(9))))
        val to = Here("b"); assertEquals("Song", ProjectFile.read(ByteArrayInputStream(bytes), "1.0", to.shelves).project.name); assertEquals(listOf("a.wav", "b.wav", "amp.nam"), to.files())
        copies().forget("p7"); assertEquals(0, out.files.size); copies().forget("p7")
    }
}
