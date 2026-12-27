package com.riffforge.model

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/*
 * Curves that are played rather than drawn: the wheels of a keyboard, which belong to the region they were played
 * in, and faders and knobs moved while the song runs, which belong to the channel. Both are straight lines between
 * points, held at both ends. Two points on one beat are a jump.
 */

private const val Eps = 1e-6

/** What a wheel is called here: its MIDI controller number, or one of these. */
const val BendWheel = 128
const val PressureWheel = 129
const val ModWheel = 1
const val ExpressionPedal = 11

/** The widest a pitch wheel can be set to reach, in semitones. */
const val MaxBendRange = 24

/** The wheels the built-in instruments answer to, in the order of Lane in cpp/core/Arrangement.h. */
val PlayedWheels = listOf(BendWheel, ModWheel, ExpressionPedal, PressureWheel)

/** Where a wheel is when nothing has moved it. Null if there is no telling. */
fun wheelRest(number: Int): Float? = when (number) { BendWheel, ModWheel, PressureWheel -> 0f; ExpressionPedal -> 1f; else -> null }
fun wheelLowest(number: Int) = if (number == BendWheel) -1f else 0f
fun wheelName(number: Int) = when (number) {
    BendWheel -> "Pitch bend"; ModWheel -> "Mod wheel"; ExpressionPedal -> "Expression"; PressureWheel -> "Aftertouch"
    2 -> "Breath"; 4 -> "Foot pedal"; 5 -> "Glide time"; 71 -> "Resonance"; 72 -> "Release"; 73 -> "Attack"; 74 -> "Cutoff"
    else -> "CC $number"
}

/** Controllers that mean something else: bank, data entry, volume and pan, pedals that hold notes, and channel modes. */
fun isWheel(number: Int) = number !in setOf(0, 6, 7, 10, 32, 38, 64, 66, 67, 69) && number !in 96..101 && number < 120 || number == BendWheel || number == PressureWheel

/** Moves of one wheel, in beats of the region that has them. Pitch bend goes from -1 to 1, the others from 0 to 1. */
@kotlinx.serialization.Serializable
data class Wheel(val number: Int, val points: List<AutomationPoint>)

fun List<Wheel>.of(number: Int) = find { it.number == number }?.points.orEmpty()
fun List<Wheel>.with(number: Int, points: List<AutomationPoint>) = filter { it.number != number } + if (points.isEmpty()) emptyList() else listOf(Wheel(number, points))
private fun List<Wheel>.numbers() = map { it.number }

// --- One curve ----------------------------------------------------------------------------------------------

/** As a curve arrives at [beat], where it may jump. */
private fun List<AutomationPoint>.before(beat: Double) = valueAt(beat - Eps)

/** The part from [from] to [to], counted from [from]. */
fun List<AutomationPoint>.cut(from: Double, to: Double): List<AutomationPoint> {
    if (isEmpty()) return this
    val inside = filter { it.beat > from + Eps && it.beat < to - Eps }.map { it.copy(beat = it.beat - from) }
    val start = AutomationPoint(0.0, valueAt(from + Eps))
    return listOf(start) + inside + if (any { it.beat > to - Eps }) listOf(AutomationPoint(to - from, before(to))) else emptyList()
}

/**
 * With [new] from [from] to [to] and everything else as it was; [rest] is what a curve without points amounts to.
 * With [stay], a curve that had no points keeps the last value from there on.
 */
fun List<AutomationPoint>.overwritten(from: Double, to: Double, new: List<AutomationPoint>, rest: Float, stay: Boolean = false): List<AutomationPoint> {
    if (new.isEmpty()) return this
    val old = ifEmpty { listOf(AutomationPoint(0.0, rest)) }
    val after = filter { it.beat > to + Eps }
    val head = if (from > Eps) listOf(AutomationPoint(from, old.before(from))) else emptyList()
    val tail = if (stay && isEmpty()) emptyList() else listOf(AutomationPoint(to, old.valueAt(to + Eps)))
    val whole = listOf(AutomationPoint(from, new.first().value)) + new + AutomationPoint(to, new.last().value)
    return (filter { it.beat < from - Eps } + head + whole + tail + after).tidied()
}

