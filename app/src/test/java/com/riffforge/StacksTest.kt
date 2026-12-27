package com.riffforge

import com.riffforge.model.*
import com.riffforge.storage.decodeProject
import com.riffforge.storage.encodeProject
import org.junit.Assert.*
import org.junit.Test

class StacksTest {
    private val four = (1..4).fold(Project()) { p, i -> p.addTrack(Instrument.Piano, "T$i") }.let { p -> p.copy(tracks = p.tracks.map { it.copy(gain = 0.8f) }) }
    private fun Project.id(name: String) = tracks.first { it.name == name }.id
    private fun Project.names() = tracks.joinToString(" ") { it.name }
    private fun Project.shown() = lines().joinToString(" ") { l -> (if (l.inside) "." else "") + (l.stack?.name ?: l.track!!.name) }
    private fun Project.with(kind: StackKind, vararg names: String) = addStack(names.map { id(it) }.toSet(), kind, "S")!!

    @Test fun `a stack gathers its tracks where the first one stood`() {
        val p = four.with(StackKind.Folder, "T2", "T4")
        assertEquals("T1 S .T2 .T4 T3", p.shown())
        assertEquals("T1 S T3", p.updateStack(p.stacks[0].id) { it.copy(open = false) }.shown())
        assertNull(four.addStack(emptySet(), StackKind.Folder))
        assertEquals(p, decodeProject(encodeProject(p)))
    }

    @Test fun `a folder's fader, mute and solo work on its tracks without changing them`() {
        val p = four.with(StackKind.Folder, "T1", "T2").let { p ->
            p.updateTrack(p.id("T2")) { it.copy(automation = listOf(Automation(null, VolumeParam, listOf(AutomationPoint(0.0, 1f))), Automation(null, PanParam, listOf(AutomationPoint(0.0, 1f))))) }
        }
        val s = p.stacks[0].id
        val low = p.updateStack(s) { it.copy(gain = 0.5f) }
        assertEquals(listOf(0.4f, 0.4f, 0.8f, 0.8f), low.mixed().tracks.map { it.gain })
        assertEquals(listOf(0.5f, 1f), low.mixed().tracks[1].automation.map { it.points[0].value })
        assertEquals(p.tracks, low.tracks)
        assertEquals(listOf(true, true, false, false), p.updateStack(s) { it.copy(muted = true) }.mixed().tracks.map { it.muted })
        assertEquals(listOf(true, true, false, false), p.updateStack(s) { it.copy(soloed = true) }.mixed().tracks.map { it.soloed })
        assertSame(four, four.mixed())
    }

    @Test fun `a sum takes over the output of its tracks and gives it back`() {
        val p = four.with(StackKind.Summing, "T1", "T3")
        val bus = p.buses.single()
        assertEquals("S", bus.name); assertEquals(listOf(bus.slot, bus.slot, null, null), p.tracks.map { it.output })
        assertTrue(p.freeBuses.isEmpty()); assertEquals(bus.id, p.lines()[0].id)
        assertTrue(p.updateTrack(bus.id) { it.copy(muted = true) }.mixed().tracks[0].muted)
        assertEquals("Drums", p.renameStack(p.stacks[0].id, "Drums").buses[0].name)

        val loud = p.updateTrack(bus.id) { it.copy(gain = 0.5f, muted = true) }
        val folder = loud.convertStack(p.stacks[0].id, StackKind.Folder)!!
        assertTrue(folder.buses.isEmpty()); assertTrue(folder.tracks.all { it.output == null })
        assertEquals(0.5f to true, folder.stacks[0].let { it.gain to it.muted })
        val back = folder.convertStack(p.stacks[0].id, StackKind.Summing)!!
        assertEquals(loud.tracks, back.tracks); assertEquals(0.5f to true, back.buses[0].let { it.gain to it.muted })
        val flat = loud.flattenStack(p.stacks[0].id)
        assertTrue(flat.stacks.isEmpty() && flat.buses.isEmpty())
        assertEquals(listOf(0.4f, 0.4f, 0.8f, 0.8f), flat.tracks.map { it.gain }); assertEquals(listOf(true, true, false, false), flat.tracks.map { it.muted })
    }

    @Test fun `a track sent to another bus on purpose stays there`() {
        val p = four.addBus("Verb").let { p -> p.updateTrack(p.id("T1")) { it.copy(output = p.buses[0].slot) } }
        val s = p.with(StackKind.Summing, "T1", "T2")
        assertEquals(listOf(p.buses[0].slot, s.buses[1].slot), s.tracks.take(2).map { it.output })
    }

