package com.riffforge.audio

import kotlin.math.abs

/**
 * Works out where another device is in its song from its MIDI clock: 24 ticks to a beat, and messages that
 * start, stop and place it. Ticks arrive unevenly, so tempo and place are those of a straight line through the
 * last ones. Times are of System.nanoTime. [feed] and what reads the result may run on different threads.
 */
class ClockFollower {
    private val times = LongArray(Window)
    private var count = 0L  // ticks since it began or was last lost
    /** The song position, in ticks, of the next one. */
    private var place = 0L
    /** Messages take effect with the tick after them. */
    private var starting = false
    private var line: Line? = null
    private class Line(val at: Long, val tick: Double, val period: Double)

    /** Whether the other device plays. Counts how often it has started or jumped. */
    @Volatile var running = false; private set
    @Volatile var starts = 0; private set

    /** One byte of clock, start, continue or stop. */
    @Synchronized fun feed(status: Int, at: Long) {
        when (status) {
            0xF8 -> tick(at)
            0xFA -> { place = 0; starting = true }
            0xFB -> starting = true
            0xFC -> { running = false; starting = false }
        }
    }
    /** Song position, in sixteenths. Devices only send it while they are stopped, or right before they go on. */
    @Synchronized fun place(sixteenths: Int) { place = sixteenths * 6L; if (running) { placed = count to place; starts++ } }

    private fun tick(at: Long) {
        val last = if (count > 0) times[((count - 1) % Window).toInt()] else at
        // After a pause it is a new clock.
        if (count > 0 && (at - last > Lost || at < last)) { count = 0; line = null; if (!starting) running = false }
        times[(count % Window).toInt()] = at
        count++
        if (starting) { starting = false; running = true; starts++; placed = count - 1 to place }
        if (running) place = placed.second + (count - 1 - placed.first) + 1
        fit()
    }
    /** The number of a tick, and what place in the song it is. */
    private var placed = 0L to 0L

    /** A line through the last ticks: fewer of them where the tempo has just changed. */
    private fun fit() {
        val all = minOf(count, Window.toLong()).toInt()
        if (all < 3) return
        val long = through(all); val short = if (all > Short) through(Short) else long
        line = if (abs(short.period / long.period - 1) > 0.03) short else long
    }
    private fun through(n: Int): Line {
        val end = times[((count - 1) % Window).toInt()]
        var sx = 0.0; var sy = 0.0; var sxx = 0.0; var sxy = 0.0
        for (i in 0 until n) {
            val x = -i.toDouble(); val y = (times[((count - 1 - i) % Window).toInt()] - end).toDouble()
            sx += x; sy += y; sxx += x * x; sxy += x * y
        }
        val period = (n * sxy - sx * sy) / (n * sxx - sx * sx)
        return Line(end + ((sy - period * sx) / n).toLong(), (count - 1).toDouble(), period)
    }

    /** Null until a few ticks have come, or when they no longer do. */
    @Synchronized fun bpm(now: Long): Double? = line?.takeIf { count > Short && now - it.at < Lost }?.let { 60e9 / (it.period * PerBeat) }
    /** The beat it plays at a moment, if it plays. */
    @Synchronized fun beat(now: Long): Double? {
        if (!running || count == 0L) return null
        val l = line ?: return placed.second.toDouble() / PerBeat
        if (now - l.at > Lost) { running = false; return null }
        return (placed.second + l.tick - placed.first + (now - l.at) / l.period) / PerBeat
    }

    companion object {
        const val PerBeat = 24
        private const val Window = 48
        private const val Short = 8
        private const val Lost = 500_000_000L
    }
}

/** How a song is brought in line with a clock: [rate] is how fast it should go, or it should jump by [jump] beats. */
class Steering(val rate: Double, val jump: Double)

/**
 * The song is heard on beat [here] with a tempo of [bpm] of its own, and the clock is at [there] with [clock]. Small
 * differences are made up for by going a little faster or slower. [cycle] is the length of what repeats, or 0.
 */
fun steer(here: Double, bpm: Double, there: Double, clock: Double, cycle: Double = 0.0): Steering {
    var off = there - here
    if (cycle > 0) { off = off.mod(cycle); if (off > cycle / 2) off -= cycle }
    if (abs(off) > 1.0) return Steering(clock / bpm, off)
    // Made up for within about a second.
    val catch = (off * 60 / clock).coerceIn(-0.1, 0.1)
    return Steering(clock / bpm * (1 + catch), 0.0)
}
