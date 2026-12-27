package com.riffforge

import com.riffforge.audio.*
import com.riffforge.model.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.random.Random

class HandsOnTest {
    // --- What plays next ---------------------------------------------------------------------------

    private val one = Project().addTrack(Instrument.Piano)
    private val piano = one.tracks[0].id
    /** Cells of a bar each, in the scenes given, with pitch 60 and the scene. */
    private fun grid(vararg scenes: Long) = scenes.fold(one) { p, s -> p.putCell(piano, s, Region(0, 0.0, 4.0, listOf(Note(0, 0.0, 1.0, 60 + s.toInt())))) }
    private fun Project.id(scene: Long) = track(piano)!!.cell(scene)!!.region.id
    private fun Project.after(scene: Long, f: Follow?, loop: Boolean = true) = updateCell(id(scene)) { it.copy(follow = f, loop = loop) }
    private fun Project.order(jam: Jam) = jam.turns.getValue(piano).map { t -> t.at to if (t.song) "song" else track(piano)!!.cells.find { it.region.id == t.cell }?.scene?.toString() ?: "-" }

    @Test fun `cells follow one another`() {
        val p = grid(1, 2, 3).after(1, Follow(2)).after(2, Follow(1, FollowAction.Next), loop = false).after(3, Follow(1, FollowAction.First))
        val jam = Jam().queue(piano, 4.0, p.id(1)).followed(p, 0.0, 40.0)
        assertEquals(listOf(4.0 to "1", 12.0 to "2", 16.0 to "3", 20.0 to "1", 28.0 to "2", 32.0 to "3", 36.0 to "1"), p.order(jam))
        // Written out as they are played, and kept as such.
        assertEquals(listOf(61 to 4.0, 61 to 8.0, 62 to 12.0, 63 to 16.0, 61 to 20.0), p.performed(jam, 0.0, 24.0).track(piano)!!.regions.flatMap { r -> r.notes.map { it.pitch to r.start + it.start } }.filter { it.second < 24 })
        assertEquals(5, p.keep(jam, 0.0, 24.0).track(piano)!!.regions.size)
        // Again further on, what was there keeps its numbers, so that nothing that sounds is started afresh.
        val more = jam.followed(p, 13.0, 60.0)
        assertEquals(jam.turns.getValue(piano), more.turns.getValue(piano).take(7)); assertTrue(more.turns.getValue(piano).size > 7)
        assertEquals(more.turns.getValue(piano).size, more.turns.getValue(piano).map { it.number }.toSet().size)
    }

    @Test fun `what is asked for comes before what follows by itself`() {
        val p = grid(1, 2, 3).after(1, Follow()).after(2, Follow())
        val jam = Jam().queue(piano, 0.0, p.id(1)).followed(p, 0.0, 30.0)
        assertNull(jam.next(piano, 1.0)); assertEquals(p.id(2), jam.coming(piano, 1.0)!!.cell); assertEquals(p.id(1), jam.current(piano, 1.0)!!.cell)
        assertEquals(listOf(0.0 to "1", 4.0 to "2", 8.0 to "3"), p.order(jam))
        val stopped = jam.queue(piano, 6.0, null).followed(p, 5.0, 30.0)
        assertEquals(listOf(0.0 to "1", 4.0 to "2", 6.0 to "-"), p.order(stopped))
        // Queued far off, others still come before it, and it may be called off.
        val far = jam.queue(piano, 16.0, p.id(1)).followed(p, 1.0, 22.0)
        assertEquals(listOf(0.0 to "1", 4.0 to "2", 8.0 to "3", 16.0 to "1", 20.0 to "2"), p.order(far)); assertEquals(16.0, far.next(piano, 1.0)!!.at, 0.0)
        assertEquals(p.order(jam), p.order(far.cancel(piano, 1.0).followed(p, 1.0, 22.0)))
        // Playback jumps while the second plays.
        assertEquals(listOf(0.0 to "2", 4.0 to "3"), p.order(jam.restart(0.0, 5.0).followed(p, 0.0, 30.0)))
    }

