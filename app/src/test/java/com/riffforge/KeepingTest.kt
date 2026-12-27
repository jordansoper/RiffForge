package com.riffforge

import com.riffforge.model.*
import com.riffforge.storage.*
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

private fun band() = Project().addTrack(Instrument.Guitar).addTrack(Instrument.Bass).addBus()
private val song = band().copy(bpm = 120)

class KeepingTest {
    private fun Project.with(i: Int, vararg e: EffectSlot) = updateTrack(tracks[i].id) { it.copy(effects = e.toList()) }

    // --- Plug-ins --------------------------------------------------------------------------------

    @Test fun `a plug-in is copied as it is set, or moved with all that belongs to it`() {
        val eq = EffectSlot(EffectType.Eq, bypassed = true, values = mapOf(0 to 3f)); val delay = EffectSlot(EffectType.Delay)
        val p = band().with(0, eq, delay).let { p -> p.updateTrack(p.tracks[0].id) { it.copy(automation = listOf(Automation(EffectType.Eq, 0, listOf(AutomationPoint(1.0, 2f))), Automation(null, VolumeParam, listOf(AutomationPoint(0.0, 1f))))) } }
            .let { p -> p.copy(midi = listOf(MidiLink(MidiSource(MidiKind.Control, 0, 7), MidiTarget.control(p.tracks[0].id, EffectType.Eq to 0)))) }
        val (a, b) = p.tracks.map { it.id }
        val copied = p.putEffect(a, EffectType.Eq, b, false)
        assertEquals(p.tracks[0], copied.tracks[0]); assertEquals(listOf(eq), copied.tracks[1].effects); assertTrue(copied.tracks[1].automation.isEmpty()); assertEquals(p.midi, copied.midi)
        val moved = p.putEffect(a, EffectType.Eq, b, true)
        assertEquals(listOf(delay), moved.tracks[0].effects); assertEquals(listOf(VolumeParam), moved.tracks[0].automation.map { it.param })
        assertEquals(listOf(eq), moved.tracks[1].effects); assertEquals(1, moved.tracks[1].automation.size); assertEquals(b, moved.midi.single().target.id)
        assertEquals(listOf(eq), p.putEffect(a, EffectType.Eq, MasterId, true).master.effects)
        assertEquals(listOf(eq), p.putEffect(a, EffectType.Eq, p.buses[0].id, false).buses[0].effects)
        assertSame(p, p.putEffect(a, EffectType.Reverb, b, true)); assertSame(p, p.putEffect(a, EffectType.Eq, a, true))
    }

    @Test fun `it takes the place of its kind, and needs room otherwise`() {
        val new = EffectSlot(EffectType.Eq, values = mapOf(0 to 5f))
        val full = EffectType.entries.filter { it != EffectType.Eq }.take(MaxInserts).map { EffectSlot(it) }
        val p = band().with(0, new).with(1, EffectSlot(EffectType.Gate), EffectSlot(EffectType.Eq), EffectSlot(EffectType.Delay)); val (a, b) = p.tracks.map { it.id }
        assertEquals(listOf(EffectType.Gate, EffectType.Eq, EffectType.Delay), p.putEffect(a, EffectType.Eq, b, true).tracks[1].effects.map { it.type })
        assertEquals(new, p.putEffect(a, EffectType.Eq, b, true).tracks[1].effects[1])
        val q = p.with(1, *full.toTypedArray()); assertSame(q, q.putEffect(a, EffectType.Eq, b, true))
        // A compressor that listens to the track it goes to listens to its own again.
        val duck = p.with(0, EffectSlot(EffectType.Compressor, values = mapOf(SidechainParam to p.tracks[1].slot + 1f)))
        assertNull(duck.putEffect(a, EffectType.Compressor, b, false).tracks[1].effects.first { it.type == EffectType.Compressor }.values[SidechainParam])
    }

    // --- Sends -----------------------------------------------------------------------------------

    @Test fun `a send before the fader is kept, and goes with its bus`() {
        val p = band().let { p -> val bus = p.buses[0].slot; p.updateTrack(p.tracks[0].id) { it.copy(sends = mapOf(bus to 0.5f)).sendBefore(bus, true) } }
        assertEquals(setOf(p.buses[0].slot), p.tracks[0].preSends); assertEquals(p, decodeProject(encodeProject(p)))
        assertTrue(p.deleteTrack(p.buses[0].id).tracks[0].preSends.isEmpty())
        assertTrue(p.tracks[0].sendBefore(p.buses[0].slot, false).preSends.isEmpty())
    }

    // --- What was just played -------------------------------------------------------------------------------

    private fun JustPlayed.key(pitch: Int, at: Double, length: Double, run: Int? = null, lap: Int = 0, beat: Double = 0.0, end: Double = beat, track: Long = 1) {
        down(JustPlayed.Key(track, Note(0, 0.0, 0.0, pitch), run, lap, beat, at)); up(track, pitch, end, at + length)
    }

    @Test fun `played while the song stands still, it begins at the playhead's bar`() {
        val x = JustPlayed(); assertNull(x.last(song, 0.0, 0.0, 0.0))
        x.key(40, 1.0, 0.5); x.key(41, 100.0, 0.5, track = 2)
        x.key(60, 200.0, 0.5); x.key(64, 201.0, 0.25); x.key(67, 206.0, 3.0)
        val k = x.last(song, 5.5, 5.5, 300.0)!!
        assertEquals(1L, k.track); val one = k.takes.single(); assertEquals(4.0, one.start, 1e-9)
        assertEquals("only since the last pause", listOf(60, 64, 67), one.notes.map { it.pitch })
        assertEquals(listOf(0.0, 2.0, 12.0), one.notes.map { it.start }.map { Math.round(it * 1e6) / 1e6 }); assertEquals(listOf(1.0, 0.5, 6.0), one.notes.map { Math.round(it.length * 1e6) / 1e6 })
        assertEquals(20.0, one.length, 1e-6)
    }

