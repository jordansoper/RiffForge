package com.riffforge

import com.riffforge.model.*
import com.riffforge.storage.decodeProject
import com.riffforge.storage.encodeProject
import org.junit.Assert.*
import org.junit.Test

class EditingTest {
    private val base = Project().addTrack(Instrument.Guitar)
    private val track = base.tracks[0].id
    private fun Project.region() = tracks[0].regions.single()
    private fun note(start: Double, length: Double = 0.5, pitch: Int = 40) = Note(0, start, length, pitch)

    @Test fun `note on empty timeline creates a bar-aligned region`() {
        val r = base.addNote(track, note(5.0)).region()
        assertEquals(4.0, r.start, 0.0); assertEquals(4.0, r.length, 0.0); assertEquals(1.0, r.notes[0].start, 0.0)
    }

    @Test fun `note overrunning a region grows it to a whole bar`() {
        val r = base.addRegion(track, 0.0, 4.0).addNote(track, note(3.5, 1.0)).region()
        assertEquals(8.0, r.length, 0.0)
    }

    @Test fun `odd meters use their own bar length`() {
        val r = base.copy(timeSignature = TimeSignature(7, 8)).addNote(track, note(4.0)).region()
        assertEquals(3.5, r.start, 0.0); assertEquals(3.5, r.length, 0.0)
    }

    @Test fun `flatten trims to region and uses song time`() {
        val p = base.addRegion(track, 4.0, 4.0).addNote(track, note(7.0, 0.5))
        val short = p.updateRegion(p.region().id) { it.copy(length = 3.25) }
        assertEquals(7.0, short.flatten().single().start, 0.0); assertEquals(7.25, short.flatten().single().end, 0.0)
        assertTrue(p.updateRegion(p.region().id) { it.copy(length = 2.0) }.flatten().isEmpty())
    }

    @Test fun `quantize snaps on song time when the region starts off grid`() {
        val p = base.addRegion(track, 0.1, 4.0).addNote(track, note(1.07))
        val q = p.quantize(p.region().id, p.region().notes.map { it.id }.toSet(), 0.25)
        assertEquals(1.0, q.flatten().single().start, 1e-9)
    }

    @Test fun `edits clamp to playable values`() {
        val p = base.addNote(track, note(0.0))
        val n = p.mapNotes(p.region().id, setOf(p.region().notes[0].id)) { it.copy(start = -3.0, length = -1.0, pitch = 200, velocity = 9f) }.region().notes[0]
        assertEquals(0.0, n.start, 0.0); assertEquals(127, n.pitch); assertEquals(1f, n.velocity); assertTrue(n.length > 0)
    }

    @Test fun `ids stay unique through duplicate and paste`() {
        var p = demoProject()
        p = p.duplicateTrack(p.tracks[0].id).duplicateRegion(p.tracks[1].regions[0].id)
        val r = p.tracks[0].regions[0]
        p = p.pasteNotes(r.id, r.notes.take(5), 15.0).first
        val ids = p.tracks.map { it.id } + p.tracks.flatMap { it.regions }.flatMap { r2 -> r2.notes.map { it.id } + r2.id }
        assertEquals(ids.size, ids.toSet().size); assertTrue(ids.all { it < p.nextId })
        assertEquals(p.tracks.size, p.tracks.map { it.slot }.toSet().size)
    }

    @Test fun `track count is capped`() {
        var p = Project(); repeat(MaxTracks + 4) { p = p.addTrack(Instrument.Piano) }
        assertEquals(MaxTracks, p.tracks.size)
    }

    @Test fun `project survives a save`() = assertEquals(demoProject(), decodeProject(encodeProject(demoProject())))

    @Test fun `new tracks have only what was asked for`() {
        Instrument.entries.filter { it.isTrack }.forEach { assertEquals(emptyList<EffectSlot>(), Project().addTrack(it).tracks[0].effects) }
        val p = Project().addBus().let { p -> p.addTrack(Instrument.Guitar, "Riff", listOf(newEffect(EffectType.Amp)), "Drop D", p.buses[0].slot) }.addTrack(Instrument.Bass, "Riff")
        assertEquals(listOf("Riff", "Riff 2"), p.tracks.map { it.name })
        assertEquals(38, p.tracks[0].strings[0]); assertEquals(28, p.tracks[1].strings[0])
        assertEquals(p.buses[0].slot, p.tracks[0].output)
        assertEquals(listOf(EffectType.Amp), p.tracks[0].effects.map { it.type })
        // Projects saved before there was a choice keep the tuning they were written in.
        assertEquals(36, p.tracks[0].copy(tuning = null).strings[0])
    }

    @Test fun `presets and new plug-ins address real parameters`() {
        (ChainPresets.flatMap { it.effects } + EffectType.entries.map(::newEffect)).forEach { e -> assertTrue(e.values.keys.all { it in e.type.params.indices }) }
        EffectPresets.forEach { (type, presets) -> presets.forEach { p -> assertTrue("$type ${p.name}", p.values.keys.all { it in type.params.indices && !type.params[it].special }) }; assertEquals(presets.size, presets.map { it.name }.toSet().size) }
        EffectType.entries.forEach { t -> if (t.groups.isNotEmpty()) assertEquals("$t", t.params.indices.filter { !t.params[it].special || t.keyed }, t.groups.flatMap { it.params.toList() }.sorted()) }
        ChainPresets.forEach { c -> assertEquals(c.effects.size, c.effects.map { it.type }.toSet().size) }
    }

    @Test fun `transposing takes in patterns, takes and the ends of the keyboard`() {
        val p = Project().addTrack(Instrument.Piano).let { it.addNote(it.tracks[0].id, Note(0, 0.0, 1.0, 60)) }.let { it.addNote(it.tracks[0].id, Note(0, 1.0, 1.0, 120)) }
        val id = p.tracks[0].regions[0].id
        assertEquals(-60..7, p.regionOf(id)!!.transposable)
        assertEquals(p, p.transposeRegion(id, 8)); assertEquals(listOf(55, 115), p.transposeRegion(id, -5).regionOf(id)!!.notes.map { it.pitch })
        val pattern = p.updateRegion(id) { it.copy(pattern = StepPattern(rows = listOf(StepRow(64, mapOf(0 to Step()))))) }.refreshed()
        val up = pattern.transposeRegion(id, 2).refreshed(pattern).regionOf(id)!!
        assertEquals(66, up.pattern!!.rows[0].pitch); assertTrue(up.notes.isNotEmpty() && up.notes.all { it.pitch == 66 })
        val take = { t: Long, pitch: Int -> Take(t, "$t", 0.0, 4.0, listOf(Note(t + 1, 0.0, 1.0, pitch))) }
        val folder = p.updateRegion(id) { it.copy(takes = listOf(take(100, 60), take(200, 64)), comp = listOf(CompPart(0.0, 100))) }.refreshed()
        val down = folder.transposeRegion(id, -12).refreshed(folder).regionOf(id)!!
        assertEquals(listOf(48, 52), down.takes.map { it.notes[0].pitch }); assertEquals(listOf(48), down.notes.map { it.pitch })
        assertTrue(Region(1, 0.0, 4.0).transposable.isEmpty())
    }
}