    @Test fun `cells that change, change what follows`() {
        val p = grid(1, 2).after(1, Follow(4))
        val jam = Jam().queue(piano, 0.0, p.id(1)).followed(p, 0.0, 30.0)
        assertEquals(listOf(0.0 to "1", 16.0 to "2"), p.order(jam))
        // It would have gone on a while ago: it does with the end of this round.
        assertEquals(listOf(0.0 to "1", 8.0 to "2"), p.after(1, Follow(1)).let { it.order(jam.followed(it, 6.0, 30.0)) })
        assertEquals(listOf(0.0 to "1"), p.after(1, null).let { it.order(jam.followed(it, 6.0, 30.0)) })
        assertEquals("while it is recorded into", listOf(0.0 to "1"), p.order(jam.followed(p, 6.0, 30.0, held = p.id(1))))
        assertEquals(listOf(0.0 to "1", 16.0 to "-"), p.after(1, Follow(4, FollowAction.Stop)).let { it.order(jam.followed(it, 6.0, 30.0)) })
        assertEquals(listOf(0.0 to "1", 16.0 to "song"), p.after(1, Follow(4, FollowAction.Song)).let { it.order(jam.followed(it, 6.0, 30.0)) })
    }

    @Test fun `chance is fair, stays among neighbours, and is the same when asked again`() {
        val p = listOf(1L, 2, 3).fold(grid(1, 2, 3).addScene().addScene().let { q -> q.putCell(piano, 5, Region(0, 0.0, 4.0)) }) { q, s -> q.after(s, Follow(1, FollowAction.Other)) }
        val row = p.track(piano)!!
        assertEquals(listOf(1L, 2L, 3L), row.neighbours(p.scenes, row.cell(2)!!).map { it.scene }); assertEquals(listOf(5L), row.neighbours(p.scenes, row.cell(5)!!).map { it.scene })
        val jam = Jam(luck = 5).queue(piano, 0.0, p.id(1)).followed(p, 0.0, 2000.0)
        val order = p.order(jam).map { it.second }
        assertEquals(501, order.size); assertTrue(order.zipWithNext().all { (a, b) -> a != b })
        listOf("1", "2", "3").forEach { s -> assertTrue("$s: ${order.count { it == s }}", order.count { it == s } in 120..215) }
        assertEquals(jam, jam.followed(p, 100.0, 2000.0))
        assertNotEquals(order, p.order(Jam(luck = 6).queue(piano, 0.0, p.id(1)).followed(p, 0.0, 2000.0)).map { it.second })
        val q = p.after(1, Follow(1, FollowAction.Again, FollowAction.Stop, 75))
        val rounds = (0 until 400).map { l -> q.order(Jam(luck = l).queue(piano, 0.0, q.id(1)).followed(q, 0.0, 5.0)).last().second }
        assertTrue("${rounds.count { it == "1" }}", rounds.count { it == "1" } in 265..335); assertEquals(setOf("1", "-"), rounds.toSet())
    }

    @Test fun `a cell is heard before its recording is finished`() {
        val p = Project(bpm = 120).addTrack(Instrument.Audio); val t = p.tracks[0].id
        val before = Region(-7, 0.0, 4.0, clip = AudioClip("part.wav", 0.1))
        val jam = Jam(early = mapOf(-7L to EarlyStart(Cell(1, before), Double.MAX_VALUE))).queue(t, 8.0, -7)
        fun heard(q: Project, j: Jam) = q.performed(j, 0.0, 17.0).track(t)!!.regions.map { r -> Triple(r.start to r.end, r.clip!!.file, r.clip!!.offset) }
        assertEquals(Triple(8.0 to 12.0, "part.wav", 0.1), heard(p, jam)[0])
        val q = p.putCell(t, 1, before.copy(clip = AudioClip("all.wav", 0.1))); val done = jam.finished(-7, q.track(t)!!.cell(1)!!.region.id, 9.0)
        val all = heard(q, done)
        assertEquals(listOf(8.0 to 9.0, 9.0 to 12.0, 12.0 to 16.0), all.take(3).map { it.first }); assertEquals(listOf("part.wav", "all.wav", "all.wav"), all.take(3).map { it.second })
        assertEquals(0.6, all[1].third, 1e-9); assertEquals(0.1, all[2].third, 1e-9)
        // What sounds goes on: its number has not changed.
        assertEquals(p.performed(jam, 0.0, 17.0).track(t)!!.regions[0].id, q.performed(done, 0.0, 17.0).track(t)!!.regions[0].id)
        assertEquals(q.performed(done, 0.0, 17.0).track(t)!!.regions.size, q.performed(done, 0.0, 17.0).track(t)!!.regions.map { it.id }.toSet().size)
        assertEquals("nothing of the copy is kept", listOf("all.wav"), q.keep(done, 0.0, 12.0).track(t)!!.regions.map { it.clip!!.file })
    }

