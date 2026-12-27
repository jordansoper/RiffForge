package com.riffforge

import androidx.compose.ui.test.*
import com.riffforge.model.*
import com.riffforge.storage.LoopShelf
import com.riffforge.storage.LoopShelfFile
import com.riffforge.storage.decodeProject
import com.riffforge.storage.encodeProject
import com.riffforge.ui.*
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.annotation.Config
import java.io.File

class LoopsTest {
    private fun loop(name: String) = LoopBook.first { it.name == name }
    private val Project.region get() = tracks.last().regions.last()
    private fun List<Note>.outside(k: SongKey) = filter { it.pitch !in k }

    @Test fun `every loop is whole bars its instrument can play, and in its key`() {
        assertEquals(LoopBook.size, LoopBook.map { it.name }.toSet().size)
        assertTrue("${LoopBook.size}", LoopBook.size > 180); assertEquals(SoundGroup.entries.toSet(), LoopBook.map { it.instrument.group }.toSet())
        LoopBook.forEach { l ->
            val bars = l.region.length / l.meter.barLength
            assertEquals(l.name, bars, Math.round(bars).toDouble(), 1e-6)
            if (l.instrument.isKit) { assertNull(l.key); assertTrue(l.region.pattern!!.rows.all { it.pitch in l.instrument.pieces }); return@forEach }
            for (root in 0..11) for (scale in Scale.entries) {
                val r = Project(key = SongKey(root, scale)).suited(l)
                assertTrue("${l.name} in ${SongKey(root, scale).name}: ${r.notes.map { it.pitch }}", r.notes.all { n -> n.pitch in if (l.instrument.isStringed) Track(0, 0, "", l.instrument).strings.let { it.min()..it.max() + 21 } else 21..108 })
                if (scale == Scale.Major || scale == Scale.Minor) assertEquals(l.name, emptyList<Note>(), r.notes.outside(SongKey(root, scale)))
            }
        }
        // No two notes of one pitch at once.
        LoopBook.filter { it.region.notes.isNotEmpty() }.forEach { l -> l.region.notes.groupBy { it.pitch }.values.forEach { same -> same.sortedBy { it.start }.zipWithNext { a, b -> assertTrue(l.name, a.end <= b.start + 1e-6) } } }
    }

    @Test fun `a loop goes to the nearest key, and minor to the relative of major`() {
        assertEquals(3, SongKey(0).shiftTo(SongKey(3))); assertEquals(-5, SongKey(0).shiftTo(SongKey(7))); assertEquals(6, SongKey(0).shiftTo(SongKey(6)))
        assertEquals("C minor in a song in C major is A minor", -3, SongKey(0, Scale.Minor).shiftTo(SongKey(0)))
        assertEquals("C major in A minor stays", 0, SongKey(0).shiftTo(SongKey(9, Scale.Minor)))
        assertEquals("and in D dorian, the same notes", 0, SongKey(0).shiftTo(SongKey(2, Scale.Dorian)))
        // Of the same kind, each note goes to its step of the scale.
        val dorian = Project(key = SongKey(0, Scale.Dorian)).suited(loop("Far Shore Cello"))
        assertEquals(emptyList<Note>(), dorian.notes.outside(SongKey(0, Scale.Dorian)))
    }

    @Test fun `what is put in follows the key from then on, wherever it goes in between`() {
        val l = loop("Daylight Piano")
        val p = Project(key = SongKey(2)).addLoop(l, 4.0, 2)
        assertEquals("Daylight Piano", p.tracks.single().name); assertEquals(listOf(4.0, 20.0), p.tracks[0].regions.map { it.start })
        assertEquals(l.region.notes.map { it.pitch + 2 }, p.region.notes.map { it.pitch })
        val round = listOf(6, 7, 11, 1, 5, 9, 0, 2).fold(p) { q, k -> q.withKey(SongKey(k)) }
        assertEquals(p.tracks, round.tracks)
        val minor = p.withKey(SongKey(9, Scale.Minor))
        assertEquals("in A minor it is C major", l.region.notes.map { it.pitch }, minor.region.notes.map { it.pitch }); assertEquals(SongKey(0), minor.region.inKey!!.key)
        assertEquals(p.tracks, minor.withKey(SongKey(2)).tracks)
        assertEquals(p, decodeProject(encodeProject(p)))
        // Not if it was told to stay, and other regions never.
        assertEquals(p.region.notes, p.followKey(p.region.id, false).withKey(SongKey(5)).region.notes)
        assertEquals(p.tracks, p.withKey(null).tracks)
        assertEquals("other regions join in when asked", p.region.notes.map { it.pitch + 1 }, p.followKey(p.region.id, false).followKey(p.region.id, true).withKey(SongKey(3)).region.notes.map { it.pitch })
    }

