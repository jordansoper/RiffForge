package com.riffforge.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.riffforge.audio.AudioController
import com.riffforge.audio.Guests
import com.riffforge.audio.ParamRange
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** How one automatable control is named, shown and scaled. */
internal class Control(val name: String, val norm: (Float) -> Float, val value: (Float) -> Float, val text: (Float) -> String)

internal fun control(target: Pair<EffectType?, Int>, t: Track? = null): Control {
    val (fx, p) = target
    synthParam(target)?.let { s ->
        val range = AudioController.range(s); val section = SynthSections.first { s in it.params }
        return Control("${section.name}: ${s.spec.name}", { toNorm(it, range, s.spec.log) }, { fromNorm(it, range, s.spec.log) }, s.spec::format)
    }
    if (fx == null) return if (p == VolumeParam) Control("Volume", ::gainToFader, ::faderToGain) { "${gainText(it)} dB" }
    else Control("Pan", { (it + 1) / 2 }, { it * 2 - 1 }) { v -> (v * 100).roundToInt().let { if (it == 0) "C" else if (it < 0) "L${-it}" else "R$it" } }
    if (fx.isHosted) return Control("${t?.labelOf(fx) ?: fx.label}: ${t?.paramName(fx, p) ?: fx.params[p].name}", { it.coerceIn(0f, 1f) }, { it }) { "${(it * 100).roundToInt()} %" }
    val spec = fx.params[p]; val range: ParamRange = AudioController.range(fx, p)
    return Control("${fx.label}: ${spec.name}", { toNorm(it, range, spec.log) }, { fromNorm(it, range, spec.log) }, spec::format)
}

/** Where a control sits without automation. */
internal fun Track.resting(target: Pair<EffectType?, Int>, masterGain: Float): Float = when (val fx = target.first) {
    null -> synthParam(target)?.let { synth[it] ?: AudioController.range(it).default } ?: if (target.second == PanParam) pan else if (instrument == Instrument.Master) masterGain else gain
    else -> slotOf(fx).let { e ->
        e?.values?.get(target.second) ?: e?.hosted?.let { h -> Guests.live.value[Guests.Key(id, fx)]?.param(h.knobs.getOrNull(target.second)?.id)?.value?.toFloat() ?: 0f }
            ?: AudioController.range(fx, target.second).default
    }
}

@Composable
fun AutomationTarget(vm: DawViewModel, t: Track, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    val target = vm.automationTarget(t)
    val used = t.automationOf(target) != null
    Row(modifier, Arrangement.spacedBy(4.dp)) {
    AutoModeMenu(vm, t, 28.dp)
    Box(Modifier.weight(1f)) {
        TextToggle(control(target, t).name, "Automate ${t.name}: ${control(target, t).name}", used, { open = true }, Modifier.fillMaxWidth(), active = Studio.track(t), height = 28.dp)
        DropdownMenu(open, { open = false }) {
            if (used) {
                DropdownMenuItem({ Text("Clear this automation", color = Studio.Record) }, { open = false; vm.setAutomation(t, emptyList()) })
                HorizontalDivider()
            }
            val all = listOfNotNull<Pair<EffectType?, Int>>(null to VolumeParam, (null to PanParam).takeIf { t.instrument != Instrument.Master }) +
                SynthSections.flatMap { t.synthParams(it) }.filter { it.spec.automatable }.map { it.target } +
                t.effects.flatMap { e -> e.automatable().map { e.type to it } }
            all.forEach { c -> DropdownMenuItem({ Text(control(c, t).name + if (t.automationOf(c) != null) "  •" else "") }, { open = false; vm.automationTargets[t.id] = c }) }
        }
    }
    }
}

/** Whether a channel follows its automation or writes it. */
@Composable
fun AutoModeMenu(vm: DawViewModel, t: Track, height: Dp, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextToggle(t.autoMode.label, "Automation of ${t.name}: ${t.autoMode.label}", t.autoMode != AutoMode.Read, { open = true }, modifier, height = height,
            active = if (t.autoMode.writes) Studio.Record else Studio.Dim, padding = 6.dp)
        DropdownMenu(open, { open = false }) {
            AutoMode.entries.forEach { m ->
                DropdownMenuItem({ Column { Text(m.label); Text(m.about, style = MaterialTheme.typography.labelSmall, color = Studio.Dim) } }, { open = false; vm.setAutoMode(t, m) })
            }
        }
    }
}