    // --- Groups --------------------------------------------------------------------------------------

    private val band = Project().addTrack(Instrument.Drums).addTrack(Instrument.Bass).addTrack(Instrument.Piano).addBus("Room")
    private val ids = band.tracks.map { it.id }; private val room = band.buses[0].id

    @Test fun `a group's fader scales its channels`() {
        val p = band.addGroup("Band", setOf(ids[0], ids[1], room), vca = true).updateTrack(ids[0]) { it.copy(gain = 0.8f, automation = listOf(Automation(null, VolumeParam, listOf(AutomationPoint(0.0, 0.5f))))) }
        assertSame(p, p.mixed())
        val g = p.groups[0].id
        val m = p.updateGroup(g) { it.copy(gain = 0.5f, soloed = true) }.mixed()
        assertEquals(0.4f, m.track(ids[0])!!.gain, 1e-6f); assertEquals(0.25f, m.track(ids[0])!!.automation[0].points[0].value, 1e-6f); assertEquals(band.buses[0].gain / 2, m.buses[0].gain, 1e-6f)
        assertEquals(listOf(true, true, false), m.tracks.map { it.soloed }); assertFalse(m.buses[0].soloed); assertSame(p.tracks[2], m.tracks[2])
        // Two of them multiply, also with a folder above.
        val two = p.updateGroup(g) { it.copy(gain = 0.5f) }.addGroup(null, setOf(ids[0]), vca = true).let { q -> q.updateGroup(q.groups[1].id) { it.copy(gain = 0.5f, muted = true) } }
        assertEquals(0.2f, two.mixed().tracks[0].gain, 1e-6f); assertTrue(two.mixed().tracks[0].muted); assertEquals("Group 1", two.groups[1].name)
        val folder = two.addStack(setOf(ids[0]), StackKind.Folder)!!.let { q -> q.updateStack(q.stacks[0].id) { it.copy(gain = 0.5f) } }
        assertEquals(0.1f, folder.mixed().track(ids[0])!!.gain, 1e-6f)
        assertEquals("only the folder is worked in", 0.4f, folder.flattenStack(folder.stacks[0].id).track(ids[0])!!.gain, 1e-6f)
        // A fader that was taken away does nothing any more.
        assertSame(p.tracks[0], p.updateGroup(g) { it.copy(gain = 0.5f, vca = false) }.mixed().tracks[0])
    }

    @Test fun `linked channels move together`() {
        val p = band.addGroup("A", setOf(ids[0], ids[1])).addGroup("B", setOf(ids[1], ids[2]), setOf(GroupLink.Mute))
        assertEquals(setOf(ids[0], ids[1]), p.linked(ids[1], GroupLink.Volume)); assertEquals(ids.toSet(), p.linked(ids[1], GroupLink.Mute)); assertEquals(setOf(ids[2]), p.linked(ids[2], GroupLink.Solo))
        assertEquals(listOf(true, true, true), p.setMuted(ids[1], true).tracks.map { it.muted }); assertEquals(listOf(true, true, false), p.setMuted(ids[0], true).tracks.map { it.muted })
        assertEquals(setOf(ids[1]), p.updateGroup(p.groups[0].id) { it.copy(on = false) }.linked(ids[1], GroupLink.Volume))
        assertFalse(p.updateGroup(p.groups[0].id) { it.copy(members = it.members + room) }.setSoloed(ids[0], true).buses[0].soloed)
        assertEquals(0.25f, linkedMove(GroupLink.Volume, 0.5f, 1f, 0.5f), 1e-6f); assertEquals(MaxGain, linkedMove(GroupLink.Volume, 1f, 0.5f, 1f), 1e-6f)
        assertEquals(0.7f, linkedMove(GroupLink.Volume, 0f, 0f, 0.7f), 1e-6f); assertEquals(0.3f, linkedMove(GroupLink.Volume, 0.3f, 0f, 0.7f), 1e-6f); assertEquals(1f, linkedMove(GroupLink.Pan, 0.8f, 0f, 0.5f), 1e-6f)
        // Channels that are gone leave their groups.
        val fewer = p.deleteTrack(ids[1]).deleteTrack(ids[0])
        assertEquals(listOf("B"), fewer.groups.map { it.name }); assertEquals(setOf(ids[2]), fewer.groups[0].members)
    }

