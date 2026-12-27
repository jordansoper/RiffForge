package com.riffforge.audio

import com.riffforge.model.*
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Where the engine is in the song: [beat] is heard at [at], in System.nanoTime. Notes before [from] are skipped. */
class SongClock(val playing: Boolean, val beat: Double, val from: Double, val jumps: Int, val laps: Int, val at: Long)

/** Connections to other devices, by name. */
interface MidiPort {
    /** To be sent at a moment of System.nanoTime, or at once if that is past. */
    fun send(device: String, message: ByteArray, at: Long)
    /** Forgets what has not been sent yet. Not every device can. */
    fun flush(device: String)
}

/** A place in a song that may be going round its cycle. */
private data class Spot(val lap: Int, val beat: Double) : Comparable<Spot> {
    override fun compareTo(other: Spot) = compareValuesBy(this, other, { it.lap }, { it.beat })
}

/**
 * Plays external MIDI tracks in time with the engine. [pump] is called often and sends everything due within
 * [Ahead], marked with the exact moment it is for, so the timing does not depend on when it is called.
 * Use it from one thread.
 */
class MidiPlayer(private val port: MidiPort) {
    private class Sounding(val pitch: Int, val until: Spot, val start: Double)
    private inner class Part(var track: Track) {
        val notes = ArrayList<PlayNote>()
        var audible = true
        /** Everything before this has been sent. Null while stopped. */
        var sent: Spot? = null
        val sounding = ArrayList<Sounding>()
        val live = HashSet<Int>()
        var last = 0L
        var volume = -1; var pan = -1
        var wheels = emptyList<Wheel>()
        /** What the device was last sent for each wheel, and which of them the player has taken from the song. */
        val turned = HashMap<Int, Int>()
        val touched = HashSet<Int>()

        fun turn(number: Int, value: Float, at: Long) {
            val v = wheelValue(number, value)
            if (v == (turned[number] ?: wheelRest(number)?.let { wheelValue(number, it) })) return
            turned[number] = v
            send(*wheelMessage(number, v, channel), at = at)
        }
        /** As the song has them on [beat]. */
        fun turnAll(beat: Double, at: Long) = wheels.forEach { w -> if (w.number !in touched) turn(w.number, w.points.valueAt(beat + 1e-6), at) }
        fun restWheels(at: Long) = turned.keys.toList().forEach { n -> wheelRest(n)?.let { turn(n, it, at) } }

        fun send(vararg bytes: Int, at: Long = 0) {
            val device = track.midiOut.device ?: return
            last = max(last, at)
            port.send(device, ByteArray(bytes.size) { bytes[it].toByte() }, at)
        }
        val channel get() = track.midiOut.channel
        fun off(pitch: Int, at: Long = 0) = send(0x80 or channel, pitch, 0, at = at)

        fun release() {
            val pitches = sounding.map { it.pitch }
            pitches.forEach { off(it) }
            // Where a note was already on its way and could not be called back, this follows it.
            if (pitches.isNotEmpty() && last > 0) (last + 1_000_000).let { after -> pitches.forEach { off(it, after) } }
            sounding.clear()
        }
        /** What sounds may now end sooner, or not be there at all. */
        fun shorten() = sounding.replaceAll { s ->
            val until = notes.filter { it.pitch == s.pitch && abs(it.start - s.start) < 1e-6 }.maxOfOrNull { it.end }?.let { Spot(s.until.lap, it) } ?: sent ?: s.until
            if (until < s.until) Sounding(s.pitch, until, s.start) else s
        }
        fun releaseLive() { live.forEach { off(it) }; live.clear() }

        fun setUp() {
            track.midiOut.device?.let { d -> track.midiOut.selection().forEach { port.send(d, it, 0) } }
            volume = -1; pan = -1
            turned.clear()
            controls(null, 0)
        }

        fun controls(beat: Double?, at: Long) {
            fun value(param: Int, resting: Float) = track.heardAutomationOf(null to param)?.points?.takeIf { it.isNotEmpty() }.let { p -> if (p == null) resting else p.valueAt(beat ?: 0.0) }
            val v = volumeCc(value(VolumeParam, track.gain)); val p = panCc(value(PanParam, track.pan))
            if (v != volume) { volume = v; send(0xB0 or channel, 7, v, at = at) }
            if (p != pan) { pan = p; send(0xB0 or channel, 10, p, at = at) }
        }
    }

