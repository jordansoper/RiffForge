package com.riffforge

import com.riffforge.model.*
import com.riffforge.storage.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

/** Drummers who play along with a riff, from notes or from a recording. */
class RiffTest {
    private val gallop = listOf(0.0, 0.5, 0.75, 1.0, 1.5, 1.75, 2.0, 2.5, 2.75, 3.0, 3.5, 3.75)
    /** Steps of [hits] in every bar, the first of each an accent and the rest muted. */
    private fun riff(hits: List<Double> = gallop, bars: Int = 8, late: Double = 0.0, meter: TimeSignature = TimeSignature(4, 4)): Project {
        var id = 100L
        val notes = (0 until bars).flatMap { b -> hits.mapIndexed { i, h -> Note(id++, b * meter.barLength + h + if (b + h > 0) late else 0.0, 0.2, 40, if (i == 0) 1f else 0.7f, if (i == 0) Articulation.Open else Articulation.PalmMute) } }
        val p = Project(timeSignature = meter).addTrack(Instrument.Guitar)
        return p.updateTrack(p.tracks[0].id) { it.copy(regions = listOf(Region(id++, 0.0, bars * meter.barLength, notes))) }.copy(nextId = id)
    }
    private fun Project.drummed(f: (Session) -> Session = { it }): Project = drumsFor(tracks[0].regions[0].id)!!.let { p -> p.updateRegion(p.kit.id) { it.copy(session = f(it.session!!)) } }.refreshed()
    private val Project.kit get() = tracks.first { it.instrument.isKit }.regions[0]
    private fun Project.hits(vararg pitch: Int) = kit.notes.filter { it.pitch in pitch }.map { it.start + kit.start }
    private val tight = { s: Session -> s.copy(human = 0f, fills = 0f) }

    @Test fun `the kick plays the riff and the snare the backbeat`() {
        val p = riff().drummed(tight)
        assertEquals((0 until 8).flatMap { b -> gallop.map { b * 4 + it } }, p.hits(36))
        val snares = { b: Backbeat -> p.play { it.copy(backbeat = b, complexity = 0f) }.hits(38).filter { it < 4 } }
        assertEquals(listOf(1.0, 3.0), snares(Backbeat.Normal)); assertEquals(listOf(2.0), snares(Backbeat.HalfTime))
        assertEquals(listOf(0.5, 1.5, 2.5, 3.5), snares(Backbeat.DoubleTime)); assertEquals(listOf(1.0, 3.0), snares(Backbeat.DBeat))
        assertEquals((0 until 8).map { 0.25 + it * 0.5 }, snares(Backbeat.Blast))
        // The heavier notes are struck harder.
        assertTrue(p.kit.notes.filter { it.pitch == 36 }.let { k -> k[0].velocity > k[1].velocity })
    }
    private fun Project.play(f: (Session) -> Session) = updateRegion(kit.id) { it.copy(session = f(it.session!!)) }.refreshed(this)

    @Test fun `the lock takes the heaviest first and never swaps them`() {
        val p = riff().drummed(tight); val at = { lock: Float, take: Int -> p.play { it.copy(lock = lock, take = take, complexity = 0f) } }
        fun Project.theirs() = hits(36).filter { h -> gallop.any { abs(h % 4 - it) < 1e-6 } }.toSet()
        for (take in 0..3) {
            val all = (0..10).map { at(it / 10f, take).hits(36).size }
            assertEquals(96, all.last()); assertTrue("$all", all.first() < 40)
        }
        val half = p.tracks[0].let { p.riffOf(it.id, emptyMap())!! }.filter { it.beat < 4 }
        var last = emptySet<Double>()
        for (l in 0..10) half.locked(l / 10f, 0.0, 1.0, 1).map { it.beat }.toSet().let { now -> assertTrue(now.containsAll(last)); last = now }
        assertEquals(setOf(0.0, 1.0, 2.0, 3.0), half.locked(4 / 12f, 0.0, 1.0, 0).map { it.beat }.toSet())
        assertTrue(at(0.5f, 0).theirs().contains(0.0))
    }

    @Test fun `the whole kit leans on a riff that is played late`() {
        val p = riff(listOf(0.0, 1.0, 2.0, 3.0), late = 0.04).drummed(tight)
        val snares = p.hits(38).filter { s -> p.kit.notes.any { it.pitch == 38 && it.start == s && it.velocity > 0.5f } }
        assertTrue(snares.isNotEmpty()); snares.forEach { assertEquals(0.04, it % 1.0, 1e-6) }
        // Early on the first beat of a region, a hit is not lost.
        val early = riff(listOf(0.0, 2.0), late = -0.04).drummed(tight)
        assertEquals(16, early.hits(36).size)
    }

    @Test fun `a crash marks who comes in after a rest`() {
        val p = riff(listOf(2.0, 2.5, 3.0)).drummed(tight)
        assertEquals((0 until 8).map { it * 4 + 2.0 }, p.hits(57))
        // A chord that rings on is not a rest.
        val ringing = riff(listOf(0.0)).let { q -> q.updateRegion(q.tracks[0].regions[0].id) { r -> r.copy(notes = r.notes.map { it.copy(length = 4.0) }) } }.drummed(tight)
        assertEquals(listOf(0.0), ringing.hits(57))
    }

    @Test fun `cymbals keep the pulse that is asked for`() {
        val p = riff().drummed(tight)
        for ((pulse, n) in listOf(Pulse.Quarter to 4, Pulse.Eighth to 8, Pulse.Sixteenth to 16)) assertEquals("$pulse", n, p.play { it.copy(pulse = pulse, lead = Lead.China) }.hits(52).count { it in 4.0..<8.0 })
    }

