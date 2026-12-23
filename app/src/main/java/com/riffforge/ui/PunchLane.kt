package com.riffforge.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.*
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.riffforge.model.snap
import com.riffforge.ui.theme.Studio
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Which part of the song is recorded. Drag across the lane to choose it, or drag the bar or its ends. */
@Composable
fun PunchLane(vm: DawViewModel, view: TimeViewport, headerWidth: Dp) {
    var menu by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    val m = rememberTextMeasurer(16)
    val style = MaterialTheme.typography.labelMedium
    Row(Modifier.fillMaxWidth().height(28.dp).background(Studio.Panel)) {
        Row(Modifier.width(headerWidth).fillMaxHeight().padding(horizontal = 6.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            Box {
                TextToggle("Punch ▾", "Punch range", false, { menu = true }, height = 24.dp)
                DropdownMenu(menu, { menu = false }) {
                    val p = vm.project; val r = vm.region.takeIf { vm.cell == null }
                    DropdownMenuItem({ Text("Set to the selected region") }, { menu = false; r?.let { vm.setPunch(it.start, it.end) } }, enabled = r != null)
                    DropdownMenuItem({ Text("Set to the cycle") }, { menu = false; vm.setPunch(p.loopStart, p.loopEnd) })
                    DropdownMenuItem({ Text("Turn punch off") }, { menu = false; vm.edit { it.copy(punchOn = false) } })
                }
            }
        }
        val description = vm.project.let { p -> listOf(p.punchStart, p.punchEnd).joinToString(" to ") { b -> p.bars.position(b).let { "bar ${it.bar + 1} beat ${it.beat + 1}" } } }
        Canvas(
            Modifier.weight(1f).fillMaxHeight().clipToBounds().semantics { contentDescription = "Punch lane, $description. Drag to choose what is recorded." }.pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(); down.consume()
                    if (vm.recording) return@awaitEachGesture
                    val from = vm.project.punchStart; val to = vm.project.punchEnd
                    val grid = if (view.pxPerBeat > 60.dp.toPx()) 0.25 else 1.0
                    val near = 18.dp.toPx(); val x = down.position.x
                    val start = abs(view.x(from) - x); val end = abs(view.x(to) - x)
                    val on = { at: Offset -> max(0.0, snap(view.beat(at.x), grid)) }
                    drag(down.id) {
                        it.consume()
                        val at = on(it.position)
                        draft = when {
                            min(start, end) < near && end <= start -> from to max(from + grid, at)
                            min(start, end) < near -> min(to - grid, at) to to
                            x > view.x(from) && x < view.x(to) -> max(0.0, from + snap(view.beat(it.position.x) - view.beat(x), grid)).let { a -> a to a + to - from }
                            else -> on(down.position).let { a -> min(a, at) to max(max(a, at), min(a, at) + grid) }
                        }
                    }
                    draft?.let { (a, b) -> vm.setPunch(a, b) }
                    draft = null
                }
            },
        ) {
            drawRect(Color(0xFF202024))
            timeGrid(view, vm.project.bars, 0.0)
            val x = view.x(draft?.first ?: vm.project.punchStart); val to = view.x(draft?.second ?: vm.project.punchEnd)
            drawRoundRect(Studio.Record.copy(alpha = 0.8f), Offset(x, 3f), Size(max(2f, to - x), size.height - 6f), CornerRadius(4.dp.toPx()))
            label(m, "Record here", Offset(max(x, 0f) + 6.dp.toPx(), 5.dp.toPx()), to - max(x, 0f) - 8.dp.toPx(), style, Color.White)
        }
    }
}
