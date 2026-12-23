package com.riffforge.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private fun wheelText(number: Int, v: Float, range: Int) = when (number) {
    BendWheel -> "%+.1f".format(v * range).let { if (abs(v) < 0.005f) "0" else it }
    else -> "${(v * 127).roundToInt()}"
}

// --- On the Play page ------------------------------------------------------------------------------------------

/** On by default where there is room for them beside the keys. */
@Composable
fun wheelsShown(vm: DawViewModel) = vm.showWheels ?: with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width >= 600.dp.toPx() }

@Composable
fun WheelButtons(vm: DawViewModel, track: Track) {
    val on = wheelsShown(vm)
    TextToggle("Wheels", "Pitch and mod wheels", on, { vm.showWheels = !on }, height = 36.dp)
    if (on) BendRangeChoice(vm, track)
}

/** Other devices have a bend range of their own. */
@Composable
fun BendRangeChoice(vm: DawViewModel, track: Track) {
    if (track.instrument.hasAudio) Choice("Pitch bend range", "Bend ±${track.bendRange}", listOf(1, 2, 3, 5, 7, 12, 24).map { "±$it semitone${if (it == 1) "" else "s"}" to it }) { r -> vm.setTrack(null, track.id) { it.copy(bendRange = r) } }
}

/** [content] with the wheels to the left of it, if they are on. */
@Composable
fun BesideWheels(vm: DawViewModel, track: Track, content: @Composable () -> Unit) = Row(Modifier.fillMaxSize()) {
    if (wheelsShown(vm)) key(track.id) {
        WheelStrip(vm, track, BendWheel, "Bend")
        WheelStrip(vm, track, ModWheel, "Mod")
    }
    Box(Modifier.weight(1f).fillMaxHeight()) { content() }
}

/** Pitch bend starts from wherever it is touched and springs back. The mod wheel goes to the finger and stays. */
@Composable
private fun WheelStrip(vm: DawViewModel, track: Track, number: Int, name: String) {
    val m = rememberTextMeasurer(16)
    val style = MaterialTheme.typography.labelSmall
    val now by rememberUpdatedState(track)
    val springs = number == BendWheel
    val value = vm.wheels[track.id to number] ?: 0f
    Canvas(
        Modifier.width(44.dp).fillMaxHeight().background(Studio.Panel).semantics {
            contentDescription = wheelName(number)
            progressBarRangeInfo = ProgressBarRangeInfo(value, wheelLowest(number)..1f)
            setProgress { vm.turnWheel(now, number, it.coerceIn(wheelLowest(number), 1f)); true }
        }.pointerInput(number) {
            awaitEachGesture {
                val down = awaitFirstDown(); down.consume()
                val travel = size.height - 60.dp.toPx()
                val set = { y: Float -> vm.turnWheel(now, number, if (springs) ((down.position.y - y) / (travel / 2)).coerceIn(-1f, 1f) else (1 - (y - 20.dp.toPx()) / travel).coerceIn(0f, 1f)) }
                try {
                    if (!springs) set(down.position.y)
                    drag(down.id) { it.consume(); set(it.position.y) }
                } finally { if (springs) vm.turnWheel(now, number, 0f) }
            }
        },
    ) {
        val top = 20.dp.toPx(); val travel = size.height - 60.dp.toPx(); val x = 9.dp.toPx(); val w = size.width - 2 * x
        val color = Studio.track(track.slot)
        val y = if (springs) top + travel / 2 * (1 - value) else top + travel * (1 - value)
        val from = if (springs) top + travel / 2 else top + travel
        drawRoundRect(Color(0xFF151517), Offset(x, top - 10.dp.toPx()), Size(w, travel + 20.dp.toPx()), CornerRadius(8.dp.toPx()))
        drawRect(color.copy(alpha = 0.55f), Offset(x, min(y, from)), Size(w, abs(y - from)))
        if (springs) drawLine(Studio.Dim, Offset(x, from), Offset(x + w, from), 1.dp.toPx())
        drawRoundRect(Color(0xFFD8D8DC), Offset(x, y - 7.dp.toPx()), Size(w, 14.dp.toPx()), CornerRadius(4.dp.toPx()))
        label(m, wheelText(number, value, track.bendRange), Offset(0f, size.height - 30.dp.toPx()), size.width, style, Studio.Text, centered = true)
        label(m, name, Offset(0f, size.height - 16.dp.toPx()), size.width, style, Studio.Dim, centered = true)
    }
}

// --- Under the piano roll ----------------------------------------------------------------------------------------

/** Chooses what the lane under the notes shows. */
@Composable
fun LaneChoice(vm: DawViewModel, track: Track) {
    var open by remember { mutableStateOf(false) }
    val used = vm.region?.wheels.orEmpty().map { it.number }
    val shown = vm.wheelLane?.let(::wheelName) ?: "Velocity"
    Box {
        TextToggle("$shown ▾".removePrefix("Pitch ").replaceFirstChar { it.uppercase() }, "Lane: $shown", vm.wheelLane != null, { open = true }, Modifier.fillMaxWidth(), height = 26.dp, padding = 2.dp)
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem({ Text("Velocity") }, { open = false; vm.wheelLane = null })
            val more = if (track.instrument.hasAudio) emptyList() else listOf(2, 71, 74, 72, 73)
            (PlayedWheels + more + used).distinct().forEach { n -> DropdownMenuItem({ Text(wheelName(n) + if (n in used) "  •" else "") }, { open = false; vm.wheelLane = n }) }
            if (vm.wheelLane in used) {
                HorizontalDivider()
                DropdownMenuItem({ Text("Clear ${wheelName(vm.wheelLane!!).lowercase()}", color = Studio.Record) }, { open = false; vm.setWheel(vm.wheelLane!!, emptyList()) })
            }
        }
    }
}