/** Without points that change nothing: repeated ones, and those in the middle of a level or a jump. */
internal fun List<AutomationPoint>.tidied(): List<AutomationPoint> {
    val out = ArrayList<AutomationPoint>()
    forEach { p ->
        while (out.isNotEmpty()) {
            val b = out.last(); val a = out.getOrNull(out.size - 2)
            val same = abs(b.beat - p.beat) < Eps && b.value == p.value
            val level = a != null && a.value == b.value && b.value == p.value
            val jump = a != null && abs(a.beat - b.beat) < Eps && abs(b.beat - p.beat) < Eps
            if (same || level || jump) out.removeAt(out.lastIndex) else break
        }
        out += p
    }
    // A level at the end needs only where it begins.
    if (out.size > 1 && out.last().value == out[out.size - 2].value) out.removeAt(out.lastIndex)
    return out
}

/** Leaves out points that a straight line between others comes within [error] of, as measured by [scale]. */
fun List<AutomationPoint>.thinned(error: Float = 0.004f, scale: (Float) -> Float = { it }): List<AutomationPoint> {
    if (size < 3) return this
    val keep = BooleanArray(size); keep[0] = true; keep[lastIndex] = true
    val values = FloatArray(size) { scale(this[it].value) }
    val todo = ArrayDeque(listOf(0 to lastIndex))
    while (todo.isNotEmpty()) {
        val (a, b) = todo.removeLast()
        val length = this[b].beat - this[a].beat
        var worst = error; var at = -1
        for (i in a + 1 until b) {
            val line = if (length < Eps) values[a] else values[a] + (values[b] - values[a]) * ((this[i].beat - this[a].beat) / length).toFloat()
            val off = abs(values[i] - line)
            if (off > worst) { worst = off; at = i }
        }
        if (at > 0) { keep[at] = true; todo.add(a to at); todo.add(at to b) }
    }
    return filterIndexed { i, _ -> keep[i] }.tidied()
}

/** Longer than this between two moves, in beats, and the control was standing still. */
private const val Still = 0.06

/** Adds a move to a curve being played. What stood still goes on standing until just before it. */
fun MutableList<AutomationPoint>.move(beat: Double, value: Float) {
    val last = lastOrNull()
    if (last != null && beat < last.beat + Eps) { this[lastIndex] = last.copy(value = value); return }
    if (last != null && last.value != value && beat - last.beat > Still) add(AutomationPoint(beat - Still / 4, last.value))
    add(AutomationPoint(beat, value))
}

// --- Wheels of regions and takes ------------------------------------------------------------------------------

@JvmName("cutWheels")
internal fun List<Wheel>.cut(from: Double, to: Double): List<Wheel> = if (isEmpty()) this else mapNotNull { w ->
    w.points.cut(from, to).takeIf { p -> p.isNotEmpty() && p.any { it.value != wheelRest(w.number) } }?.let { w.copy(points = it) }
}

/** Parts one after another, each a start, an end and wheels in beats from that start. Between them everything is at rest. */
internal fun strung(parts: List<Triple<Double, Double, List<Wheel>>>): List<Wheel> =
    parts.flatMap { it.third.numbers() }.distinct().map { n ->
        val rest = wheelRest(n)
        val points = ArrayList<AutomationPoint>()
        parts.forEach { (from, to, wheels) ->
            val own = wheels.of(n)
            if (own.isNotEmpty()) {
                if (rest != null && (points.isNotEmpty() || from > Eps)) points += AutomationPoint(from, points.lastOrNull()?.value ?: rest)
                points += own.cut(0.0, to - from).map { it.copy(beat = it.beat + from) }
                points += AutomationPoint(to, points.last().value)
            } else if (rest != null && points.isNotEmpty()) points += listOf(AutomationPoint(from, points.last().value), AutomationPoint(from, rest))
        }
        Wheel(n, points.tidied())
    }

/** How long a wheel stays where it is after its region, for notes that are still dying away. */
private const val Linger = 1.0

