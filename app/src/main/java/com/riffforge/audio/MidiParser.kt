package com.riffforge.audio

import com.riffforge.model.BendWheel
import com.riffforge.model.PressureWheel
import com.riffforge.model.bendOf
import com.riffforge.model.isWheel

/** Splits a MIDI byte stream into notes and moves of wheels (see model/Curves.kt), handling running status and the sustain pedal. */
class MidiParser(private val on: (pitch: Int, velocity: Int) -> Unit, private val off: (pitch: Int) -> Unit, private val wheel: (number: Int, value: Float) -> Unit = { _, _ -> }) {
    private var status = 0
    private var first = -1
    private var pedal = false
    private val down = BooleanArray(128)
    private val held = BooleanArray(128)  // released, but the pedal keeps it sounding

    fun feed(data: ByteArray, offset: Int, count: Int) {
        for (i in offset until offset + count) {
            val b = data[i].toInt() and 0xFF
            when {
                b >= 0xF8 -> {}  // clock and the like can arrive in the middle of a message
                b >= 0x80 -> { status = if (b < 0xF0) b else 0; first = -1 }
                status == 0 -> {}  // inside a system message
                status shr 4 == 0xC -> {}
                status shr 4 == 0xD -> wheel(PressureWheel, b / 127f)
                first < 0 -> first = b
                else -> { message(status shr 4, first, b); first = -1 }
            }
        }
    }

    private fun message(kind: Int, a: Int, b: Int) {
        when {
            kind == 0x9 && b > 0 -> { if (down[a] || held[a]) off(a); down[a] = true; held[a] = false; on(a, b) }
            kind == 0x9 || kind == 0x8 -> if (down[a]) { down[a] = false; if (pedal) held[a] = true else off(a) }
            kind == 0xB && a == 64 -> { pedal = b >= 64; if (!pedal) release() }
            kind == 0xB && a >= 120 -> reset()
            kind == 0xB && isWheel(a) -> wheel(a, b / 127f)
            kind == 0xE -> wheel(BendWheel, bendOf(a, b))
        }
    }

    private fun release() { for (p in held.indices) if (held[p]) { held[p] = false; off(p) } }
    /** Lets go of everything, for when the keyboard is unplugged with a key down. */
    fun reset() { wheel(BendWheel, 0f); pedal = false; release(); for (p in down.indices) if (down[p]) { down[p] = false; off(p) } }
}