    // --- MIDI learn ------------------------------------------------------------------------------------

    private fun cc(n: Int, ch: Int = 0) = MidiSource(MidiKind.Control, ch, n)

    @Test fun `a knob does one thing, and a thing has one knob`() {
        val a = MidiTarget.control(ids[0], null to VolumeParam); val b = MidiTarget(MidiDoes.Mute, ids[0])
        val l = emptyList<MidiLink>().learn(cc(7), a).learn(cc(8), b)
        assertEquals(listOf(cc(8) to b, cc(7) to a), l.learn(cc(7), a).map { it.source to it.target })
        assertEquals(listOf(cc(8) to a), l.learn(cc(8), a).map { it.source to it.target })
        val set = l.map { if (it.target == a) it.copy(from = 1f, to = 0.2f) else it }.learn(cc(9), a)
        assertEquals("its range stays", 0.2f, set.last().to); assertEquals(1f, set.last().place(0), 1e-6f); assertEquals(0.2f, set.last().place(127), 1e-6f)
        listOf(Turning.Twos to (3 to 125), Turning.Offset to (67 to 61), Turning.Signed to (3 to 67)).forEach { (t, v) -> assertEquals(3, t.steps(v.first)); assertEquals(-3, t.steps(v.second)) }
        val step = MidiLink(cc(1), a, 0.2f, 0.8f, Turning.Twos)
        assertEquals(0.56f, step.step(0.5f, 10), 1e-6f); assertEquals(0.8f, step.step(0.79f, 63), 1e-6f); assertEquals(0.2f, step.step(0.21f, 65), 1e-6f)
        val p = band.copy(midi = l + MidiLink(cc(20), MidiTarget(MidiDoes.Scene, number = 2)) + MidiLink(cc(21), MidiTarget(MidiDoes.Cell, ids[1], number = 2)))
        assertEquals(1, p.deleteScene(2).deleteTrack(ids[0]).midi.size + 1); assertEquals(3, p.deleteTrack(ids[1]).midi.size)
        val back = kotlinx.serialization.json.Json.let { it.decodeFromString<Project>(it.encodeToString(Project.serializer(), p.addGroup("G", ids.toSet(), vca = true))) }
        assertEquals(p.midi, back.midi); assertEquals("G", back.groups[0].name)
    }

    @Test fun `assigned knobs and keys go no further`() {
        val log = ArrayList<String>(); val clock = ArrayList<String>(); var taken = setOf<MidiSource>()
        val p = MidiParser({ n, _ -> log += "+$n" }, { log += "-$it" }, { n, _ -> log += "wheel$n" }, { s, v -> (s in taken).also { if (it) log += "${s.label}=$v" } }, { s, v, at -> clock += "%X:%d@%d".format(s, v, at) })
        fun feed(vararg b: Int) = p.feed(ByteArray(b.size) { b[it].toByte() }, 0, b.size, 5)
        feed(0x92, 60, 100); taken = setOf(MidiSource(MidiKind.Note, 2, 60), cc(1, 2))
        feed(0x82, 60, 0, 0x92, 60, 90, 60, 0, 0x93, 60, 1, 0xB2, 1, 9, 0xB3, 1, 9)
        assertEquals(listOf("+60", "-60", "Note C4, ch 3=90", "Note C4, ch 3=0", "+60", "CC 1, ch 3=9", "wheel1"), log)
        // Clock comes in the middle of other messages, and a place in the song of two bytes.
        log.clear(); feed(0x93, 0xF8, 62, 0xFA, 80, 0xF2, 8, 0xF8, 1, 0xFB, 0xFC, 0xFE, 64, 64)
        assertEquals(listOf("+62"), log); assertEquals(listOf("F8:0@5", "FA:0@5", "F8:0@5", "F2:136@5", "FB:0@5", "FC:0@5"), clock)
    }

