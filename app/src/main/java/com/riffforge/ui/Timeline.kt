package com.riffforge.ui

import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.dp
import com.riffforge.model.BarMap
import com.riffforge.ui.theme.Studio
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Maps song time to pixels for one view. */
@Stable
class TimeViewport(initialPxPerBeat: Float) {
    var pxPerBeat by mutableFloatStateOf(initialPxPerBeat); private set
    var scroll by mutableDoubleStateOf(0.0)
    /** Scrolling by hand stops playback from dragging the view back until the next play. */
    var follow by mutableStateOf(true)

    fun x(beat: Double) = ((beat - scroll) * pxPerBeat).toFloat()
    fun beat(x: Float) = scroll + x / pxPerBeat

    fun pan(dx: Float) { follow = false; scroll = max(0.0, scroll - dx / pxPerBeat) }

    fun zoom(factor: Float, aroundX: Float) {
        val anchor = beat(aroundX)
        pxPerBeat = (pxPerBeat * factor).coerceIn(8f, 1200f)
        scroll = max(0.0, anchor - aroundX / pxPerBeat)
    }
}

/** Pages the view along with playback. [width] is read lazily because layout sets it later. */
@Composable
fun FollowPlayhead(view: TimeViewport, live: Playhead, width: () -> Float) {
    LaunchedEffect(view, live) {
        snapshotFlow { live.playing }.collect { if (it) view.follow = true }
    }
    LaunchedEffect(view, live) {
        snapshotFlow { live.beat }.collect { b ->
            val w = width()
            if (live.playing && view.follow && w > 0) {
                val x = view.x(b)
                if (x > w * 0.95f || x < 0) view.scroll = max(0.0, b - 0.05 * w / view.pxPerBeat)
            }
        }
    }
}

/** A place that moves with playback. */
interface Playhead { val beat: Double; val playing: Boolean }

/** Bar, beat and subdivision lines, dropping levels that would be too dense to read. */
fun DrawScope.timeGrid(view: TimeViewport, bars: BarMap, snap: Double, top: Float = 0f, bottom: Float = size.height) {
    val room = 7.dp.toPx()
    val edge = view.beat(size.width)
    fun lines(from: Double, to: Double, step: Double, color: Color) {
        if (step * view.pxPerBeat < room) return
        var k = ceil((max(from, view.scroll) - from) / step - 1e-6).toLong()
        while (from + k * step < min(to, edge)) { val x = view.x(from + k++ * step); drawLine(color, Offset(x, top), Offset(x, bottom), 1f) }
    }
    if (snap > 0) lines(0.0, edge, snap, Color(0x12FFFFFF))
    bars.parts.forEachIndexed { i, p ->
        val to = bars.parts.getOrNull(i + 1)?.beat ?: Double.MAX_VALUE
        if (to < view.scroll || p.beat > edge) return@forEachIndexed
        lines(p.beat, to, p.signature.beatLength, Color(0x20FFFFFF))
        var every = 1
        while (every * p.signature.barLength * view.pxPerBeat < room) every *= 2
        lines(p.beat, to, p.signature.barLength * every, Color(0x4DFFFFFF))
    }
}

fun DrawScope.playhead(view: TimeViewport, live: Playhead, recording: Boolean) {
    val x = view.x(live.beat)
    if (x in 0f..size.width) drawLine(if (recording) Studio.Record else Color.White, Offset(x, 0f), Offset(x, size.height), 1.5.dp.toPx())
}