    @Test fun `a pause ends a phrase, and a key still down ends now`() {
        val x = JustPlayed(); x.key(60, 0.0, 0.5); x.key(62, 5.6, 0.5); x.down(JustPlayed.Key(1, Note(0, 0.0, 0.0, 64), null, 0, 0.0, 6.6))
        val n = x.last(song, 0.0, 0.0, 7.6)!!.takes.single().notes
        assertEquals(listOf(62, 64), n.map { it.pitch }); assertEquals(2.0, n[1].length, 1e-6)
    }

    @Test fun `played along with the song, it is where it was heard`() {
        val x = JustPlayed(); x.key(50, 0.0, 1.0, run = 1, beat = 1.0, end = 2.0)
        x.key(60, 10.0, 0.5, run = 2, beat = 9.0, end = 10.0); x.key(62, 30.0, 0.5, run = 2, beat = 14.5, end = 15.0)
        x.turn(JustPlayed.Turn(1, ModWheel, 0.5f, 2, 0, 10.0, 11.0)); x.turn(JustPlayed.Turn(1, ModWheel, 0.9f, 1, 0, 1.0, 1.0))
        val one = x.last(song, 0.0, 16.0, 40.0)!!.takes.single()
        assertEquals(8.0, one.start, 1e-9); assertEquals(8.0, one.length, 1e-9); assertEquals(listOf(1.0, 6.5), one.notes.map { it.start })
        val w = one.wheels.single(); assertEquals(0f, w.points.valueAt(1.0)); assertEquals(0.5f, w.points.valueAt(3.0))
    }

    @Test fun `each pass of the cycle becomes a take`() {
        val p = song.copy(loopOn = true, loopStart = 4.0, loopEnd = 8.0)
        val x = JustPlayed()
        (0..9).forEach { lap -> x.key(60 + lap, lap * 2.0, 0.5, run = 1, lap = lap, beat = 5.0, end = 6.0) }
        x.key(80, 20.0, 0.5, run = 1, lap = 9, beat = 7.5, end = 4.5)
        val k = x.last(p, 0.0, 5.0, 40.0)!!
        assertEquals(JustPlayed.MostTakes, k.takes.size); assertTrue(k.takes.all { it.start == 4.0 && it.length == 4.0 })
        assertEquals("held as it came round", 0.5, k.takes.last().notes.last().length, 1e-9)
        val made = p.addPerformances(p.tracks[0].id, k.takes).tracks[0].regions.single(); assertTrue(made.isFolder); assertEquals(8, made.takes.size)
        // Behind the cycle there are no passes.
        val y = JustPlayed(); y.key(60, 0.0, 1.0, run = 1, lap = 3, beat = 17.0, end = 18.0)
        y.last(p, 0.0, 20.0, 5.0)!!.takes.single().let { assertEquals(16.0, it.start, 1e-9); assertEquals(4.0, it.length, 1e-9) }
    }
}

@RunWith(org.robolectric.RobolectricTestRunner::class)
@Config(sdk = [36])
class VersionsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun `versions are kept while a project changes`() {
        var now = 1_760_000_000_000L; val store = ProjectStore(folder.root) { now }
        val id = "p$now"; val file = File(folder.root, "projects").walkTopDown()
        fun save(p: Project) { assertTrue(store.save(id, p)); file.filter { it.name.startsWith(id) }.forEach { it.setLastModified(now) } }
        save(Project()); now += 3_600_000; save(song); assertTrue("an empty one is not worth it", store.versions(id).isEmpty())
        val before = now; now += 700_000; save(song.copy(bpm = 90))
        assertEquals(listOf(before), store.versions(id).map { it.at }); assertEquals(120, store.version(id, before)!!.bpm); assertEquals(2, store.versions(id)[0].tracks)
        now += 30_000; save(song.copy(bpm = 91)); assertEquals("too soon", 2, store.versions(id).size.coerceAtLeast(2)); val many = store.versions(id).size
        repeat(5) { now += 1000; save(song.copy(bpm = 100 + it)) }; assertEquals(many, store.versions(id).size)
        assertTrue(store.saveVersion(id, song, "The good one")); val good = store.versions(id).first(); assertEquals("The good one", good.label)
        repeat(300) { now += 3_600_000; save(song.copy(bpm = 60 + it % 50)) }
        val all = store.versions(id); assertTrue("${all.size}", all.size in 28..36); assertTrue(good in all)
        assertEquals("the newest are all there", List(19) { 3_600_000L }, all.take(20).zipWithNext { a, b -> a.at - b.at })
        store.deleteVersion(id, good.at); assertFalse(good in store.versions(id))
    }

    @Test fun `the recordings of a version are in use`() {
        val store = ProjectStore(folder.root); val id = store.newId()
        val p = band().addTrack(Instrument.Audio).let { p -> p.updateTrack(p.tracks[2].id) { it.copy(regions = listOf(Region(90, 0.0, 4.0, clip = AudioClip("a.wav", 2.0)))) } }
        store.save(id, band()); store.saveVersion(id, p, "With audio")
        assertEquals(setOf("b.wav"), store.unused(setOf("a.wav", "b.wav")))
        assertEquals(setOf("a.wav"), store.delete(id)); assertTrue(store.versions(id).isEmpty()); assertEquals(setOf("a.wav"), store.unused(setOf("a.wav")))
    }
}
