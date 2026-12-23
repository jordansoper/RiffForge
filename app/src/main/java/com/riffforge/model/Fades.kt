package com.riffforge.model

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/*
 * An audio region can fade in and out. A crossfade is nothing more than two regions that overlap, one
 * fading out while the other fades in. The parts they overlap with come from the files, which hold more
 * than the regions show.
 */

/** Over [length] beats. A [curve] of 0 is a straight line; up to 1 most of the change is at the quiet end, down to -1 at the loud end. */
@Serializable data class Fade(val length: Double, val curve: Float = 0f) {
    val power get() = 2f.pow(-2 * curve)
    /** The level when [x] of the way from silence, 0 to 1. */
    fun level(x: Float) = x.coerceIn(0f, 1f).pow(power)
}

/** Keeps the loudness even when two different sounds are crossfaded. */
const val EvenPower = 0.5f

private const val Eps = 1e-6
/** Regions this close, in beats, count as touching. */
private const val Touch = 0.05

/** The fades as they are heard: together no longer than the region, however short that has become. */
val Region.heardFades: Pair<Fade?, Fade?> get() {
    if (!isAudio) return null to null
    val a = fadeIn?.let { it.copy(length = min(it.length, length)) }?.takeIf { it.length > Eps }
    val b = fadeOut?.let { it.copy(length = min(it.length, length - (a?.length ?: 0.0))) }?.takeIf { it.length > Eps }
    return a to b
}

/** Both fades of a region for the engine, in seconds from the start of one of its pieces: when each begins, how long it is, and its power. */
internal fun Region.encodeFades(tempo: TempoMap, piece: Piece): List<Number> {
    val (a, b) = heardFades
    val zero = tempo.seconds(piece.start)
    fun part(f: Fade?, from: Double) = if (f == null) listOf<Number>(0, 0, 1) else tempo.seconds(from).let { listOf<Number>(it - zero, tempo.seconds(from + f.length) - it, f.power) }
    return part(a, start) + part(b, end - (b?.length ?: 0.0))
}

/** The audio region that this one touches or runs into. */
fun Project.crossfadable(id: Long): Region? {
    val regions = tracks.find { t -> t.regions.any { it.id == id } }?.regions ?: return null
    val r = regions.first { it.id == id }
    if (!r.isAudio) return null
    return regions.filter { it.isAudio && it.start > r.start + Eps && it.end > r.end + Eps && it.start <= r.end + Touch }.minByOrNull { it.start }
}

/**
 * Crossfades a region with the next one over [length] beats, around the middle of where they meet. Each is drawn out
 * over the other, as far as its file goes; [seconds] gives the length of a file. A length of 0 puts them edge to edge.
 */
fun Project.crossfade(id: Long, length: Double, curve: Float = EvenPower, seconds: (String) -> Double?): Project {
    val a = regionOf(id) ?: return this; val b = crossfadable(id) ?: return this
    val last = a.clip?.let { c -> seconds(c.file)?.let { s -> c.flex?.let { a.start + it.beat(s) } ?: tempo.beat(tempo.seconds(a.start) + s - c.offset) } } ?: a.end
    val first = b.clip?.let { c -> c.flex?.let { b.start + it.beat(0.0) } ?: tempo.beat(max(0.0, tempo.seconds(b.start) - c.offset)) } ?: b.start
    // Each keeps some of itself outside the crossfade.
    val high = min(max(last, a.end), b.end - MinNoteLength); val low = max(max(0.0, min(first, b.start)), a.start + MinNoteLength)
    if (high < low) return this
    val long = length.coerceIn(0.0, high - low)
    val from = ((a.end + b.start) / 2 - long / 2).coerceIn(low, high - long); val to = from + long
    val fade = Fade(long, curve).takeIf { long > Eps }
    return updateRegion(a.id) { it.copy(length = to - it.start, fadeOut = fade) }.updateRegion(b.id) { r ->
        val moved = when {
            abs(from - r.start) < Eps -> r
            from > r.start -> r.within(tempo, from, Double.POSITIVE_INFINITY) { r.id } ?: r
            else -> r.copy(start = from, length = r.end - from, clip = r.clip?.from(tempo, r.start, from))
        }
        moved.copy(fadeIn = fade)
    }
}