/** Draw across it to write a curve. Tap to add a point, drag one to move it, tap one to remove it. */
@Composable
fun WheelLane(vm: DawViewModel, track: Track, number: Int, view: TimeViewport, modifier: Modifier = Modifier) {
    val m = rememberTextMeasurer(16)
    val style = MaterialTheme.typography.labelSmall
    val low = wheelLowest(number)
    var shown by remember { mutableStateOf<AutomationPoint?>(null) }
    Canvas(
        modifier.fillMaxWidth().background(Color(0xFF1E1E20)).clipToBounds()
            .semantics { contentDescription = "${wheelName(number)} lane. Draw a curve, or tap to add a point." }
            .pointerInput(track.id, number) {
                val pad = 6.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(); down.consume()
                    val r = vm.region ?: return@awaitEachGesture
                    val points = r.wheels.of(number)
                    fun y(v: Float) = pad + (1 - (v - low) / (1 - low)) * (size.height - 2 * pad)
                    fun value(y: Float) = (low + (1 - low) * (1 - (y - pad) / (size.height - 2 * pad))).coerceIn(low, 1f).let { if (low < 0 && abs(it) < 0.06f) 0f else it }
                    fun beat(x: Float) = (view.beat(x) - r.start).coerceIn(0.0, r.length)
                    val far = { p: AutomationPoint -> (Offset(view.x(r.start + p.beat), y(p.value)) - down.position).getDistance() }
                    val hit = points.minByOrNull(far)?.takeIf { far(it) < 18.dp.toPx() }
                    val key = "wheel${down.uptimeMillis}"
                    val erase = vm.tool == Tool.Erase
                    val others = if (hit == null) points else points - hit
                    val drawn = mutableListOf(AutomationPoint(beat(down.position.x), value(down.position.y)))
                    var from = drawn[0].beat; var to = from; var moved = false
                    drag(down.id) { c ->
                        c.consume()
                        if (!moved && (c.position - down.position).getDistance() < viewConfiguration.touchSlop) return@drag
                        moved = true
                        val at = beat(c.position.x); val v = value(c.position.y)
                        shown = AutomationPoint(r.start + at, v)
                        if (erase) { from = min(from, at); to = max(to, at); vm.setWheel(number, points.filter { it.beat < from || it.beat > to }, key) }
                        else if (hit != null) vm.setWheel(number, (others + AutomationPoint(at, v)).sortedBy { it.beat }, key)
                        else {
                            // Whichever way the finger goes, the last pass over a moment counts.
                            val a = min(drawn.last().beat, at); val b = max(drawn.last().beat, at)
                            val last = drawn.last()
                            drawn.removeAll { it !== last && it.beat in a..b }
                            drawn += AutomationPoint(at, v)
                            val line = drawn.sortedBy { it.beat }
                            from = min(from, at); to = max(to, at)
                            if (to - from > 1e-3) vm.setWheel(number, points.overwritten(from, to, line.thinned(0.01f), wheelRest(number) ?: v), key)
                        }
                    }
                    shown = null
                    if (moved) return@awaitEachGesture
                    if (hit != null) vm.setWheel(number, others)
                    else if (!erase) {
                        val at = snap(r.start + drawn[0].beat, vm.snap.beats).minus(r.start).coerceIn(0.0, r.length)
                        vm.setWheel(number, (points.filter { abs(it.beat - at) > 1e-6 } + drawn[0].copy(beat = at)).sortedBy { it.beat })
                    }
                }
            },
    ) {
        timeGrid(view, vm.project.bars, 0.0)
        val r = vm.region ?: return@Canvas
        val pad = 6.dp.toPx()
        fun y(v: Float) = pad + (1 - (v - low) / (1 - low)) * (size.height - 2 * pad)
        if (low < 0) drawLine(Studio.Line, Offset(0f, y(0f)), Offset(size.width, y(0f)), 1.dp.toPx())
        val left = view.x(r.start); val right = view.x(r.end)
        val points = r.wheels.of(number); val color = Studio.track(track.slot)
        if (points.isEmpty()) {
            wheelRest(number)?.let { v -> drawLine(color.copy(alpha = 0.6f), Offset(left, y(v)), Offset(right, y(v)), 1.5.dp.toPx()) }
            if (right > 0 && left < size.width) label(m, "Draw here", Offset(max(left, 0f) + 8.dp.toPx(), pad), 80.dp.toPx(), style, Studio.Dim)
            return@Canvas
        }
        val path = Path().apply {
            moveTo(left, y(points[0].value))
            points.forEach { lineTo(view.x(r.start + it.beat), y(it.value)) }
            lineTo(max(right, view.x(r.start + points.last().beat)), y(points.last().value))
        }
        drawPath(path, color, style = Stroke(2.dp.toPx()))
        points.forEach { drawCircle(Color.White, 3.dp.toPx(), Offset(view.x(r.start + it.beat), y(it.value))) }
        shown?.let {
            val at = Offset((view.x(it.beat) + 12.dp.toPx()).coerceAtMost(size.width - 40.dp.toPx()), (y(it.value) - 8.dp.toPx()).coerceIn(0f, size.height - 16.dp.toPx()))
            drawRect(Color(0xCC000000), at - Offset(4f, 0f), Size(40.dp.toPx(), 16.dp.toPx()))
            label(m, wheelText(number, it.value, track.bendRange), at, 40.dp.toPx(), style, Color.White)
        }
    }
}