    @Test fun `tracks move in and out`() {
        val p = four.with(StackKind.Summing, "T1", "T2"); val s = p.stacks[0]
        val more = p.moveToStack(p.id("T4"), s.id)
        assertEquals("S .T1 .T2 .T4 T3", more.shown()); assertEquals(s.bus, more.tracks[2].output)
        val out = more.moveToStack(p.id("T1"), null)
        assertEquals("S .T2 .T4 T1 T3", out.shown()); assertNull(out.tracks[2].output)
        // The last one out takes the stack and its bus with it.
        val none = p.moveToStack(p.id("T1"), null).moveToStack(p.id("T2"), null)
        assertTrue(none.stacks.isEmpty() && none.buses.isEmpty()); assertEquals(4, none.tracks.size); assertTrue(none.tracks.all { it.output == null })
    }

    @Test fun `rows move past whole stacks, and tracks only within their own`() {
        val p = four.with(StackKind.Folder, "T2", "T3"); val s = p.stacks[0].id
        assertEquals("T2 T3 T1 T4", p.moveLine(p.id("T1"), 1).names())
        assertEquals("T1 T4 T2 T3", p.moveLine(s, 1).names())
        assertEquals("T1 T3 T2 T4", p.moveLine(p.id("T2"), 1).names())
        assertEquals(p, p.moveLine(p.id("T3"), 1)); assertEquals(p, p.moveLine(p.id("T1"), -1))
    }

    @Test fun `deleting and duplicating keep stacks whole`() {
        val p = four.with(StackKind.Summing, "T1", "T2")
        assertEquals("S .T1 .T1 copy .T2 T3 T4", p.duplicateTrack(p.id("T1")).shown())
        assertEquals("T3 T4", p.deleteStack(p.stacks[0].id).let { assertTrue(it.buses.isEmpty()); it.shown() })
        assertEquals("T3 T4", p.deleteTrack(p.id("T1")).deleteTrack(p.id("T2")).let { assertTrue(it.stacks.isEmpty() && it.buses.isEmpty()); it.shown() })
        assertEquals(StackKind.Folder, p.deleteTrack(p.buses[0].id).stacks[0].kind)
        val moved = p.addStack(setOf(p.id("T1"), p.id("T2")), StackKind.Folder, "New")!!  // every track taken from the old stack
        assertEquals("New .T1 .T2 T3 T4", moved.shown()); assertTrue(moved.buses.isEmpty())
    }

    @Test fun `there are only so many buses`() {
        val p = (1..MaxBuses).fold(four) { p, _ -> p.addBus() }
        assertNull(p.addStack(setOf(p.id("T1")), StackKind.Summing))
        assertNull(p.with(StackKind.Folder, "T1").let { it.convertStack(it.stacks[0].id, StackKind.Summing) })
    }

    @Test fun `projects from before there were eight buses still open`() {
        val old = encodeProject(four).replace(Regex("\"slot\":\\s*$MasterSlot"), "\"slot\":20")
        assertEquals(four, decodeProject(old))
    }

    @Test fun `the tracks of a stack are chosen again`() {
        val p = listOf(Instrument.Guitar, Instrument.Bass, Instrument.Drums, Instrument.Piano).fold(Project()) { q, i -> q.addTrack(i) }
        val (a, b, c, d) = p.tracks.map { it.id }
        val s = p.addStack(setOf(a, b, c), StackKind.Summing)!!; val id = s.stacks[0].id
        val q = s.setMembers(id, setOf(c, d))
        assertEquals(listOf(c, d, a, b), q.tracks.map { it.id }); assertEquals(listOf(id, id, null, null), q.tracks.map { it.stack })
        val bus = q.stacks[0].bus; assertEquals(listOf(bus, bus, null, null), q.tracks.map { it.output })
        assertEquals(s, s.setMembers(id, emptySet()))
    }

    @Test fun `projects from when there were 16 tracks keep their buses`() {
        // As version 0.10 wrote them: buses from 16, the master at 24.
        val p = four.addStack(setOf(four.tracks[0].id), StackKind.Summing)!!.let { q -> q.addBus() }.let { q -> q.updateTrack(q.tracks[1].id) { it.copy(output = MaxTracks + 1, sends = mapOf(MaxTracks to 0.5f, MaxTracks + 1 to 0.2f)) } }
        fun Int.old() = this - MaxTracks + 16
        val old = p.copy(
            tracks = p.tracks.map { t -> t.copy(output = t.output?.old(), sends = t.sends.mapKeys { it.key.old() }) }, buses = p.buses.map { it.copy(slot = it.slot.old()) },
            stacks = p.stacks.map { it.copy(bus = it.bus?.old()) }, master = p.master.copy(slot = 24),
        )
        assertEquals(p, decodeProject(encodeProject(old))); assertEquals(p, decodeProject(encodeProject(p)))
        assertEquals(16, old.tracks[0].output)
    }
}
