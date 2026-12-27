package com.riffforge.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.riffforge.audio.AudioController
import com.riffforge.audio.ClockFollower
import com.riffforge.audio.steer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/** Plays the song in time with the MIDI clock of another device, which also starts and stops it. */
class ClockIn(private val vm: DawViewModel, private val scope: CoroutineScope) {
    @Volatile private var enabled = false
    private val clock = ClockFollower()
    /** Whether a clock is there, and is being followed. */
    var present by mutableStateOf(false); private set
    private var following = false
    private var seen = 0
    private var began = 0L
    private var jumped = 0L
    private var steady = 0
    private var sum = 0.0
    @Volatile private var job: Job? = null

    fun enable(on: Boolean) { enabled = on; if (!on) { job?.cancel(); job = null; end() } }

    /** On a MIDI thread. */
    fun feed(status: Int, value: Int, at: Long) {
        if (!enabled) return
        if (status == 0xF2) { clock.place(value); return }
        clock.feed(status, at)
        if (job == null) synchronized(this) { if (job == null) job = scope.launch { watch() } }
    }

    private suspend fun watch() {
        var quiet = 0
        while (quiet < 100) {
            quiet = if (clock.bpm(System.nanoTime()) == null && !clock.running) quiet + 1 else 0
            step(System.nanoTime())
            delay(15)
        }
        end(); job = null
    }
    private fun end() { present = false; if (following) { following = false; vm.stop() }; AudioController.setRate(1.0) }

    private fun step(now: Long) {
        val bpm = clock.bpm(now)
        present = bpm != null
        if (bpm != null) keepTempo(bpm)
        if (!clock.running) { if (following) { following = false; AudioController.setRate(1.0); if (AudioController.isPlaying) vm.stop() }; return }
        val there = clock.beat(now) ?: return
        if (clock.starts != seen) {
            seen = clock.starts
            if (vm.recording || vm.performing || vm.cellTake != null) return
            // From the sixteenth it is in, so that what starts there is heard. The rest is caught up with.
            vm.playFrom(floor(there * 4) / 4)
            following = true; began = now
            return
        }
        if (!following) return
        val c = AudioController.clock()
        if (c?.playing != true) {
            // Stopped here: then it stays stopped until the other device starts again.
            if (now - began > 1_000_000_000) { following = false; AudioController.setRate(1.0) }
            return
        }
        val p = vm.project
        val beat = clock.beat(c.at) ?: return
        val s = steer(c.beat, p.tempo.bpm(c.beat).toDouble(), beat, bpm ?: return, if (p.loopOn && vm.jam == null && c.beat < p.loopEnd) p.loopEnd - p.loopStart else 0.0)
        AudioController.setRate(s.rate)
        if (s.jump != 0.0 && now - jumped > 700_000_000 && now - began > 700_000_000 && !vm.recording && !vm.performing && vm.cellTake == null) { jumped = now; vm.seek(c.beat + s.jump) }
    }

    /** The tempo of the project becomes that of the clock, if it has only one. The rest is a matter of speed. */
    private fun keepTempo(bpm: Double) {
        val p = vm.project
        val off = clock.settled && p.tempoChanges.isEmpty() && abs(bpm - p.bpm) > 0.6 && bpm.roundToInt() in 20..400
        if (off) { steady++; sum += bpm } else { steady = 0; sum = 0.0 }
        // The average, as a single reading may be a little out.
        if (steady > 40) { val even = (sum / steady).roundToInt(); steady = 0; sum = 0.0; if (even != p.bpm) vm.edit("clock") { it.copy(bpm = even) } }
    }
}