/** What a track's wheels do over the whole song, for [number]s that any of its regions has. */
fun Track.wheelsOfSong(): List<Wheel> {
    val numbers = sounding.flatMap { it.wheels.numbers() }.distinct()
    if (numbers.isEmpty()) return emptyList()
    val sorted = sounding.sortedBy { it.start }
    return numbers.map { n ->
        val rest = wheelRest(n)
        val points = ArrayList<AutomationPoint>()
        // Of regions that overlap, the last to start has the wheel.
        val moving = sorted.filter { it.wheels.of(n).isNotEmpty() }
        moving.forEachIndexed { i, r ->
            val next = moving.getOrNull(i + 1)?.start ?: Double.MAX_VALUE
            val end = min(r.end, next)
            if (end - r.start < Eps) return@forEachIndexed
            if (rest != null) points += AutomationPoint(r.start, points.lastOrNull()?.value ?: rest)
            points += r.wheels.of(n).cut(0.0, end - r.start).map { it.copy(beat = it.beat + r.start) }
            if (rest != null && end < next - Eps) {
                // Sooner if something else begins, which knows nothing of it.
                val back = min(end + Linger, sorted.firstOrNull { it.start >= end - Eps }?.start ?: Double.MAX_VALUE).coerceAtLeast(end)
                points += listOf(AutomationPoint(back, points.last().value), AutomationPoint(back, rest))
            }
        }
        Wheel(n, points)
    }
}

/** Puts moves of a wheel, in song time from [from] to [to], into the regions they happened over. Where there is no region at all, one is made. */
fun Project.writeWheel(trackId: Long, number: Int, points: List<AutomationPoint>, from: Double, to: Double): Project {
    val t = track(trackId) ?: return this
    if (points.isEmpty() || to - from < Eps) return this
    val under = t.regions.filter { it.start < to - Eps && it.end > from + Eps }
    if (under.isEmpty()) {
        if (points.all { it.value == wheelRest(number) }) return this
        val start = bars.down(from)
        return addRegion(trackId, start, bars.up(to) - start).writeWheel(trackId, number, points, from, to)
    }
    val ids = under.map { it.id }.toSet()
    return updateTrack(trackId) { x -> x.copy(regions = x.regions.map { r ->
        if (r.id !in ids) r else {
            val a = max(from, r.start); val b = min(to, r.end)
            r.copy(wheels = r.wheels.written(number, a - r.start, b - r.start, points.cut(a, b)))
        }
    }) }
}

/** With moves counted from [from] written over what there was. */
internal fun List<Wheel>.written(number: Int, from: Double, to: Double, new: List<AutomationPoint>): List<Wheel> {
    val rest = wheelRest(number) ?: of(number).firstOrNull()?.value ?: new.firstOrNull()?.value ?: 0f
    val all = of(number).overwritten(from, to, new.map { it.copy(beat = it.beat + from) }, rest)
    return with(number, if (all.all { it.value == wheelRest(number) }) emptyList() else all)
}

fun Project.setWheel(regionId: Long, number: Int, points: List<AutomationPoint>) = updateRegion(regionId) { it.copy(wheels = it.wheels.with(number, points)) }

// --- Faders and knobs --------------------------------------------------------------------------------------------

/** What a channel does about automation of its controls. Names are saved in projects. */
enum class AutoMode(val label: String, val about: String) {
    Off("Off", "Ignores the automation there is"),
    Read("Read", "Follows its automation"),
    Touch("Touch", "Records a control for as long as you hold it"),
    Latch("Latch", "Records a control from when you touch it until playback stops");
    val writes get() = this == Touch || this == Latch
}

/** The automation that is followed. */
val Track.heardAutomation get() = if (autoMode == AutoMode.Off) emptyList() else automation
fun Track.heardAutomationOf(target: Pair<EffectType?, Int>) = if (autoMode == AutoMode.Off) null else automationOf(target)

/** A channel with one of its knobs or its fader set. The master's fader belongs to the project. */
fun Project.withControl(trackId: Long, target: Pair<EffectType?, Int>, value: Float): Project = when {
    target.first != null -> updateTrack(trackId) { t -> t.copy(effects = t.effects.map { if (it.type == target.first) it.copy(values = it.values + (target.second to value)) else it }) }
    synthParam(target) != null -> updateTrack(trackId) { it.copy(synth = it.synth + (synthParam(target)!! to value)) }
    target.second == PanParam -> updateTrack(trackId) { it.copy(pan = value) }
    trackId == MasterId -> copy(masterGain = value)
    else -> updateTrack(trackId) { it.copy(gain = value) }
}