    @Test fun `a song without a key gets one from its first loop, or from its notes`() {
        assertEquals(SongKey(0, Scale.Minor), Project().addLoop(loop("Skyline Bass"), 0.0, 1).key)
        assertNull(Project().addLoop(loop("Basic rock Drums"), 0.0, 1).key)
        val inG = Project().addLoop(loop("Daylight Piano"), 0.0, 1).withKey(SongKey(7)).copy(key = null)
        val p = inG.addLoop(loop("Daylight Bass"), 0.0, 1)
        assertEquals(inG.likelyKey(), p.key); assertEquals(emptyList<Note>(), p.region.notes.outside(p.key!!))
    }

    @Test fun `drums fit the kit, and tracks take what they can play`() {
        val p = Project().addTrack(Instrument.StudioKit).addTrack(Instrument.Piano)
        val drums = LoopBook.first { it.instrument == Instrument.DrumMachine }
        assertTrue(p.tracks[0].takes(drums)); assertFalse(p.tracks[1].takes(drums)); assertTrue(p.tracks[1].takes(loop("Daylight Bass"))); assertFalse(p.tracks[0].takes(loop("Daylight Bass")))
        val on = p.addLoop(drums, 0.0, 1, p.tracks[0].id).refreshed(p)
        assertEquals(2, on.tracks.size); assertTrue(on.tracks[0].regions[0].notes.isNotEmpty()); assertTrue(on.tracks[0].regions[0].notes.all { it.pitch in Instrument.StudioKit.pieces })
        val cell = p.loopToCell(loop("Daylight Bass"), p.tracks[1].id, p.scenes[0].id)
        assertEquals("Daylight Bass", cell.tracks[1].cells.single().region.name); assertEquals(p, p.loopToCell(drums, p.tracks[1].id, p.scenes[0].id))
        val full = (1..MaxTracks).fold(Project()) { q, _ -> q.addTrack(Instrument.Piano) }
        assertEquals(full, full.addLoop(drums, 0.0, 1))
    }

    @Test fun `audio follows the tempo and the key, at most half an octave away`() {
        val l = audioLoop("Riff", "Rock", "riff.wav", 4.0, 8.0, FlexMode.Polyphonic, SongKey(9, Scale.Minor), TimeSignature(4, 4))
        val p = Project(bpm = 60, key = SongKey(9, Scale.Minor)).addLoop(l, 4.0, 1)
        assertEquals(Instrument.Audio, p.tracks[0].instrument); assertEquals(8.0, p.region.length, 0.0)
        fun Project.plan() = region.pieces(tempo).single().plan
        assertEquals(8.0, p.plan()!!.length, 1e-9); assertEquals(4.0, p.plan()!!.source(8.0), 1e-9); assertNull(p.copy(bpm = 120).plan())
        val up = p.copy(bpm = 120).withKey(SongKey(0, Scale.Minor))
        assertEquals(3, up.region.clip!!.flex!!.transpose); assertEquals(listOf(4.0, 4.0, 2.0, 3.0).drop(1), up.plan()!!.encode().toList().subList(1, 4))
        assertNotEquals(p.plan()!!.name, up.plan()!!.name)
        val far = (0..11).map { up.withKey(SongKey(it, Scale.Minor)).region.clip!!.flex!!.transpose }
        assertEquals((-5..6).toSet(), far.toSet())
        assertEquals("the same way there from anywhere", far, (0..11).map { up.withKey(SongKey(7)).withKey(SongKey(1, Scale.Minor)).withKey(SongKey(it, Scale.Minor)).region.clip!!.flex!!.transpose })
    }