/** Drawn over the lanes: tap to add a point, drag to move one, tap one to remove it. */
@Composable
fun AutomationLanes(vm: DawViewModel, view: TimeViewport) {
    val m = rememberTextMeasurer(32)
    val style = MaterialTheme.typography.labelSmall
    var grabbed by remember { mutableStateOf<Triple<Long, Double, Float>?>(null) }
    Canvas(
        Modifier.fillMaxSize().clipToBounds().semantics { contentDescription = "Automation. Tap to add a point, drag to move it, tap it to remove it." }.pointerInput(Unit) {
            val pad = 8.dp.toPx()
            awaitEachGesture {
                val down = awaitFirstDown()
                val h = vm.lineHeight.toPx(); val row = (down.position.y / h).toInt()
                val t = vm.lines.getOrNull(row)?.track ?: return@awaitEachGesture
                val c = control(vm.automationTarget(t), t)
                fun y(v: Float) = row * h + pad + (1 - c.norm(v)) * (h - 2 * pad)
                fun value(y: Float) = c.value((1 - (y - row * h - pad) / (h - 2 * pad)).coerceIn(0f, 1f))
                val points = t.automationOf(vm.automationTarget(t))?.points.orEmpty()
                val hit = points.minByOrNull { (Offset(view.x(it.beat), y(it.value)) - down.position).getDistance() }
                    ?.takeIf { (Offset(view.x(it.beat), y(it.value)) - down.position).getDistance() < 22.dp.toPx() }
                val others = if (hit == null) points else points - hit
                val key = "auto${down.uptimeMillis}."
                if (hit != null) down.consume()
                var moved = false; var panning = false
                while (true) {
                    val e = awaitPointerEvent()
                    val pressed = e.changes.filter { it.pressed }
                    if (pressed.isEmpty()) break
                    if (e.changes.any { it.isConsumed }) { grabbed = null; return@awaitEachGesture }  // two fingers pinch instead
                    if (panning) {
                        view.pan(e.calculatePan().x)
                        e.changes.forEach { it.consume() }
                        continue
                    }
                    val at = pressed[0].position; val d = at - down.position
                    if (!moved) {
                        if (d.getDistance() < viewConfiguration.touchSlop) continue
                        if (hit == null) {
                            if (abs(d.y) > abs(d.x)) return@awaitEachGesture  // let the track list scroll
                            panning = true
                            continue
                        }
                        moved = true
                    }
                    pressed[0].consume()
                    val beat = max(0.0, snap(view.beat(at.x), 0.25)); val v = value(at.y)
                    grabbed = Triple(t.id, beat, v)
                    vm.setAutomation(t, others.filter { abs(it.beat - beat) > 1e-6 } + AutomationPoint(beat, v), key)
                }
                grabbed = null
                if (moved || panning) return@awaitEachGesture
                vm.selectTrack(t.id)
                if (hit != null) vm.setAutomation(t, others)
                else {
                    val beat = max(0.0, snap(view.beat(down.position.x), 0.25))
                    vm.setAutomation(t, points.filter { abs(it.beat - beat) > 1e-6 } + AutomationPoint(beat, value(down.position.y)))
                }
            }
        },
    ) {
        drawRect(Color(0x99161618))
        val h = vm.lineHeight.toPx(); val pad = 8.dp.toPx()
        vm.lines.forEachIndexed { row, line ->
            val t = line.track ?: return@forEachIndexed
            val target = vm.automationTarget(t); val c = control(target, t); val color = Studio.track(t)
            fun y(v: Float) = row * h + pad + (1 - c.norm(v)) * (h - 2 * pad)
            val points = t.automationOf(target)?.points.orEmpty()
            if (points.isEmpty()) {
                val v = vm.shown(t, target)
                drawLine(color.copy(alpha = 0.7f), Offset(0f, y(v)), Offset(size.width, y(v)), 1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 10f)))
                return@forEachIndexed
            }
            // Sampled rather than joined up, because straight lines in value curve on a dB or Hz scale.
            val line = Path(); val w = size.width; val step = 4.dp.toPx(); var x = 0f
            val stops = points.map { view.x(it.beat) }.filter { it in 0f..size.width }
            val xs = buildList { while (x <= w + step) { add(x); x += step }; addAll(stops) }.sorted()
            xs.forEachIndexed { i, at -> val v = y(points.valueAt(view.beat(at))); if (i == 0) line.moveTo(at, v) else line.lineTo(at, v) }
            drawPath(line, color, style = Stroke(2.dp.toPx()))
            points.forEach { p -> val at = Offset(view.x(p.beat), y(p.value)); drawCircle(Color(0xFF161618), 7.dp.toPx(), at); drawCircle(Color.White, 5.dp.toPx(), at) }
            grabbed?.takeIf { it.first == t.id }?.let { (_, beat, v) ->
                val at = Offset((view.x(beat) + 12.dp.toPx()).coerceAtMost(size.width - 70.dp.toPx()), (y(v) - 8.dp.toPx()).coerceIn(row * h, (row + 1) * h - 16.dp.toPx()))
                drawRect(Color(0xCC000000), at - Offset(4f, 0f), Size(70.dp.toPx(), 16.dp.toPx()))
                label(m, c.text(v), at, 70.dp.toPx(), style, Color.White)
            }
        }
    }
}