    /** A device that is sent the clock: 24 ticks to a beat, and where the song starts and stops. */
    private inner class Clocked(val device: String) {
        var sent: Spot? = null
        /** Where it is to begin, until it has. */
        var begins: Spot? = null
        private fun send(vararg bytes: Int, at: Long = 0) = port.send(device, ByteArray(bytes.size) { bytes[it].toByte() }, at)

        fun stop() { if (sent != null) send(0xFC); sent = null; begins = null }

        /** [from] is the first beat that is played, or null to join a song under way. */
        fun tick(c: SongClock, until: Spot, from: Double?) {
            if (sent == null) {
                // It can only begin on a sixteenth.
                val sixteenth = ceil((from ?: until.beat) * 4 - 1e-6).toInt()
                val l = loop
                begins = Spot(if (from != null) c.laps else until.lap, sixteenth / 4.0).let { if (l != null && c.cycling && it.beat >= l.endInclusive - 1e-6) Spot(it.lap + 1, l.start) else it }
                val at = (begins!!.beat * 4).roundToInt().coerceIn(0, 16383)
                if (at > 0) send(0xF2, at and 127, at shr 7)
                sent = if (from != null) Spot(c.laps, min(c.beat, from)) else until
            }
            val last = sent!!
            if (last >= until) return
            val l = loop
            for (lap in last.lap..until.lap) {
                val a = if (lap == last.lap) last.beat else l?.start ?: return
                val b = if (lap == until.lap) until.beat else l?.endInclusive ?: return
                var k = ceil(a * ClockFollower.PerBeat - 1e-6).toLong()
                while (k < b * ClockFollower.PerBeat - 1e-6) {
                    val here = Spot(lap, k.toDouble() / ClockFollower.PerBeat); val at = max(1L, time(here, c))
                    begins?.let { if (here.lap > it.lap || here.lap == it.lap && here.beat >= it.beat - 1e-6) { send(if (it.beat > 0) 0xFB else 0xFA, at = max(1L, at - 1_000_000)); begins = null } }
                    send(0xF8, at = at)
                    k++
                }
            }
            sent = until
        }
    }
    private val clocked = LinkedHashMap<String, Clocked>()
    /** Devices that follow the song by its clock. */
    fun clockTo(names: Set<String>) {
        (clocked.keys - names).forEach { clocked.remove(it)?.stop() }
        (names - clocked.keys).forEach { clocked[it] = Clocked(it) }
    }

    private val parts = LinkedHashMap<Long, Part>()
    private var tempo = TempoMap(120, emptyList())
    private var loop: ClosedRange<Double>? = null
    private var loopMoved = false
    private var jumps: Int? = null
    private var firstLap = 0
    private var playing = false

    /** Devices these tracks play, and those that follow. */
    val devices: Set<String> get() = parts.values.mapNotNull { it.track.midiOut.device }.toSet() + clocked.keys

    /** [p] is the project as mixed; see [mixed]. */
    fun update(p: Project) {
        tempo = p.tempo
        val cycle = (p.loopStart..p.loopEnd).takeIf { p.loopOn && p.loopEnd > p.loopStart }
        if (cycle != loop) { loop = cycle; loopMoved = true }
        val tracks = p.tracks.filter { it.instrument == Instrument.ExternalMidi }
        parts.values.filter { old -> tracks.none { it.id == old.track.id } }.forEach { it.release(); it.releaseLive(); parts -= it.track.id }
        val solo = p.tracks.any { it.soloed }
        tracks.forEach { t ->
            val known = parts[t.id]
            val part = known ?: Part(t).also { parts[t.id] = it }
            val moved = known != null && (known.track.midiOut.device != t.midiOut.device || known.channel != t.midiOut.channel)
            if (moved) { part.release(); part.releaseLive() }
            val fresh = known == null || moved || known.track.midiOut.selection().map { it.toList() } != t.midiOut.selection().map { it.toList() }
            if (known == null || known.track.regions !== t.regions || known.track.arping != t.arping) {
                part.wheels = t.wheelsOfSong()
                part.notes.clear(); part.notes += Project(tracks = listOf(t)).flatten().sortedBy { it.start }
                part.shorten()
            }
            part.track = t
            val audible = !t.muted && (!solo || t.soloed)
            if (!audible && part.audible) { part.release(); part.releaseLive() }
            part.audible = audible
            if (fresh) part.setUp() else if (!playing) part.controls(null, 0)
        }
    }

    /** A device was plugged in, so it knows nothing yet. */
    fun connected(device: String) { parts.values.filter { it.track.midiOut.device == device }.forEach { it.setUp() }; clocked[device]?.sent = null }

    fun noteOn(track: Long, pitch: Int, velocity: Float) {
        val part = parts[track]?.takeIf { it.audible } ?: return
        part.live += pitch
        part.send(0x90 or part.channel, pitch, midiVelocity(velocity))
    }
    fun noteOff(track: Long, pitch: Int) { parts[track]?.let { if (it.live.remove(pitch)) it.off(pitch) } }

    fun wheel(track: Long, number: Int, value: Float) {
        val part = parts[track]?.takeIf { it.audible } ?: return
        part.touched += number
        part.turn(number, value, 0)
    }

    /** Silences everything, including notes that something else left hanging. */
    fun panic() = parts.values.forEach { p ->
        p.release(); p.releaseLive()
        p.send(0xB0 or p.channel, 123, 0); p.send(0xB0 or p.channel, 120, 0)
    }

