package com.riffforge.model

import kotlin.math.*

/** How loud a sound is at each of the 120 pitches of the engine's spectrum, over the time it was listened to. */
class SpectrumMean {
    private val sum = DoubleArray(Pitches)
    var count = 0; private set
    fun add(db: FloatArray) { if (db.any { it > -80 }) { for (i in sum.indices) sum[i] += 10.0.pow(db[i] / 10.0); count++ } }
    /** In dB. */
    fun mean(): List<Double> = sum.map { 10 * log10(it / max(1, count) + 1e-12) }
    companion object {
        const val Pitches = 120
        /** The middle of step [i], from 20 Hz to 20 kHz. */
        fun hz(i: Int) = 20 * 1000.0.pow((i + 0.5) / Pitches)
    }
}

const val MatchBands = 14
private const val MatchQ = 2.1f
fun matchHz(band: Int) = 40 * 400.0.pow(band / (MatchBands - 1.0))

/** What bells at [db] do at [hz]. Mirrors the match EQ in cpp/core/Fx.cpp. */
fun matchCurve(hz: Double, db: List<Float>) = db.indices.sumOf { bellDb(hz / matchHz(it), db[it], MatchQ) }

/** The gain in dB of the engine's bell at a frequency ratio. */
internal fun bellDb(r: Double, db: Float, q: Float): Double {
    val a = 10.0.pow(db / 40.0); val re = 1 - r * r
    return 10 * log10((re * re + (a * r / q).pow(2)) / (re * re + (r / (a * q)).pow(2)))
}

/** The bands that bring the balance of [mine] to that of [goal], however loud either is. Both as from [SpectrumMean.mean]. */
fun matchGains(mine: List<Double>, goal: List<Double>, most: Float = 15f): List<Float> {
    // Where either is silent there is nothing to go by, and beyond the outermost bands nothing to be done.
    val floorMine = mine.max() - 70; val floorGoal = goal.max() - 70
    val weight = mine.indices.map { if (mine[it] > floorMine && goal[it] > floorGoal && SpectrumMean.hz(it) in 35.0..18_000.0) 1.0 else 0.0 }
    if (weight.sum() < 10) return List(MatchBands) { 0f }
    val gap = goal.indices.map { goal[it] - mine[it] }
    // Peaks of single notes are no part of the balance: averaged over about two thirds of an octave, about a straight
    // line, as a slope would otherwise be flattened at both ends.
    val total = weight.sum(); val mid = weight.indices.sumOf { weight[it] * it } / total; val rest = gap.indices.sumOf { weight[it] * gap[it] } / total
    val slope = gap.indices.sumOf { weight[it] * (it - mid) * (gap[it] - rest) } / gap.indices.sumOf { weight[it] * (it - mid).pow(2) }
    val line = { i: Int -> rest + slope * (i - mid) }
    val smooth = gap.indices.map { i ->
        var s = 0.0; var w = 0.0
        for (k in max(0, i - 8)..min(gap.lastIndex, i + 8)) { val v = weight[k] * exp(-((k - i) / 4.0).pow(2)); s += v * (gap[k] - line(k)); w += v }
        line(i) + if (w > 0) s / w else 0.0
    }
    val middle = smooth.indices.sumOf { smooth[it] * weight[it] } / total
    // Least squares, held back a little so that neighbours do not fight, twice over as bells are not quite in proportion.
    val out = DoubleArray(MatchBands)
    repeat(3) {
        val db = out.map { it.toFloat() }
        val left = smooth.indices.map { i -> smooth[i] - middle - matchCurve(SpectrumMean.hz(i), db) }
        val a = Array(MatchBands) { DoubleArray(MatchBands + 1) }
        for (i in smooth.indices) if (weight[i] > 0) {
            val row = DoubleArray(MatchBands) { bellDb(SpectrumMean.hz(i) / matchHz(it), 6f, MatchQ) / 6 }
            for (x in row.indices) { for (y in row.indices) a[x][y] += row[x] * row[y]; a[x][MatchBands] += row[x] * left[i] }
        }
        for (x in 0 until MatchBands) a[x][x] += 0.3
        solve(a).forEachIndexed { i, v -> out[i] = (out[i] + v).coerceIn(-most.toDouble(), most.toDouble()) }
    }
    return out.map { (it * 10).roundToInt() / 10f }
}

/** Gauss, for a system that can be solved in any order. */
private fun solve(a: Array<DoubleArray>): DoubleArray {
    val n = a.size
    for (i in 0 until n) for (r in i + 1 until n) { val f = a[r][i] / a[i][i]; for (c in i..n) a[r][c] -= f * a[i][c] }
    val x = DoubleArray(n)
    for (i in n - 1 downTo 0) x[i] = (a[i][n] - (i + 1 until n).sumOf { a[i][it] * x[it] }) / a[i][i]
    return x
}
