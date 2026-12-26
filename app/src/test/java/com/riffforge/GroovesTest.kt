package com.riffforge

import com.riffforge.model.*
import com.riffforge.storage.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

class GroovesTest {
    private val four = TimeSignature(4, 4); private val seven = TimeSignature(7, 8)
    private fun beat(n: String) = Beats.first { it.name == n }
    private fun fill(n: String) = Fills.first { it.name == n }
    private fun kit(i: Instrument = Instrument.Drums, p: Project = Project()) = p.addTrack(i)
    private val Project.id get() = tracks[0].id
    private val Project.regions get() = tracks[0].regions

    @Test fun `every beat fills whole bars of its meter and every fill fits somewhere`() {
        assertEquals(Beats.size, Beats.map { it.name }.toSet().size); assertEquals(Fills.size, Fills.map { it.name }.toSet().size)
        for (b in Beats) {
            val bars = b.beats / b.meter!!.barLength
            assertTrue("${b.name} $bars", bars >= 1 - 1e-6 && abs(bars - bars.roundToInt()) < 1e-6 && b.meter in TimeSignature.Presets)
            assertTrue(b.name, b.pattern.rows.map { it.pitch }.toSet().size == b.pattern.rows.size && b.pattern.rows.all { r -> r.steps.keys.all { it < b.pattern.length } })
            assertTrue(b.name, b.pattern.length <= MaxSteps)
        }
        for (m in TimeSignature.Presets) { assertTrue("$m", Beats.count { it.meter == m } >= 2); assertTrue("$m ${fillsFor(m).size}", fillsFor(m).size >= 3) }
        for (f in Fills) assertTrue(f.name, TimeSignature.Presets.any { f.fits(it) })
        // Fills in threes and in twos do not mix.
        assertFalse(fill("Six down the toms").fits(four)); assertFalse(fill("Snare to toms").fits(TimeSignature(6, 8))); assertTrue(fill("Snare to toms").fits(seven)); assertFalse(fill("Down the toms").fits(TimeSignature(3, 4)))
    }

    @Test fun `any meter has a beat`() {
        for (n in 1..19) for (d in listOf(2, 4, 8, 16)) {
            val m = TimeSignature(n, d); val b = beatsFor(m)
            assertTrue("$m", b.isNotEmpty() && b.all { it.fits(m) && it.pattern.rows.any { r -> r.steps.isNotEmpty() } && (it.beats / m.barLength).let { x -> abs(x - x.roundToInt()) < 1e-6 } })
        }
    }

    @Test fun `every beat with every fill can be played on every kit`() {
        for (k in Kits) for (m in TimeSignature.Presets) for (b in beatsFor(m)) for (f in fillsFor(m)) {
            val base = kit(k, Project(timeSignature = m))
            val p = base.putDrums(listOf(base.id), DrumRun(b, f, 4, 2, true, m), 0).refreshed(base); val at = "$k $m ${b.name} ${f.name}"
            assertEquals(at, 4 * m.barLength, p.regions.sumOf { it.length }, 1e-6)
            p.regions.zipWithNext { x, y -> assertEquals(at, x.end, y.start, 1e-6) }
            p.regions.forEach { r ->
                assertTrue(at, r.notes.isNotEmpty() && r.pattern != null)
                r.notes.forEach { n -> assertTrue("$at $n", n.pitch in k.pieces && n.start >= 0 && n.start < r.length && n.velocity in 0.05f..1f) }
                r.notes.groupBy { it.pitch }.values.forEach { l -> l.sortedBy { it.start }.zipWithNext { x, y -> assertTrue(at, x.end <= y.start + 1e-6) } }
            }
            assertSame(p, p.refreshed(p))
        }
    }

    @Test fun `fills come at the end of each group with a crash after`() {
        val base = kit()
        val p = base.putDrums(listOf(base.id), DrumRun(beat("Basic rock"), fill("Snare to toms"), 8, 4, true, four), 0).refreshed(base)
        assertEquals(listOf(0.0 to 14.0, 14.0 to 2.0, 16.0 to 14.0, 30.0 to 2.0), p.regions.map { it.start to it.length })
        assertEquals(listOf("Basic rock", "Snare to toms", "Basic rock", "Snare to toms"), p.regions.map { it.name })
        for (i in listOf(0, 2)) { val first = p.regions[i].notes.filter { it.start < 0.1 }.map { it.pitch }; assertTrue(49 in first && 36 in first && 42 !in first); assertEquals(1, p.regions[i].notes.count { it.pitch == 49 }) }
        // No fills, a fill every bar, and an odd bar left over.
        assertEquals(1, DrumRun(beat("Punk"), fill("Snare to toms"), 8, 0, false, four).pieces().size)
        assertEquals(listOf(4.0, 4.0), DrumRun(beat("Punk"), fill("Down the toms"), 2, 1, false, four).pieces().map { it.second })
        assertEquals(listOf(14.0, 2.0, 4.0), DrumRun(beat("Punk"), fill("Snare to toms"), 5, 4, false, four).pieces().map { it.second })
    }

