package com.riffforge

import com.riffforge.model.*
import org.junit.Assert.*
import org.junit.Test
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class PerformanceTest {
    private val base = Project(bpm = 120).addTrack(Instrument.Guitar, tuning = "Drop C")  // half a second per beat
    private val id = base.tracks[0].id
    private fun play(vararg n: Note) = n.fold(base) { p, x -> p.addNote(id, x) }.flatten().sortedWith(compareBy({ it.start }, { it.pitch }))
    private fun n(start: Double, pitch: Int, length: Double = 1.0, how: Articulation = Articulation.Open, string: Int? = null, e: Expression = Expression()) =
        Note(0, start, length, pitch, 0.9f, how, string, e)

    @Test fun `plain notes are untouched`() {
        val p = play(n(0.0, 40)).single()
        assertEquals(0.0, p.start, 0.0); assertEquals(1.0, p.end, 0.0); assertFalse(p.technique.moves); assertEquals(0, p.technique.string)
    }

    @Test fun `bend shapes reach and leave their target`() {
        fun c(b: Bend) = play(n(0.0, 60, 2.0, e = Expression(bend = b, bendBy = 3f))).single().technique
        assertEquals(0f, c(Bend.Up).pitchAt(0f), 0f); assertEquals(3f, c(Bend.Up).pitchAt(0.9f), 0f)
        assertEquals(3f, c(Bend.UpDown).pitchAt(0.4f), 0f); assertEquals(0f, c(Bend.UpDown).pitchAt(0.95f), 0f)
        assertEquals(3f, c(Bend.Pre).pitchAt(0f), 0f); assertEquals(0f, c(Bend.PreDown).pitchAt(0.95f), 0f)
    }

    @Test fun `slurs join notes on a string and slides arrive in pitch`() {
        val (a, b) = play(n(0.0, 48, 0.8, string = 0), n(1.0, 53, how = Articulation.Slide))
        assertEquals(1.0, a.end, 0.0); assertEquals(a.technique.string, b.technique.string)
        assertEquals(5f, a.technique.pitchAt(0.5f), 1e-4f); assertEquals(0f, a.technique.pitchAt(0.2f), 0f)
        // From a held bend, the slide only covers what is left.
        val bent = play(n(0.0, 48, 1.0, string = 0, e = Expression(bend = Bend.Up)), n(1.0, 53, how = Articulation.Slide)).first()
        assertEquals(5f, bent.technique.pitchAt(0.5f), 1e-4f)
        // After a long rest there is nothing to slur from.
        assertEquals(0.5, play(n(0.0, 48, 0.5, string = 0), n(3.0, 50, how = Articulation.Legato)).first().end, 0.0)
    }

    @Test fun `slid power chords keep their strings`() {
        val f = play(n(0.0, 39), n(0.0, 46), n(0.0, 51), n(1.0, 44, how = Articulation.Slide), n(1.0, 51, how = Articulation.Slide), n(1.0, 56, how = Articulation.Slide))
        assertEquals(listOf(0, 1, 2, 0, 1, 2), f.map { it.technique.string })
        assertTrue(f.take(3).all { it.technique.pitchAt(0.5f) == 5f })
    }

    @Test fun `tremolo alternates strokes and fills the note`() {
        val t = play(n(0.0, 45, 1.5, e = Expression(tremolo = 4, bend = Bend.Up)))
        assertEquals(6, t.size); assertEquals(listOf(Stroke.Down, Stroke.Up, Stroke.Down, Stroke.Up, Stroke.Down, Stroke.Up), t.map { it.technique.stroke })
        assertEquals(1.5, t.last().end, 1e-9); t.zipWithNext { a, b -> assertEquals(a.end, b.start, 1e-9) }
        assertEquals(2f, t.last().technique.pitchAt(0f), 1e-4f)  // the bend carries across picks
    }

    @Test fun `trill hammers between two frets`() {
        val t = play(n(0.0, 60, 2.0, e = Expression(trill = 2)))
        assertTrue(t.size in 10..13); assertEquals(setOf(60, 62), t.map { it.pitch }.toSet())
        assertEquals(Articulation.Open, t[0].articulation); assertTrue(t.drop(1).all { it.articulation == Articulation.Legato })
    }

    @Test fun `a trill has its own speed`() {
        // Two beats at 120 are a second.
        for (speed in listOf(2f, 5f, 12f, 30f)) assertEquals(speed.toInt(), play(n(0.0, 60, 2.0, e = Expression(trill = 2, trillSpeed = speed))).size)
        assertEquals(1, play(n(0.0, 60, 2.0, e = Expression(trill = HeldTrill).written)).size)
    }

    @Test fun `strums spread by string and stroke`() {
        fun starts(s: Stroke) = play(*listOf(36, 43, 48).map { n(1.0, it, e = Expression(strum = 20, stroke = s)) }.toTypedArray()).sortedBy { it.pitch }.map { it.start }
        assertEquals(listOf(1.0, 1.04, 1.08), starts(Stroke.Down).map { Math.round(it * 100) / 100.0 })
        assertEquals(listOf(1.08, 1.04, 1.0), starts(Stroke.Up).map { Math.round(it * 100) / 100.0 })
    }

    @Test fun `rakes lead in and never start before the song`() {
        val r = play(n(1.0, 65, string = 4, e = Expression(rake = true)))
        assertEquals(4, r.size); assertTrue(r.take(3).all { it.articulation == Articulation.Dead && it.start < 1.0 }); assertEquals(1.0, r.last().start, 0.0)
        assertEquals(1, play(n(0.0, 65, string = 4, e = Expression(rake = true))).size)
    }

    @Test fun `let ring lasts until the string is needed`() {
        val r = play(n(0.0, 36, 0.5, string = 0, e = Expression(letRing = true)), n(0.5, 43, 0.5, string = 1, e = Expression(letRing = true)), n(2.0, 38, 0.5, string = 0))
        assertEquals(2.0, r[0].end, 0.0); assertEquals(4.0, r[1].end, 0.0)
    }

    @Test fun `ringing notes are given strings of their own`() {
        val e = Expression(letRing = true)
        val r = play(n(0.0, 52, 0.5, e = e), n(0.5, 48, 0.5, e = e))  // both lie best on the third string
        assertEquals(2, r.map { it.technique.string }.distinct().size); assertTrue(r.all { it.end == 4.0 })
    }

    @Test fun `strokes alternate by chord`() {
        val p = play().let { listOf(36, 43).fold(base) { q, x -> q.addNote(id, n(0.0, x)) }.addNote(id, n(1.0, 36)).addNote(id, n(2.0, 36)) }
        val r = p.tracks[0].regions[0]
        val s = p.alternateStrokes(r.id, r.notes.map { it.id }.toSet()).tracks[0].regions[0].notes.map { it.expression.stroke }
        assertEquals(listOf(Stroke.Down, Stroke.Down, Stroke.Up, Stroke.Down), s)
    }

    @Test fun `every combination stays within what the engine accepts`() {
        for (b in Bend.entries) for (i in SlideIn.entries) for (o in SlideOut.entries) for (w in Whammy.entries) for (len in listOf(0.03, 0.25, 4.0)) {
            val e = Expression(bend = b, slideIn = i, slideOut = o, whammy = w, vibrato = Vibrato.Wide)
            play(n(0.0, 48, len, string = 0, e = e), n(len, 50, how = Articulation.Slide)).forEach { p ->
                val c = p.technique.curve
                assertTrue(c.size <= 12); assertTrue(c.zipWithNext().all { (x, y) -> y.time > x.time }); assertTrue(c.all { it.time >= 0 && it.pitch.isFinite() })
            }
        }
    }

    /** The demo as the engine receives it, for the host renderer: count, then start, end, slot, pitch, velocity, articulation, record. */
    @Test fun `demo performs and saves`() {
        val p = demoProject()
        assertEquals(p, decodeRoundTrip(p))
        val notes = p.flatten()
        assertTrue(notes.any { it.articulation == Articulation.Scrape } && notes.any { it.technique.moves })
        val f = notes.flatMap { n -> listOf(n.start.toFloat(), n.end.toFloat(), n.slot.toFloat(), n.pitch.toFloat(), n.velocity, n.articulation.ordinal.toFloat()) + n.technique.encode().toList() }
        DataOutputStream(File("build/demo.perf").outputStream()).use { out ->
            out.write(ByteBuffer.allocate(f.size * 4).order(ByteOrder.LITTLE_ENDIAN).apply { f.forEach(::putFloat) }.array())
        }
    }
    private fun decodeRoundTrip(p: Project) = com.riffforge.storage.decodeProject(com.riffforge.storage.encodeProject(p))
}