    @Test fun `any audio region can be transposed`() {
        val p = Project().addTrack(Instrument.Audio).let { it.addClip(it.tracks[0].id, AudioClip("a.wav", 1.0), 4.0, 4.0) }
        assertEquals(-24..24, p.region.transposable)
        val up = p.transposeRegion(p.region.id, 5)
        assertEquals(5, up.region.clip!!.flex!!.transpose); assertEquals(8.0, up.region.length, 0.0); assertEquals(-29..19, up.region.transposable)
        assertEquals(up, up.transposeRegion(up.region.id, 20)); assertNull("back again it is the file", up.transposeRegion(up.region.id, -5).region.pieces(up.tempo).single().plan)
    }

    @Test fun `a region becomes a loop and is itself again`() {
        val p = Project(key = SongKey(4, Scale.Minor)).addLoop(loop("Highway Lead Guitar"), 8.0, 1)
        val l = p.loopOf(p.region.id, "Mine", "Rock", true)!!
        val back = p.addLoop(l, 32.0, 1)
        fun Project.sound() = region.notes.map { Triple(it.pitch, it.start, it.length) }
        assertEquals(p.sound(), back.sound()); assertEquals(p.tracks[0].effects, back.tracks.last().effects); assertEquals(p.region.inKey!!.key, l.key)
        assertNull(p.loopOf(p.region.id, "Mine", "Rock", false)!!.key)
    }

    @Test fun `trying one out leaves the song as it was`() {
        val p = Project(bpm = 90, key = SongKey(2)).addTrack(Instrument.Piano).let { q -> q.addNote(q.tracks[0].id, Note(0, 0.0, 1.0, 60)) }
        val alone = p.trying(loop("Daylight Bass"), 8.0, true)
        assertEquals(1, alone.tracks.size); assertEquals(Triple(true, 8.0, 24.0), Triple(alone.loopOn, alone.loopStart, alone.loopEnd)); assertEquals(8.0, alone.tracks[0].regions.single().start, 0.0)
        val along = p.updateTrack(p.tracks[0].id) { it.copy(soloed = true) }.let { it.trying(loop("Basic rock Drums"), 4.0, false) to it }
        assertEquals(along.second.tracks[0], along.first.tracks[0]); assertTrue("it is heard beside a solo", along.first.tracks[1].soloed); assertTrue(along.first.tracks[1].regions.all { it.notes.isNotEmpty() })
    }

    @Test fun `file names tell tempo and key`() {
        assertEquals(SongKey(9, Scale.Minor), guessKey("Bass Am 120bpm")); assertEquals(SongKey(6), guessKey("piano_F#maj")); assertEquals(SongKey(10, Scale.Minor), guessKey("Pad Bbmin")); assertEquals(SongKey(3), guessKey("Lead Eb"))
        assertNull(guessKey("A Beat")); assertNull(guessKey("Drums 90")); assertNull(guessKey("Guitar"))
        assertEquals(16.0, guessBeats("Loop 120bpm", 8.0, 90.0, 4.0), 0.0); assertEquals(8.0, guessBeats("Loop", 4.1, 118.0, 4.0), 0.0); assertEquals(3.0, guessBeats("Waltz", 1.5, 120.0, 3.0), 0.0)
    }
}