    @Test fun `what was there is replaced and the rest carries on`() {
        val base = kit()
        val a = base.putDrums(listOf(base.id), DrumRun(beat("Basic rock"), null, 8, 0, true, four), 0).refreshed(base)
        val b = a.putFill(listOf(a.id), fill("Snare to toms"), 3).refreshed(a)
        assertEquals(listOf(0.0 to 14.0, 14.0 to 2.0, 16.0 to 16.0), b.regions.map { it.start to it.length }); assertTrue(b.regions.all { it.pattern != null }); assertNull(b.regions[2].pattern!!.crash)
        // Cut where a two-bar beat does not start again: what follows keeps its notes.
        val two = base.putDrums(listOf(base.id), DrumRun(beat("Two-bar rock"), null, 4, 0, false, four), 0).refreshed(base)
        val c = two.putFill(listOf(two.id), fill("Snare to toms"), 0).refreshed(two)
        assertNull(c.regions[2].pattern); assertEquals(two.regions[0].notes.count { it.start >= 4 - 1e-6 }, c.regions[2].notes.size)
        // Only kits, and only those asked for.
        val more = base.addTrack(Instrument.Piano).addTrack(Instrument.JazzKit).let { q -> q.putDrums(q.tracks.take(2).map { it.id }, DrumRun(beat("Punk"), null, 2, 0, false, four), 0) }
        assertEquals(listOf(1, 0, 0), more.tracks.map { it.regions.size })
    }

    @Test fun `another meter comes along and goes again`() {
        val run = DrumRun(beat("Metal seven"), fill("Snare to toms"), 2, 2, false, seven)
        val base = kit()
        assertEquals(seven, base.putDrums(listOf(base.id), run, 0).timeSignature); assertTrue(base.putDrums(listOf(base.id), run, 0).meterChanges.isEmpty())
        val end = base.putDrums(listOf(base.id), run, 4); assertEquals(listOf(MeterChange(4, seven)), end.meterChanges); assertEquals(16.0, end.regions[0].start, 0.0)
        val long = base.putDrums(listOf(base.id), DrumRun(beat("Punk"), null, 16, 0, false, four), 0)
        val mid = long.putDrums(listOf(long.id), run, 4).refreshed(long)
        assertEquals(listOf(MeterChange(4, seven), MeterChange(6, four)), mid.meterChanges); assertEquals(four, mid.timeSignature)
        val start = long.putDrums(listOf(long.id), run, 0); assertEquals(seven, start.timeSignature); assertEquals(listOf(MeterChange(2, four)), start.meterChanges)
        assertEquals(4, mid.barsIn(four, 0, 8)); assertEquals(8, mid.barsIn(seven, 0, 8)); assertEquals(8, mid.barsIn(four, 6, 8))
    }

    @Test fun `the timekeeper moves and the feel changes`() {
        val p = beat("Basic rock").pattern
        val ride = p.on(Timekeeper.Ride); assertEquals(p.rows.first { it.pitch == 42 }.steps, ride.rows.first { it.pitch == 51 }.steps); assertTrue(ride.rows.none { it.pitch == 42 })
        assertEquals(p, p.on(Timekeeper.Own)); assertEquals(p, p.on(Timekeeper.Closed))
        assertEquals(p.rows.first { it.pitch == 38 }, ride.rows.first { it.pitch == 38 })
        assertTrue(p.louder(0.5f).rows.flatMap { it.steps.values }.maxOf { it.velocity } < 0.5f)
        // Double time in seven still starts each bar on its first step.
        val d = beat("Metal seven").pattern.let { it.copy(rate = it.rate * GrooveFeel.Double.rate, human = 0f) }.perform(7.0)
        for (at in listOf(0.0, 1.75, 3.5, 5.25)) assertTrue(d.any { it.pitch == 52 && abs(it.start - at) < 1e-6 })
    }

    @Test fun `human feel is loose but always the same`() {
        val p = beat("Basic rock").pattern
        val exact = p.copy(human = 0f).perform(16.0); val loose = p.copy(human = 1f).perform(16.0)
        assertEquals(loose, p.copy(human = 1f).perform(16.0)); assertEquals(exact.size, loose.size)
        assertTrue(exact.zip(loose).all { (a, b) -> abs(a.start - b.start) <= 0.026 }); assertTrue(exact.zip(loose).count { (a, b) -> a.start != b.start } > exact.size / 2)
        // Passes differ.
        val hats = loose.filter { it.pitch == 42 }.sortedBy { it.start }; assertNotEquals(hats[1].velocity, hats[9].velocity)
    }

    @Test fun `own beats are kept and projects keep theirs`() {
        val file = File.createTempFile("beats", ".json"); val mine = listOf(beat("Punk").copy(name = "Mine"), fill("Snare pickup").copy(name = "Mine too"))
        assertTrue(BeatLibrary(file).save(mine)); assertEquals(mine, BeatLibrary(file).load()); file.writeText("x"); assertTrue(BeatLibrary(file).load().isEmpty())
        val base = kit(); val p = base.putDrums(listOf(base.id), DrumRun(beat("Punk"), fill("Fast snare"), 4, 4, true, four), 0).refreshed(base)
        assertEquals(p, decodeProject(encodeProject(p)))
    }
}