    // --- MIDI clock --------------------------------------------------------------------------------------

    private val out = ArrayList<Pair<Int, Long>>()
    private val player = MidiPlayer(object : MidiPort {
        override fun send(device: String, message: ByteArray, at: Long) { assertEquals("Box", device); out += (if (message.size == 1) message[0].toInt() and 0xFF else 0xF20000 or (message[2].toInt() shl 7) or message[1].toInt()) to at }
        override fun flush(device: String) { out += -1 to 0L }
    })
    /** 120 beats a minute from [from], a pump every 7 ms, heard 20 ms late. */
    private fun play(p: Project, ms: Int, from: Double = 0.0, countIn: Double = 0.0, jump: Int = 1, start: Long = 1000) {
        for (t in 0..ms step 7) {
            var beat = from - countIn + t / 500.0; var lap = 0
            if (p.loopOn) while (beat >= p.loopEnd) { beat -= p.loopEnd - p.loopStart; lap++ }
            player.pump(SongClock(true, beat, from, jump, lap, (start + t + 20) * 1_000_000), (start + t) * 1_000_000)
        }
    }
    private fun ticks() = out.filter { it.first == 0xF8 }.map { it.second / 1e6 }

    @Test fun `devices are sent the clock`() {
        val p = Project(bpm = 120); player.update(p); player.clockTo(setOf("Box")); assertEquals(setOf("Box"), player.devices)
        player.pump(SongClock(false, 0.0, 0.0, 0, 0, 0), 0); play(p, 1000)
        assertEquals(0xFA, out[0].first); assertEquals(1019.0, out[0].second / 1e6, 0.01); assertEquals(0xF8, out[1].first)
        ticks().forEachIndexed { i, t -> assertEquals(1020 + i * 500 / 24.0, t, 0.01) }; assertTrue(ticks().size in 47..52)
        out.clear(); player.pump(SongClock(false, 2.0, 0.0, 2, 0, 0), 0); assertEquals(listOf(-1, 0xFC), out.map { it.first })
        // From the middle, to the next sixteenth. Ticks before it do no harm.
        out.clear(); play(p, 500, from = 5.1, jump = 3)
        assertEquals(0xF20000 + 21, out[0].first); val go = out.indexOfFirst { it.first == 0xFB }
        assertEquals(1020 + 75.0, out[go + 1].second / 1e6, 0.01); assertTrue(out.none { it.first == 0xFA })
        // Another start, without a stop between, stops the device first.
        out.clear(); play(p, 100, from = 0.0, jump = 4); assertEquals(listOf(-1, 0xFC, 0xFA, 0xF8), out.take(4).map { it.first })
        out.clear(); player.clockTo(emptySet()); assertEquals(listOf(0xFC), out.map { it.first })
    }

    @Test fun `the clock runs on round the cycle and through a count-in`() {
        val p = Project(bpm = 120, loopOn = true, loopStart = 1.0, loopEnd = 3.0); player.update(p); player.clockTo(setOf("Box"))
        player.pump(SongClock(false, 0.0, 0.0, 0, 0, 0), 0); play(p, 3000)
        ticks().zipWithNext().forEach { (a, b) -> assertEquals(500 / 24.0, b - a, 0.02) }
        assertEquals(1, out.count { it.first == 0xFA }); assertEquals(0, out.count { it.first == 0xFC })
        out.clear(); player.update(Project(bpm = 120)); play(Project(bpm = 120), 3000, countIn = 4.0, jump = 2)
        val start = out.indexOfFirst { it.first == 0xFA }
        assertEquals(3020.0, out[start + 1].second / 1e6, 0.01); assertEquals(96, out.take(start).count { it.first == 0xF8 })
    }

    private fun ms(t: Double) = (t * 1e6).roundToLong()

