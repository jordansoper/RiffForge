package com.riffforge.storage

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin

/** Changes the sample rate of one channel, a block at a time, with a windowed-sinc filter. */
class Resampler(from: Int, to: Int) {
    private val step = from.toDouble() / to
    private val cutoff = min(1.0, to.toDouble() / from) * 0.95
    private val half = ceil(24 / cutoff).toInt()
    /** Half of the symmetrical filter, finely sampled so that reading between entries is accurate. */
    private val table = FloatArray(half * Fine + 2) { i ->
        val x = i.toDouble() / Fine
        val window = if (x >= half) 0.0 else 0.42 + 0.5 * cos(PI * x / half) + 0.08 * cos(2 * PI * x / half)
        (window * if (i == 0) cutoff else sin(PI * x * cutoff) / (PI * x)).toFloat()
    }
    private var input = FloatArray(half)  // starts with silence, so the first output lines up with the first input
    private var at = half.toDouble()      // position of the next output, in [input]

    fun process(x: FloatArray, count: Int): FloatArray {
        input = input.copyOf(input.size + count).also { x.copyInto(it, input.size, 0, count) }
        val out = FloatArray(((input.size - half - at) / step).toInt().coerceAtLeast(0) + 2)
        var n = 0
        while (at + half < input.size) {
            val center = floor(at).toInt(); val frac = at - center
            var sum = 0f
            for (k in center - half + 1..center + half) {
                val d = abs(k - center - frac) * Fine
                val i = d.toInt(); val f = (d - i).toFloat()
                sum += input[k] * (table[i] + f * (table[i + 1] - table[i]))
            }
            out[n++] = sum
            at += step
        }
        val drop = (floor(at).toInt() - half).coerceIn(0, input.size)
        input = input.copyOfRange(drop, input.size)
        at -= drop
        return out.copyOf(n)
    }

    /** The end of the sound, still inside the filter. */
    fun finish(): FloatArray = process(FloatArray(half), half)

    private companion object { const val Fine = 512 }
}