abstract class LoopLibraryTest(private val size: String) : AppTest() {
    @Test fun `loops are heard, kept and put in the song`() {
        app.runOnUiThread { vm.addingTrack = false; vm.loops = LoopDesk() }; settle()
        app.onNodeWithContentDescription("Hear Basic rock Drums").assertExists(); picture("loops-$size", app.onNode(isDialog()))
        tap("Hear Basic rock Drums"); assertEquals("Basic rock Drums", vm.tried?.name); assertTrue(vm.project.tracks.isEmpty())
        picture("loops-heard-$size", app.onNode(isDialog())); tap("Stop Basic rock Drums"); assertNull(vm.tried)
        tap("Add Basic rock Drums to favourites"); tap("Loops: Bass"); tap("Put in Daylight Bass")
        assertEquals(listOf("Daylight Bass"), vm.project.tracks.map { it.name }); assertEquals(SongKey(0), vm.project.key)
        app.onNode(hasSetTextAction()).performTextInput("daylight piano"); settle(); app.onNodeWithContentDescription("Hear Daylight Bass").assertDoesNotExist()
        tap("Put loops on Daylight Bass, with its own sound"); tap("Put in Daylight Piano")
        assertEquals(1, vm.project.tracks.size); assertEquals(2, vm.project.tracks[0].regions.size)
        tap("Clear"); tap("Loops: Favourites"); app.onNodeWithContentDescription("Hear Basic rock Drums").assertExists()
        press("Done"); assertNull(vm.loops)
        // One of the player's own, from a region.
        app.runOnUiThread { vm.regionDialog = RegionDialog.Loop }; settle(); picture("loop-save-$size", app.onNode(isDialog())); press("Save")
        assertEquals(vm.project.region(vm.regionId!!).name, vm.loopShelf.loops.single().name)
        app.runOnUiThread { vm.setKey(SongKey(2)) }; settle(); assertEquals(SongKey(2), vm.region!!.inKey!!.key)
        // And in a cell only what its track can play.
        val t = vm.project.tracks[0].id; val s = vm.project.scenes[0].id
        app.runOnUiThread { vm.loops = LoopDesk(t, s) }; settle(); app.onNodeWithContentDescription("Loops: Drums").assertDoesNotExist()
        tap("Loops: My loops"); tap("Put in ${vm.loopShelf.loops[0].name}"); assertEquals(1, vm.project.tracks[0].cells.size); assertNull(vm.loops)
    }
    private fun Project.region(id: Long) = regionOf(id)!!

    @Test fun `loops are kept in a file`() {
        val file = File.createTempFile("loops", ".json")
        try {
            val shelf = LoopShelf(listOf(LoopBook.first { it.key != null }.copy(name = "Mine")), setOf("own:Mine")); assertTrue(LoopShelfFile(file).save(shelf)); assertEquals(shelf, LoopShelfFile(file).load())
            file.writeText("?"); assertEquals(LoopShelf(), LoopShelfFile(file).load())
        } finally { file.parentFile!!.listFiles()!!.filter { it.name.startsWith(file.name) }.forEach { it.delete() } }
    }

    @Test fun `an audio file becomes a loop`() {
        val file = File(vm.audio.dir, "Groove Am 120bpm.wav").apply { writeBytes(ByteArray(44 + 4 * 48000 * 4).also { it[22] = 1 }) }
        app.runOnUiThread { vm.addingTrack = false; vm.loops = LoopDesk() }; settle(); tap("Make a loop of an audio file"); tap("Groove Am 120bpm")
        val end = System.currentTimeMillis() + 5000
        while (app.onAllNodes(hasText("so it was made at 120.0 BPM", substring = true)).fetchSemanticsNodes().isEmpty() && System.currentTimeMillis() < end) { Thread.sleep(20); org.robolectric.shadows.ShadowLooper.idleMainLooper(); settle() }
        picture("loop-audio-$size", app.onAllNodes(isDialog()).onLast()); press("Save")
        val l = vm.loopShelf.loops.single()
        assertEquals(SongKey(9, Scale.Minor), l.key); assertEquals(FlexMode.Polyphonic, l.region.clip!!.flex!!.mode)
        tap("Put in Groove Am 120bpm"); assertEquals(Instrument.Audio, vm.project.tracks.single().instrument); file.delete()
    }
}
class UnfoldedLoopsTest : LoopLibraryTest("unfolded")
@Config(qualifiers = "w384dp-h832dp-xhdpi") class FoldedLoopsTest : LoopLibraryTest("folded")
