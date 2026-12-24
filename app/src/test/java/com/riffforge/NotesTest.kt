package com.riffforge

import com.riffforge.model.*
import org.junit.Assert.*
import org.junit.Test

class NotesTest {
    private fun note(id: Long, start: Double, length: Double, pitch: Int = 60) = Note(id, start, length, pitch)
    private fun song(vararg n: Note, instrument: Instrument = Instrument.Piano) = Project(nextId = 100).addTrack(instrument).let { p -> p.updateTrack(p.tracks[0].id) { it.copy(regions = listOf(Region(1, 4.0, 4.0, n.toList()))) } }
    private val Project.notes get() = tracks[0].regions[0].notes.sortedBy { it.start }
    private val Project.length get() = tracks[0].regions[0].length

    @Test fun `muted notes are not played on any kind of track`() {
        for (i in listOf(Instrument.Piano, Instrument.Lead, Instrument.Guitar, Instrument.Drums)) {
            val p = song(note(1, 0.0, 1.0, 45), note(2, 1.0, 1.0, 47), instrument = i).muteNotes(1, setOf(1), true)
            assertEquals("$i", listOf(47), p.flatten().map { it.pitch }); assertEquals(2, p.muteNotes(1, setOf(1), false).flatten().size)
        }
        val arp = song(note(1, 0.0, 1.0, 60).copy(muted = true)).let { p -> p.updateTrack(p.tracks[0].id) { it.copy(arp = Arpeggiator()) } }; assertTrue(arp.flatten().isEmpty())
    }

    @Test fun `copies follow at the distance asked for`() {
        val short = song(note(1, 0.0, 0.2)); val r = short.tracks[0].regions[0]
        assertEquals(NoteSpacing.After, r.usualSpacing(setOf(1)))
        assertEquals(0.25, short.spacing(1, setOf(1), NoteSpacing.After, 0.25), 0.0); assertEquals(1.0, short.spacing(1, setOf(1), NoteSpacing.Beat, 0.25), 0.0); assertEquals(4.0, short.spacing(1, setOf(1), NoteSpacing.Bar, 0.25), 0.0)
        val phrase = song(note(1, 0.0, 0.5), note(2, 1.5, 0.25)); assertEquals(NoteSpacing.Beat, phrase.tracks[0].regions[0].usualSpacing(setOf(1, 2))); assertEquals(2.0, phrase.spacing(1, setOf(1, 2), NoteSpacing.Beat, 0.25), 0.0)
        val (p, new) = phrase.repeatNotes(1, setOf(1, 2), 2, 2.0)
        assertEquals(listOf(0.0, 1.5, 2.0, 3.5, 4.0, 5.5), p.notes.map { it.start }); assertEquals(4, new.size); assertEquals("grown to a bar", 8.0, p.length, 0.0)
        assertEquals(6, p.notes.map { it.id }.toSet().size)
    }

    @Test fun `filling stops with the region`() {
        val (p, new) = song(note(1, 0.0, 1.5)).fillWithNotes(1, setOf(1), 1.5)
        assertEquals(listOf(0.0, 1.5, 3.0), p.notes.map { it.start }); assertEquals(1.0, p.notes.last().length, 0.0); assertEquals(4.0, p.length, 0.0); assertEquals(2, new.size)
        assertTrue(song(note(1, 3.0, 1.0)).fillWithNotes(1, setOf(1), 1.0).second.isEmpty())
    }

    @Test fun `speed and reversal keep to where the notes begin`() {
        val p = song(note(1, 1.0, 1.0, 60), note(2, 2.0, 0.5, 62), note(3, 0.0, 0.5, 70)); val ids = setOf(1L, 2L)
        p.stretchNotes(1, ids, 2.0).let { s -> assertEquals(listOf(0.0 to 0.5, 1.0 to 2.0, 3.0 to 1.0), s.notes.map { it.start to it.length }); assertEquals(4.0, s.length, 0.0); assertEquals(p, s.stretchNotes(1, ids, 0.5)) }
        assertEquals("past the end it grows", 8.0, p.stretchNotes(1, ids, 4.0).length, 0.0)
        p.reverseNotes(1, ids).let { s -> assertEquals(listOf(70 to 0.0, 62 to 1.0, 60 to 1.5), s.notes.map { it.pitch to it.start }); assertEquals(p, s.reverseNotes(1, ids)) }
    }

    @Test fun `split and join undo each other`() {
        val p = song(note(1, 0.0, 2.0), note(2, 2.0, 1.0, 64)); val ids = setOf(1L, 2L)
        val s = p.splitNotes(1, ids, 0.5); assertEquals(listOf(0.0 to 0.5, 0.5 to 1.5, 2.0 to 1.0), s.notes.map { it.start to it.length })
        val all = s.notes.map { it.id }.toSet(); assertTrue(s.tracks[0].regions[0].canJoin(all)); assertEquals(p.notes, s.joinNotes(1, all).notes)
        assertFalse(p.tracks[0].regions[0].canJoin(ids)); assertEquals(p, p.splitNotes(1, ids, 2.0))
    }
}
