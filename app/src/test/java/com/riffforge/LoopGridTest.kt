package com.riffforge

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import com.riffforge.model.*
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.annotation.Config

class LoopGridTest : AppTest() {
    private fun band() {
        SilentEngine.wave = FloatArray(1000) { if (it == 0) 9f else ((it * 37) % 100) / 100f }
        java.io.File(vm.audio.dir, "loop.wav").apply { parentFile!!.mkdirs() }.writeBytes(ByteArray(44 + 4 * 48000))
        app.runOnUiThread {
            vm.addingTrack = false
            vm.countIn = false
            vm.edit { p ->
                val all = listOf(Instrument.Drums, Instrument.Guitar, Instrument.Piano, Instrument.Audio).fold(p) { q, i -> q.addTrack(i) }
                val (drums, guitar, piano, audio) = all.tracks.map { it.id }
                all.addPerformances(piano, listOf(Performance(0.0, 16.0, (0..15).map { Note(0, it.toDouble(), 0.9, 60 + it % 5) })))
                    .newCell(drums, 1, RegionKind.Player).newCell(drums, 2, RegionKind.Pattern, 1)
                    .putCell(guitar, 1, Region(0, 0.0, 4.0, (0..7).map { Note(0, it * 0.5, 0.4, 40 + it % 3) }))
                    .putCell(piano, 2, Region(0, 0.0, 8.0, listOf(Note(0, 0.0, 4.0, 60), Note(0, 4.0, 4.0, 65))), loop = false)
                    .putCell(audio, 1, Region(0, 0.0, 16.0, clip = AudioClip("loop.wav")))
            }
        }
        settle(); Thread.sleep(200); settle(); tap("Live Loops")
    }
    private fun move(to: Double, playing: Boolean = true) { SilentEngine.playing = playing; SilentEngine.position = to; settle() }
    private fun state(cell: String) = app.onNodeWithContentDescription(cell).fetchSemanticsNode().config[SemanticsProperties.StateDescription]
    private fun regions(track: Int) = vm.project.tracks[track].regions.sortedBy { it.start }.map { it.start to it.end }

    private fun perform(size: String) {
        band()
        picture("$size-loops")
        tap("Drum Kit, Scene 1")  // starts playback at once
        assertEquals(0.0, vm.jam!!.now(vm.project.tracks[0].id, 0.0)!!.at, 0.0)
        move(1.0); assertEquals("Playing", state("Drum Kit, Scene 1"))
        tap("Electric Guitar, Scene 1"); assertEquals("Starting", state("Electric Guitar, Scene 1"))
        tap("Electric Guitar, Scene 1"); assertEquals("Stopped", state("Electric Guitar, Scene 1"))  // not after all
        tap("Launch Scene 2"); assertEquals("Stopping", state("Drum Kit, Scene 1")); assertEquals("Starting", state("Grand Piano, Scene 2"))
        picture("$size-loops-playing")
        move(5.0); assertEquals("Stopped", state("Drum Kit, Scene 1")); assertEquals("Playing", state("Drum Kit, Scene 2"))
        move(12.5); assertEquals("Stopped", state("Grand Piano, Scene 2"))  // once round
        tap("Return Grand Piano to the song"); move(17.0); assertTrue(vm.jam!!.now(vm.project.tracks[2].id, 17.0)!!.song)
        val before = vm.project
        app.runOnUiThread { vm.stop() }; move(17.0, false)
        assertNull(vm.jam); assertSame(before, vm.project)  // nothing was being recorded
    }
    @Test fun `unfolded, cells are launched`() = perform("unfolded")
    @Test @Config(qualifiers = "w384dp-h832dp-xhdpi") fun `folded, cells are launched`() = perform("folded")

