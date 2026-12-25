package com.riffforge.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntSize
import com.riffforge.model.*

/** What a string sounds: [pitches] from it upwards, more than one for a chord, trilled up by [trill] semitones if that is not 0. */
internal data class Fretted(val pitches: List<Int>, val trill: Int, val finger: PointerId)

/**
 * What fingers on one string come to. Only the highest is heard, as the string is stopped there. With [trill] set
 * (see [Expression.trill]) two fingers trill between them, and one by that many frets.
 */
internal fun fretted(fingers: Map<PointerId, Touch>, trill: Int): Fretted? {
    val (finger, top) = fingers.maxByOrNull { it.value.pitches[0] } ?: return null
    if (trill == 0 || top.pitches.size > 1) return Fretted(top.pitches, 0, finger)
    val high = top.pitches[0]
    val low = fingers.values.map { it.pitches[0] }.filter { it < high }.maxOrNull()
    return if (low != null) Fretted(listOf(low), high - low, finger) else Fretted(top.pitches, trill.coerceIn(0, 127 - high), finger)
}

/** Playing on strings, each of which sounds one note at a time. [sounding] is what they do, by string. */
internal fun Modifier.fretting(vm: DawViewModel, track: Track, sounding: MutableMap<Int, Fretted>, locate: (Offset, IntSize) -> Touch?) = pointerInput(track.id, track.instrument, locate) {
    val fingers = LinkedHashMap<PointerId, Touch>()
    val trills = HashMap<Int, DawViewModel.Trill>()
    fun change(string: Int, to: Fretted?, landed: Boolean) {
        val was = sounding[string]
        if (to?.pitches == was?.pitches && to?.trill == was?.trill) { if (to != null) sounding[string] = to; return }
        val trilled = trills.remove(string)
        trilled?.stop()
        if (trilled == null) was?.pitches?.forEach { p -> if (sounding.none { it.key != string && p in it.value.pitches }) vm.noteOff(track, p) }
        if (to == null) { sounding -= string; return }
        val how = when {
            was == null -> vm.articulation
            was.finger != to.finger && !landed -> Articulation.Legato  // pulled off to the finger below
            vm.articulation != Articulation.Open -> vm.articulation
            was.finger == to.finger && was.trill == 0 -> Articulation.Slide
            else -> Articulation.Legato  // hammered on
        }
        // Only the fretted note's string is certain; the rest of a chord is fingered later.
        if (to.trill > 0) trills[string] = vm.trill(track, to.pitches[0], to.trill, how, string, was != null)
        else to.pitches.forEachIndexed { i, p -> vm.noteOn(track, p, 0.9f, how, string + i, i == 0) }
        sounding[string] = to
    }
    awaitEachGesture {
        try {
            do {
                val e = awaitPointerEvent()
                val before = fingers.keys.toSet()
                e.changes.forEach { c ->
                    val taken = c.isConsumed  // by a right click
                    c.consume()
                    val now = if (c.pressed && !taken) locate(c.position, size) else null
                    if (now == null) fingers -= c.id else fingers[c.id] = now
                }
                val landed = fingers.keys.any { it !in before }
                // Strings that are let go first, so that a finger crossing over never sounds two at once.
                (sounding.keys + fingers.values.map { it.lane }).toSet().map { s -> s to fretted(fingers.filterValues { it.lane == s }, vm.liveTrill(track)) }
                    .sortedBy { it.second != null }.forEach { (s, to) -> change(s, to, landed) }
            } while (e.changes.any { it.pressed })
        } finally {  // also covers leaving the screen mid-note
            fingers.clear()
            sounding.keys.toList().forEach { change(it, null, false) }
        }
    }
}
