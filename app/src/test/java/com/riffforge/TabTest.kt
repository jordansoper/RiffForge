package com.riffforge

import com.riffforge.model.*
import org.junit.Assert.*
import org.junit.Test

class TabTest {
    private val dropC = GuitarTunings.first().strings
    private val base = Project().addTrack(Instrument.Guitar, tuning = "Drop C")
    private val id = base.tracks[0].id
    private fun n(id: Long, start: Double, pitch: Int, length: Double = 0.5, string: Int? = null) = Note(id, start, length, pitch, string = string)
    private fun Project.notes() = tracks[0].regions.single().notes.sortedWith(compareBy({ it.start }, { it.pitch }))

    @Test fun `drop tuning power chord is one finger across three strings`() {
        val f = fingering(listOf(n(1, 0.0, 39), n(2, 0.0, 46), n(3, 0.01, 51)), dropC)
        assertEquals(listOf(Fret(0, 3), Fret(1, 3), Fret(2, 3)), listOf(f[1L], f[2L], f[3L]))
    }

    @Test fun `chosen string wins and clashes move away`() {
        val f = fingering(listOf(n(1, 0.0, 43, string = 0), n(2, 0.0, 44, string = 0)), dropC)
        assertEquals(Fret(0, 7), f[1L]); assertEquals(Fret(1, 1), f[2L])
    }

    @Test fun `out of range notes are left out and never doubled up`() {
        assertTrue(fingering(listOf(n(1, 0.0, 20), n(2, 0.0, 120)), dropC).isEmpty())
        val chord = (0L..7L).map { n(it, 0.0, 60 + it.toInt()) }
        val f = fingering(chord, dropC)
        assertEquals(f.size, f.values.map { it.string }.toSet().size)
    }

    @Test fun `entering a fret replaces and cuts on its own string only`() {
        var p = base.enterFret(id, null, 0, 0, 0.0, 2.0).enterFret(id, null, 1, 0, 0.0, 2.0)
        p = p.enterFret(id, null, 0, 5, 1.0, 0.5).enterFret(id, null, 0, 7, 1.0, 0.5)
        val notes = p.notes()
        assertEquals(listOf(36, 43, 43), notes.map { it.pitch })
        assertEquals(1.0, notes[0].length, 0.0); assertEquals(2.0, notes[1].length, 0.0); assertEquals(0, notes[2].string)
    }

    @Test fun `power chord entry follows the tuning`() {
        assertEquals(listOf(39, 46, 51), base.enterPowerChord(id, null, 0, 3, 0.0, 1.0).notes().map { it.pitch })
        val standard = base.retune(id, GuitarTunings.first { it.name == "Standard E" }, false)
        val f = fingering(standard.enterPowerChord(id, null, 0, 3, 0.0, 1.0).notes(), standard.tracks[0].strings)
        assertEquals(setOf(Fret(0, 3), Fret(1, 5), Fret(2, 5)), f.values.toSet())
    }

    @Test fun `retuning keeps pitches or frets as asked`() {
        val p = base.enterFret(id, null, 0, 3, 0.0, 1.0).enterFret(id, null, 5, 2, 1.0, 1.0)
        val a7 = GuitarTunings.first { it.name.startsWith("7") }
        assertEquals(p.notes().map { it.pitch }, p.retune(id, a7, false).notes().map { it.pitch })
        val moved = p.retune(id, a7, true)
        assertEquals(listOf(a7.strings[1] + 3, a7.strings[6] + 2), moved.notes().map { it.pitch })
    }

    @Test fun `changing pitch elsewhere refingers the note`() {
        val p = base.enterFret(id, null, 0, 12, 0.0, 1.0)
        val r = p.tracks[0].regions[0]
        assertNull(p.mapNotes(r.id, r.notes.map { it.id }.toSet()) { it.copy(pitch = it.pitch + 1) }.notes()[0].string)
        assertEquals(0, p.mapNotes(r.id, r.notes.map { it.id }.toSet()) { it.copy(velocity = 0.5f) }.notes()[0].string)
    }
}