    @Test fun `a performance is recorded into the song`() {
        band()
        tap("Record performance into the song"); assertTrue(vm.performing)
        move(0.02)
        tap("Drum Kit, Scene 1"); move(3.0); tap("Launch Scene 2"); move(16.2)
        app.runOnUiThread { vm.stop() }; SilentEngine.playing = false; settle()
        assertFalse(vm.performing); assertFalse(vm.gridShown); assertNull(vm.cell)
        assertEquals(listOf(4.0) + (1..3).map { 4.0 * it }.drop(1), regions(0).map { it.first })
        assertEquals(listOf(4.0 to 12.0), regions(2).filter { it.first == 4.0 })
        assertEquals(0.0 to 4.0, regions(2)[0])
        assertEquals(emptyList<Any>(), regions(1))
        picture("unfolded-loops-recorded")
        app.runOnUiThread { vm.undo() }; settle(); assertEquals(emptyList<Any>(), regions(0)); assertEquals(listOf(0.0 to 16.0), regions(2))
    }

    @Test fun `cells are made, edited and recorded into`() {
        band()
        val guitar = vm.project.tracks[1].id
        tap("Electric Guitar, Scene 3, empty"); press("New MIDI cell")
        val id = vm.cell!!.region.id; assertEquals(3L, vm.cell!!.scene); assertEquals(16.0, vm.region!!.length, 0.0)
        app.runOnUiThread { vm.drawNote(Note(0, 2.0, 1.0, 45)) }; settle()
        assertEquals(1, vm.region!!.notes.size); assertEquals(id, vm.regionId); assertTrue(regions(1).isEmpty())
        picture("unfolded-loops-edit")
        tap("Electric Guitar, Scene 3 options"); tap("Last 1 bars"); assertEquals(4.0, vm.region!!.length, 0.0)
        // Recording goes round with the cell.
        app.runOnUiThread { vm.toggleRecord() }; move(0.0); assertTrue(vm.recording)
        val t = vm.project.track(guitar)!!
        fun play(from: Double, to: Double, pitch: Int) { move(from); app.runOnUiThread { vm.noteOn(t, pitch, 0.8f, Articulation.Open) }; move(to); app.runOnUiThread { vm.noteOff(t, pitch) }; settle() }
        play(1.0, 1.5, 50); play(9.0, 9.5, 52); play(11.98, 12.5, 53)
        app.runOnUiThread { vm.stop() }; SilentEngine.playing = false; settle()
        assertEquals(listOf(45 to 2.0, 50 to 1.0, 52 to 1.0, 53 to 0.0), vm.project.regionOf(id)!!.notes.map { it.pitch to Math.round(it.start * 100) / 100.0 })
        app.runOnUiThread { vm.undo() }; assertEquals(1, vm.project.regionOf(id)!!.notes.size)
        assertTrue(regions(1).isEmpty())
        // From the song, and back to it.
        app.runOnUiThread { vm.showGrid(false); assertNull(vm.cell); vm.selectRegion(vm.project.tracks[2].regions[0].id); vm.regionToGrid() }; settle()
        assertEquals(16.0, vm.project.tracks[2].cell(1)!!.region.length, 0.0)
        app.runOnUiThread { vm.seek(32.0) }; move(32.0, false)
        app.runOnUiThread { vm.cellToSong(guitar, vm.project.track(guitar)!!.cell(1)!!) }; settle()
        assertEquals(listOf(32.0 to 36.0), regions(1))
    }

    @Test fun `stretched cells are ready before they are launched, and stay as they are`() {
        band()
        val audio = vm.project.tracks[3].cell(1)!!.region.id
        SilentEngine.flexed.clear()
        app.runOnUiThread { vm.edit { it.setFlex(audio, FlexMode.Slicing) }; vm.edit { p -> p.updateRegion(audio) { r -> r.copy(clip = r.clip!!.copy(flex = r.clip!!.flex!!.pin(2.0).move(1, 4.4))) } } }
        settle(); Thread.sleep(200); settle()
        assertEquals(1, SilentEngine.flexed.size)
        tap("Audio, Scene 1"); move(1.0); Thread.sleep(200); settle()
        tap("Stop Audio"); Thread.sleep(200); settle()
        assertEquals(1, SilentEngine.flexed.size)
    }
}
