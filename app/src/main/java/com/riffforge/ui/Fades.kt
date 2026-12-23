package com.riffforge.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

/** Where the handles for the fades of a region stand. */
internal fun Region.fadeGrips(view: TimeViewport) = heardFades.let { (a, b) -> view.x(start + (a?.length ?: 0.0)) to view.x(end - (b?.length ?: 0.0)) }

/** Darkens what the fades of a region take away. */
internal fun DrawScope.fades(view: TimeViewport, r: Region, top: Float, bottom: Float) {
    fun shade(f: Fade, silent: Float, full: Float) {
        if (min(silent, full) > size.width || maxOf(silent, full) < 0f) return
        val line = Path(); val area = Path().apply { moveTo(silent, top) }
        for (i in 0..24) {
            val x = silent + (full - silent) * i / 24; val y = bottom - (bottom - top) * f.level(i / 24f)
            if (i == 0) line.moveTo(x, y) else line.lineTo(x, y)
            area.lineTo(x, y)
        }
        area.close()
        drawPath(area, Color.Black.copy(alpha = 0.55f))
        drawPath(line, Color.White.copy(alpha = 0.9f), style = Stroke(1.5.dp.toPx()))
    }
    val (a, b) = r.heardFades
    a?.let { shade(it, view.x(r.start), view.x(r.start + it.length)) }
    b?.let { shade(it, view.x(r.end), view.x(r.end - it.length)) }
}

/** Sets the fades of an audio region, and crossfades it with the next. */
@Composable
fun FadeDialog(vm: DawViewModel) {
    val r = vm.project.regionOf(vm.fading)?.takeIf { it.isAudio } ?: return
    val close = { vm.fading = null }
    AlertDialog(
        close, title = { Text("Fades") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                FadeControls(vm, r, false)
                FadeControls(vm, r, true)
                if (vm.cell != null) return@Column
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                val next = vm.project.crossfadable(r.id)
                if (next == null) Text("To crossfade, put another audio region right after this one, or over its end.", color = Studio.Dim, style = MaterialTheme.typography.bodySmall)
                else CrossfadeControls(vm, r, next)
            }
        },
        confirmButton = { TextButton(close) { Text("Done") } },
    )
}

private fun lengthText(seconds: Double) = if (seconds < 0.0005) "off" else if (seconds < 1) "${(seconds * 1000).toInt()} ms" else "%.1f s".format(seconds)

/** Short lengths need the most room on a slider. */
@Composable
private fun LengthSlider(name: String, seconds: Double, most: Double, onChange: (Double) -> Unit) {
    Text("$name: ${lengthText(seconds)}", Modifier.padding(top = 8.dp))
    Slider(sqrt(seconds / most).toFloat().coerceIn(0f, 1f), { onChange(it.toDouble() * it * most) }, Modifier.semantics { contentDescription = "$name length" })
}

@Composable
private fun Shapes(name: String, curve: Float, onChange: (Float) -> Unit) = Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
    listOf("Straight" to 0f, "Even power" to EvenPower, "Slow start" to -EvenPower).forEach { (text, c) -> TextToggle(text, "$name $text", abs(curve - c) < 0.01f, { onChange(c) }, height = 34.dp) }
}

@Composable
private fun FadeControls(vm: DawViewModel, r: Region, out: Boolean) {
    val tempo = vm.project.tempo; val name = if (out) "Fade out" else "Fade in"
    val (a, b) = r.heardFades; val fade = if (out) b else a
    // The other fade keeps its place.
    val room = r.length - ((if (out) a else b)?.length ?: 0.0)
    fun seconds(beats: Double) = if (out) tempo.seconds(r.end) - tempo.seconds(r.end - beats) else tempo.seconds(r.start + beats) - tempo.seconds(r.start)
    fun beats(s: Double) = if (out) r.end - tempo.beat(tempo.seconds(r.end) - s) else tempo.beat(tempo.seconds(r.start) + s) - r.start
    val most = min(15.0, seconds(room))
    if (most < 0.005) return
    LengthSlider(name, seconds(fade?.length ?: 0.0), most) { s -> vm.setFade(r.id, out, if (s < 0.001) null else Fade(beats(s), fade?.curve ?: 0f)) }
    if (fade != null) Shapes(name, fade.curve) { vm.setFade(r.id, out, fade.copy(curve = it)) }
}

@Composable
private fun CrossfadeControls(vm: DawViewModel, r: Region, next: Region) {
    val tempo = vm.project.tempo
    val (from, to) = remember(r.id, next.id) { r to next }
    val overlap = (r.end - next.start).coerceAtLeast(0.0)
    val now = if (r.fadeOut != null && next.fadeIn != null) tempo.seconds(next.start + overlap) - tempo.seconds(next.start) else 0.0
    val curve = r.fadeOut?.curve ?: EvenPower
    fun beats(s: Double) = tempo.beat(tempo.seconds(next.start) + s) - next.start
    LengthSlider("Crossfade with the next region", now, 4.0) { vm.crossfade(from, to, beats(it), curve) }
    if (now > 0) Shapes("Crossfade", curve) { vm.crossfade(from, to, overlap, it) }
    Text("Uses sound from the files beyond the ends of the regions, so its length is limited by what was recorded there.", Modifier.padding(top = 6.dp), color = Studio.Dim, style = MaterialTheme.typography.bodySmall)
}
