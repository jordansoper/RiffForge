package com.riffforge.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.max

private enum class Pinch { Undecided, Across, Upright }

/**
 * Two fingers anywhere on the track list: spreading them sideways zooms the time axis, up and down makes the
 * tracks taller. Whichever comes first is kept to until they lift. It sees touches before what is under them
 * does, and consumes them, so that whatever one finger had begun there must stop.
 * [left] is where the time axis starts. [scrollTo] is asked to keep the same track under the fingers.
 */
fun Modifier.pinchTracks(vm: DawViewModel, view: TimeViewport, left: Dp, scrolled: () -> Int, scrollTo: (Float) -> Unit) = pointerInput(view, left) {
    awaitPointerEventScope {
        var fingers: Pair<PointerId, PointerId>? = null
        var on = false
        var way = Pinch.Undecided
        var spread = Offset.Zero   // when the fingers came down, then as of the last event
        var middle = Offset.Zero
        var line = 0f              // what is held between the fingers, counted in tracks from the top
        val least = 32.dp.toPx()   // fingers closer than this along an axis would make it jump
        while (true) {
            val e = awaitPointerEvent(PointerEventPass.Initial)
            val pressed = e.changes.filter { it.pressed }
            if (!on && pressed.size < 2) continue
            on = true
            e.changes.forEach { it.consume() }
            if (pressed.size < 2) {
                fingers = null
                if (pressed.isEmpty()) { if (way == Pinch.Upright) vm.keepTrackHeight(); on = false; way = Pinch.Undecided }
                continue
            }
            val (a, b) = pressed
            val nowSpread = (a.position - b.position).let { Offset(abs(it.x), abs(it.y)) }
            val nowMiddle = (a.position + b.position) / 2f
            fun hold() { line = ((scrolled() + nowMiddle.y) / vm.lineHeight.toPx()).coerceAtMost(vm.lines.size.toFloat()) }
            if (fingers != a.id to b.id) { fingers = a.id to b.id; spread = nowSpread; middle = nowMiddle; hold(); continue }
            if (way == Pinch.Undecided) {
                val by = nowSpread - spread
                if (max(abs(by.x), abs(by.y)) > viewConfiguration.touchSlop) { way = if (abs(by.x) >= abs(by.y)) Pinch.Across else Pinch.Upright; spread = nowSpread; hold() }
            }
            if (way != Pinch.Upright) view.pan(nowMiddle.x - middle.x)
            when (way) {
                Pinch.Across -> view.zoom(max(nowSpread.x, least) / max(spread.x, least), max(0f, nowMiddle.x - left.toPx()))
                Pinch.Upright -> {
                    vm.resizeTracks(vm.lineHeight * (max(nowSpread.y, least) / max(spread.y, least)))
                    scrollTo(line * vm.lineHeight.toPx() - nowMiddle.y)
                }
                // One finger may be drawing boxes, so two also scroll.
                Pinch.Undecided -> scrollTo(line * vm.lineHeight.toPx() - nowMiddle.y)
            }
            if (way != Pinch.Undecided) spread = nowSpread
            middle = nowMiddle
        }
    }
}