    @Test fun `every backbeat, meter and lock gives playable notes, the same each time`() {
        for (m in listOf(4 to 4, 3 to 4, 6 to 8, 7 to 8, 5 to 4, 12 to 8, 5 to 8)) for (b in Backbeat.entries) for (lock in listOf(0f, 0.5f, 1f)) for (take in 0..2) {
            val meter = TimeSignature(m.first, m.second); val why = "$meter $b $lock $take"
            val of = { riff(listOf(0.0, 0.75, 1.5), meter = meter, late = 0.03).drummed { it.copy(backbeat = b, lock = lock, take = take, fills = 1f, complexity = 1f, human = 1f) } }
            val p = of(); val r = p.kit
            assertTrue(why, r.notes.any { it.pitch == 36 } && r.notes.any { it.pitch == 38 })
            r.notes.forEach { assertTrue("$why $it", it.pitch in DrumNames && it.start >= 0 && it.end <= r.length + 1e-6 && it.length > 0 && it.velocity in 0.05f..1f) }
            r.notes.groupBy { it.pitch }.values.forEach { same -> same.zipWithNext { x, y -> assertTrue("$why overlap", x.end <= y.start + 1e-6) } }
            assertEquals(why, r.notes, of().kit.notes)
        }
    }

    // --- Recordings ---------------------------------------------------------------------------------------

    /** A hit every half second, with silence from 2 to 4 seconds. */
    private fun heard(): Heard {
        val at = listOf(0.1, 0.6, 1.1, 1.6, 4.1, 4.6, 5.1, 5.6)
        val pitch = FloatArray(2 * 800); at.forEachIndexed { i, s -> for (k in 0 until 30) pitch[2 * ((s * 100).toInt() + k) + 1] = (if (i % 2 == 0) 0.5f else 0.2f) * (1 - k / 30f) }
        return Heard(at.toDoubleArray(), pitch)
    }
    private fun recorded(): Project {
        val p = Project().addTrack(Instrument.Audio)
        return p.updateTrack(p.tracks[0].id) { it.copy(regions = listOf(Region(50, 0.0, 16.0, clip = AudioClip("riff.wav", 0.1)))) }.copy(nextId = 51)
    }

    @Test fun `a recording is followed once it has been listened to`() {
        val before = recorded().drummed(tight)
        assertEquals(setOf("riff.wav"), before.unheard()); assertTrue(before.kit.notes.isNotEmpty())
        val p = before.withHeard(mapOf("riff.wav" to heard().attacks(), "other.wav" to emptyList())).refreshed(before)
        assertEquals(emptySet<String>(), p.unheard()); assertTrue(p.kit.generated); assertEquals(setOf("riff.wav"), p.kit.session!!.heard.keys)
        // Half a second is a beat at 120. The clip begins on the first hit.
        val kicks = p.hits(36)
        listOf(0.0, 1.0, 2.0, 3.0, 8.0, 9.0, 10.0, 11.0).forEach { b -> assertTrue("$b in $kicks", kicks.any { abs(it - b) < 0.01 }) }
        assertTrue(p.hits(57, 49).any { abs(it - 8) < 0.01 })
        assertSame(p, p.withHeard(mapOf("riff.wav" to emptyList()))); assertEquals(p, decodeProject(encodeProject(p)))
        // Moved or at another tempo, it is still followed, without listening again.
        val moved = p.updateRegion(50) { it.copy(start = 1.0) }.refreshed(p)
        assertEquals(emptySet<String>(), moved.unheard()); assertTrue(moved.hits(36).any { abs(it - 9) < 0.01 })
        val slow = p.copy(bpm = 60).let { it.updateRegion(50) { r -> r.copy(length = 8.0) } }.refreshed(p)
        assertTrue(slow.hits(36).any { abs(it - 4) < 0.01 })
    }

    @Test fun `drums go on a kit with room, and are there to edit`() {
        val p = riff().drummed(); val source = p.tracks[0].regions[0].id
        assertEquals(2, p.tracks.size); assertEquals(3, p.drumsFor(source)!!.tracks.size)
        assertNull(p.drumsFor(p.kit.id)); assertNull(p.drumsFor(-1))
        val free = p.updateTrack(p.tracks[1].id) { it.copy(regions = emptyList()) }
        assertEquals(2, free.drumsFor(source)!!.tracks.size)
        val edited = p.mapNotes(p.kit.id, setOf(p.kit.notes[0].id)) { it.copy(velocity = 0.2f) }.refreshed(p)
        assertFalse(edited.kit.generated); assertEquals(p.kit.notes.size, edited.kit.notes.size)
        // Until then the part follows every change of the riff.
        val thin = p.updateRegion(source) { it.copy(notes = it.notes.filter { n -> n.start % 4 == 0.0 }) }.refreshed(p)
        assertTrue(thin.hits(36).size < p.hits(36).size)
    }

    @Test fun `it takes no time`() {
        fun ms(p: Project): Double { val s = p.kit.session!!; val t = p.tracks[1]; repeat(300) { p.perform(t, p.kit, s) }; return List(50) { i -> val a = System.nanoTime(); p.perform(t, p.kit, s.copy(take = i)); (System.nanoTime() - a) / 1e6 }.sorted()[25] }
        val short = ms(riff(bars = 8).drummed()); val long = ms(riff(bars = 100).drummed())
        println("8 bars: %.3f ms, 100 bars: %.3f ms".format(short, long))
        assertTrue("$short $long", short < 5 && long < 50)
    }
}
