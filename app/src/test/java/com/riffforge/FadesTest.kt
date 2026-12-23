package com.riffforge

import com.riffforge.model.*
import org.junit.Assert.*
import org.junit.Test

class FadesTest {
    // 120 bpm: two beats are a second. Two parts of a ten-second file, meeting on beat 4.
    private fun pair() = Project().addTrack(Instrument.Audio).let { p ->
        p.updateTrack(p.tracks[0].id) { it.copy(regions = listOf(Region(100, 0.0, 4.0, clip = AudioClip("a.wav")), Region(101, 4.0, 4.0, clip = AudioClip("b.wav", 3.0)))) }.copy(nextId = 200)
    }
    private val Project.a get() = regionOf(100)!!
    private val Project.b get() = regionOf(101)!!
    private fun Project.cross(beats: Double, file: Double = 10.0) = crossfade(100, beats) { file }

    @Test fun `a crossfade draws both regions over each other without moving their sound`() {
        val before = pair(); val p = before.cross(2.0)
        assertEquals(5.0, p.a.end, 1e-9); assertEquals(3.0, p.b.start, 1e-9); assertEquals(8.0, p.b.end, 1e-9)
        assertEquals(2.0, p.a.fadeOut!!.length, 1e-9); assertEquals(2.0, p.b.fadeIn!!.length, 1e-9)
        val was = before.b.pieces(before.tempo).single(); val now = p.b.pieces(p.tempo).single()
        assertEquals(was.source(before.tempo, 6.0), now.source(p.tempo, 6.0), 1e-9)
        val back = p.cross(0.0)
        assertEquals(before.a.copy(fadeOut = null), back.a); assertEquals(before.b.start, back.b.start, 1e-9); assertNull(back.b.fadeIn)
        // Loudness is even all the way: the squares add up to one.
        for (i in 0..10) assertEquals(1f, p.b.fadeIn!!.level(i / 10f).let { it * it } + p.a.fadeOut!!.level(1 - i / 10f).let { it * it }, 1e-5f)
    }

    @Test fun `a crossfade goes no further than the files do`() {
        val short = pair().cross(4.0, file = 2.25)  // half a beat left after the first region
        assertEquals(4.5, short.a.end, 1e-9)
        assertEquals(short.a.end - short.b.start, short.a.fadeOut!!.length, 1e-9)
        val start = pair().let { p -> p.updateRegion(101) { it.copy(clip = AudioClip("b.wav")) } }.cross(2.0)
        assertEquals("nothing comes before the start of a file", 4.0, start.b.start, 1e-9); assertEquals(6.0, start.a.end, 1e-9)
        assertTrue(start.b.clip!!.offset >= 0)
        val none = pair().let { p -> p.updateRegion(101) { it.copy(clip = AudioClip("b.wav")) } }.cross(2.0, file = 2.0)
        assertNull(none.a.fadeOut); assertEquals(4.0, none.a.end, 1e-9)
    }

    @Test fun `with Flex the sound stays where it was`() {
        val f = Flex(FlexMode.Polyphonic, listOf(FlexMarker(3.0, 0.0), FlexMarker(6.0, 4.0)))
        val before = pair().updateRegion(101) { it.copy(clip = AudioClip("b.wav", 3.0, flex = f)) }; val p = before.cross(2.0)
        assertEquals(3.0, p.b.start, 1e-9)
        assertEquals(before.b.pieces(before.tempo).single().source(before.tempo, 6.0), p.b.pieces(p.tempo).single().source(p.tempo, 6.0), 1e-9)
    }

    @Test fun `regions that already overlap crossfade over the overlap`() {
        val p = pair().updateRegion(100) { it.copy(length = 6.0) }
        assertEquals(101L, p.crossfadable(100)?.id); assertNull(p.crossfadable(101))
        val q = p.cross(2.0)
        assertEquals(6.0, q.a.end, 1e-9); assertEquals(4.0, q.b.start, 1e-9)
        assertNull(pair().updateRegion(101) { it.copy(start = 5.0) }.crossfadable(100))
    }

    @Test fun `each part of a cut region keeps the fade at its own end`() {
        val p = pair().updateRegion(100) { it.copy(fadeIn = Fade(1.0), fadeOut = Fade(1.5)) }
        val split = p.splitRegion(100, 2.0); val (x, y) = split.tracks[0].regions.sortedBy { it.start }
        assertEquals(Fade(1.0), x.fadeIn); assertNull(x.fadeOut); assertNull(y.fadeIn); assertEquals(Fade(1.5), y.fadeOut)
        val joined = split.joinRegion(100).a
        assertEquals(Fade(1.0) to Fade(1.5), joined.fadeIn to joined.fadeOut)
        val short = p.updateRegion(100) { it.copy(length = 2.0) }.a.heardFades
        assertEquals("they never cross", 2.0, short.first!!.length + short.second!!.length, 1e-9)
    }

    @Test fun `a fade over several takes goes on from one to the next`() {
        val r = Region(1, 4.0, 4.0, takes = listOf(Take(2, "Take 1", 0.0, 4.0, clip = AudioClip("a.wav")), Take(3, "Take 2", 0.0, 4.0, clip = AudioClip("b.wav"))),
            comp = listOf(CompPart(0.0, 2), CompPart(1.0, 3)), fadeIn = Fade(2.0))
        val tempo = Project().tempo; val parts = r.pieces(tempo).map { p -> r.encodeFades(tempo, p).map { it.toDouble() } }
        assertEquals(listOf(0.0, 1.0, 1.0), parts[0].take(3)); assertEquals(listOf(-0.5, 1.0, 1.0), parts[1].take(3))
    }
}
