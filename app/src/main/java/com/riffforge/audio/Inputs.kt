package com.riffforge.audio

import com.riffforge.model.AudioInput

/** What the device has to record from. [plugged] is false for the microphones of a phone, which are opened as one unless both are asked for. */
class Inputs(val count: Int, val plugged: Boolean) {
    /** How many to open for these. */
    fun toOpen(wanted: Collection<AudioInput>) = if (plugged) count else (wanted.maxOfOrNull { it.last + 1 } ?: 1).coerceIn(1, count)
    /** Everything a track could be recorded from. */
    val choices get() = List(count) { AudioInput(it) } + (0 until count - 1 step 2).map { AudioInput(it, true) }
}