    @Test fun `a clock that arrives unevenly is followed`() {
        val c = ClockFollower(); val luck = Random(3)
        fun period(bpm: Double) = 60000 / bpm / 24
        assertNull(c.bpm(0)); assertNull(c.beat(0))
        c.place(16); c.feed(0xFB, ms(990.0)); assertFalse(c.running)
        var t = 1000.0
        repeat(240) { c.feed(0xF8, ms(t + luck.nextDouble(-1.5, 1.5))); t += period(123.4) }
        assertTrue(c.running); assertEquals(1, c.starts)
        assertEquals(123.4, c.bpm(ms(t))!!, 0.3); assertEquals(4 + 10.0, c.beat(ms(t))!!, 0.006)
        assertEquals("between ticks too", 14.25, c.beat(ms(t + period(123.4) * 6))!!, 0.008)
        // Another tempo, within a beat.
        repeat(20) { c.feed(0xF8, ms(t + luck.nextDouble(-0.5, 0.5))); t += period(90.0) }
        assertEquals(90.0, c.bpm(ms(t))!!, 1.5); assertEquals(14 + 20 / 24.0, c.beat(ms(t))!!, 0.02)
        c.feed(0xFC, ms(t)); assertFalse(c.running); assertNull(c.beat(ms(t)))
        // It goes on from where it stopped, or from the top.
        repeat(10) { c.feed(0xF8, ms(t)); t += period(90.0) }
        c.feed(0xFB, ms(t)); c.feed(0xF8, ms(t)); assertEquals(14 + 20 / 24.0, c.beat(ms(t))!!, 0.03); assertEquals(2, c.starts)
        c.feed(0xFA, ms(t + 1)); c.feed(0xF8, ms(t + period(90.0))); assertEquals(0.0, c.beat(ms(t + period(90.0)))!!, 0.03); assertEquals(3, c.starts)
        // Unplugged.
        assertNull(c.beat(ms(t + 2000))); assertFalse(c.running); assertNull(c.bpm(ms(t + 2000)))
    }

    @Test fun `a clock that comes in bunches is followed evenly`() {
        // Held up for a while now and then, after which what was missed comes at once; and always up to 8 ms late.
        for (hold in listOf(60.0, 150.0, 300.0)) for (seed in 1..5) {
            val c = ClockFollower(); val luck = Random(seed); val period = 60000 / 131.4 / 24
            c.feed(0xFA, ms(1000.0)); var free = 0.0; var worst = 0.0; var fastest = 0.0
            for (i in 0 until 480) {
                val due = 1000 + i * period
                if (i % 96 == 80) free = due + hold
                val came = maxOf(due + luck.nextDouble(0.0, 8.0), free).also { free = maxOf(free, it) }
                c.feed(0xF8, ms(came))
                if (i > 60) { worst = maxOf(worst, abs(c.beat(ms(came))!! - (came - 1000) / period / 24)); fastest = maxOf(fastest, abs(c.bpm(ms(came))!! / 131.4 - 1)) }
            }
            assertTrue("held $hold: off by $worst beats", worst < 0.04); assertTrue("held $hold: tempo off by $fastest", fastest < 0.03)
        }
    }

    @Test fun `the song is steered to where the clock is`() {
        // A simulated song that starts 0.2 beats late, at a tempo that is not quite the clock's.
        var here = -0.2; var there = 0.0; var worst = 0.0
        repeat(400) { i ->
            val s = steer(here, 120.0, there, 121.3)
            assertEquals(0.0, s.jump, 0.0); worst = maxOf(worst, abs(s.rate - 121.3 / 120))
            here += 0.015 * 120 / 60 * s.rate; there += 0.015 * 121.3 / 60
            if (i > 300) assertEquals(there, here, 0.01)
        }
        assertTrue(worst < 0.11)
        assertEquals(3.0, steer(5.0, 120.0, 8.0, 120.0).jump, 1e-9)
        assertEquals("round a cycle of 4 beats", 0.0, steer(7.9, 120.0, 12.1, 120.0, 4.0).jump, 0.0); assertTrue(steer(7.9, 120.0, 12.1, 120.0, 4.0).rate > 1); assertTrue(steer(4.1, 120.0, 11.9, 120.0, 4.0).rate < 1)
    }
}