    /** [clock] is null while there is no sound output. */
    fun pump(clock: SongClock?, now: Long) {
        val on = clock?.playing == true
        val jumped = jumps != null && clock != null && clock.jumps != jumps
        if (playing && (!on || jumped)) {
            devices.forEach(port::flush)
            parts.values.forEach { p -> p.release(); if (p.wheels.isNotEmpty()) p.restWheels(p.last + 2_000_000); p.sent = null; p.last = 0 }
            clocked.values.forEach { it.stop() }
        }
        var start: Double? = null
        if (clock != null) {
            if (on && (!playing || jumped)) {
                firstLap = clock.laps
                // When only the sound output was away for a moment, as when headphones are plugged in, the song has
                // gone on: what came before must not be played again.
                val begun = if (jumps == null) tempo.seconds(clock.beat) - tempo.seconds(clock.from) < 0.25 else jumped
                if (begun) start = clock.from
                parts.values.forEach { it.touched.clear(); it.sent = if (begun) Spot(clock.laps, clock.from) else null }
            }
            jumps = clock.jumps
        }
        playing = on
        if (clock == null || !on) { loopMoved = false; return }
        parts.values.forEach { part ->
            val early = part.track.midiOut.earlyMs * 1_000_000L
            val until = spot(clock, now + Ahead + early)
            val from = part.sent
            // A track or cycle that changes under way carries on from here.
            if (from == null || loopMoved) {
                part.sent = until
                part.sounding.replaceAll { if (it.until.lap > until.lap) Sounding(it.pitch, until, it.start) else it }
            }
            part.controls(until.beat, now + Ahead)
            if (part.sent!! < until) {
                if (until.lap != part.sent!!.lap) part.touched.clear()
                // A moment early, so that a note finds its wheels where they should be.
                if (part.audible && until.beat >= clock.from) part.turnAll(until.beat, max(1L, time(part.sent!!, clock) - early))
                part.play(part.sent!!, until, clock, early); part.sent = until
            }
        }
        if (clocked.isNotEmpty()) {
            val until = spot(clock, now + Ahead)
            clocked.values.forEach { d ->
                // The cycle has changed: the song may go back to where it was not going to.
                if (loopMoved && d.sent != null && until < d.sent!!) d.sent = until
                d.tick(clock, until, start)
            }
        }
        loopMoved = false
    }

    private val SongClock.cycling get() = loop.let { it != null && beat < it.endInclusive }
    private val ClosedRange<Double>.seconds get() = tempo.seconds(endInclusive) - tempo.seconds(start)

    private fun spot(c: SongClock, at: Long): Spot {
        var s = tempo.seconds(c.beat) + (at - c.at) / 1e9
        var lap = c.laps
        val l = loop
        if (l != null && c.cycling) {
            val end = tempo.seconds(l.endInclusive); val start = tempo.seconds(l.start); val length = max(0.01, end - start)
            while (s >= end) { s -= length; lap++ }
            // What is heard can still be the end of the last time round.
            if (s < start && lap > firstLap) { s += length; lap-- }
        }
        return Spot(lap, tempo.beat(s))
    }

    private fun time(s: Spot, c: SongClock): Long {
        val laps = if (s.lap == c.laps) 0.0 else (s.lap - c.laps) * (loop?.seconds ?: 0.0)
        return c.at + ((laps + tempo.seconds(s.beat) - tempo.seconds(c.beat)) * 1e9).toLong()
    }

    /** Sends what lies between two places, in order. */
    private fun Part.play(from: Spot, until: Spot, c: SongClock, early: Long) {
        fun at(s: Spot) = max(1L, time(s, c) - early)
        fun end(before: Spot) {
            sounding.filter { it.until <= before }.sortedBy { it.until }.forEach { off(it.pitch, at(it.until)); sounding -= it }
        }
        val l = loop
        for (lap in from.lap..until.lap) {
            val a = if (lap == from.lap) from.beat else l?.start ?: return
            val b = if (lap == until.lap) until.beat else l?.endInclusive ?: return
            var i = notes.binarySearch { if (it.start < a - 1e-9) -1 else 1 }.let { -it - 1 }
            while (i < notes.size && notes[i].start < b - 1e-9) {
                val n = notes[i++]; val on = Spot(lap, n.start)
                if (!audible) continue
                end(on)
                sounding.find { it.pitch == n.pitch }?.let { off(it.pitch, at(on)); sounding -= it }
                send(0x90 or channel, n.pitch, midiVelocity(n.velocity), at = at(on))
                sounding += Sounding(n.pitch, Spot(lap, if (l != null && c.cycling && n.start < l.endInclusive) min(n.end, l.endInclusive) else n.end), n.start)
            }
        }
        end(until)
    }

    companion object {
        private fun wheelValue(number: Int, v: Float) = if (number == BendWheel) (8192 + v * if (v < 0) 8192 else 8191).roundToInt().coerceIn(0, 16383) else (v * 127).roundToInt().coerceIn(0, 127)
        /** Longer than any pause between two calls of [pump], but short enough to stop without a tail. */
        const val Ahead = 50_000_000L
        private fun midiVelocity(v: Float) = (v * 127).roundToInt().coerceIn(1, 127)
    }
}
