package com.riffforge.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.riffforge.R
import com.riffforge.audio.AudioController
import com.riffforge.audio.ParamRange
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow

/** The pads of a kit and, while they are being edited, what the chosen one plays and how. */
@Composable
internal fun DrumPads(vm: DawViewModel, track: Track, modifier: Modifier) {
    val pads = track.drumPads
    val chosen = vm.pad.coerceIn(pads.indices)
    Column(modifier.background(Studio.Window)) {
        SurfaceBar {
            KeepButton(vm)
            TextToggle(if (vm.padEditing) "Done" else "Edit pads", if (vm.padEditing) "Stop editing pads" else "Edit pads", vm.padEditing, { vm.padEditing = !vm.padEditing }, height = 36.dp, padding = 12.dp)
            PadCounts.forEach { n -> TextToggle("$n pads", "$n pads", pads.size == n, { if (pads.size != n) vm.setTrack(null, track.id) { it.withPadCount(n) } }, height = 36.dp) }
            TextToggle("Beats…", "Open beats and fills", false, { vm.pane = Pane.Chords }, height = 36.dp, padding = 12.dp)
            TextToggle(track.instrument.label, "Change kit: ${track.instrument.label}", false, { vm.browsing = true }, height = 36.dp, padding = 12.dp)
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val beside = maxWidth * 0.48f; val above = maxHeight * 0.38f
            if (!vm.padEditing) PadGrid(vm, track, pads, null, Modifier.fillMaxSize())
            else if (maxWidth >= 640.dp) Row {
                PadGrid(vm, track, pads, chosen, Modifier.weight(1f).fillMaxHeight())
                PadPanel(vm, track, chosen, pads[chosen], Modifier.width(beside).fillMaxHeight())
            } else Column {
                PadGrid(vm, track, pads, chosen, Modifier.fillMaxWidth().height(above))
                PadPanel(vm, track, chosen, pads[chosen], Modifier.fillMaxWidth().weight(1f))
            }
        }
    }
}

@Composable
private fun PadGrid(vm: DawViewModel, track: Track, pads: List<Int>, chosen: Int?, modifier: Modifier) {
    val m = rememberTextMeasurer(64)
    val style = MaterialTheme.typography.labelLarge
    val small = MaterialTheme.typography.labelSmall
    val sounding = remember(track.id) { mutableStateMapOf<PointerId, Touch>() }
    BoxWithConstraints(modifier.padding(6.dp)) {
        // As near to square as they come, with every row full.
        val cols = listOf(3, 4, 6, 8).filter { pads.size % it == 0 }.minBy { kotlin.math.abs(ln((maxWidth / it) / (maxHeight / (pads.size / it)) / 1.3f)) }
        val rows = pads.size / cols
        val at = remember(cols, rows) { { p: Offset, s: IntSize -> if (p.x < 0 || p.y < 0 || p.x >= s.width || p.y >= s.height) null else (p.y / s.height * rows).toInt() * cols + (p.x / s.width * cols).toInt() } }
        val locate = remember(at, pads) { { p: Offset, s: IntSize -> at(p, s)?.let { Touch(listOf(pads[it.coerceIn(pads.indices)]), it) } } }
        Canvas(
            Modifier.fillMaxSize().semantics { contentDescription = "Drum pads" }
                .pointerInput(at) {  // a right click goes straight to a pad's settings
                    awaitPointerEventScope {
                        while (true) {
                            val e = awaitPointerEvent(PointerEventPass.Initial)
                            if (!e.buttons.isSecondaryPressed) continue
                            e.changes.forEach { it.consume() }
                            if (e.type == PointerEventType.Press) at(e.changes[0].position, size)?.let { vm.pad = it; vm.padEditing = true }
                        }
                    }
                }
                .playable(vm, track, sounding, onPlay = { if (vm.padEditing) vm.pad = it.lane }, velocity = { p, s ->
                    val f = p.y / (s.height.toFloat() / rows); 0.55f + 0.45f * (f - f.toInt())
                }, locate = locate),
        ) {
            val w = size.width / cols; val h = size.height / rows; val gap = 4.dp.toPx(); val r = CornerRadius(10.dp.toPx())
            val color = Studio.track(track)
            pads.forEachIndexed { i, p ->
                val corner = Offset(i % cols * w + gap, i / cols * h + gap); val box = Size(w - 2 * gap, h - 2 * gap)
                val on = sounding.values.any { it.lane == i }
                val muted = track.drum(p).muted
                val ink = if (on) Color.Black else if (muted) Studio.Dim else Studio.Text
                drawRoundRect(if (on) color else Studio.Raised, corner, box, r)
                drawRoundRect(if (i == chosen) Studio.Accent else color.copy(alpha = 0.6f), corner, box, r, style = Stroke((if (i == chosen) 3 else 1.5f).toFloat().dp.toPx()))
                val name = track.drumName(p).orEmpty()
                // A pad with another sound says which piece it still is, which is what its notes are called elsewhere.
                val under = if (muted) "Muted" else DrumNames[p]?.takeIf { it != name }
                val two = under != null && box.height > 40.dp.toPx()
                label(m, name, corner + Offset(0f, box.height / 2 - (if (two) 15 else 9).dp.toPx()), box.width, style, ink, centered = true)
                if (two) label(m, under, corner + Offset(0f, box.height / 2 + 4.dp.toPx()), box.width, small, if (on) Color.Black else Studio.Dim, centered = true)
                if (track.changed(p)) drawCircle(if (on) Color.Black else color, 3.dp.toPx(), corner + Offset(box.width - 9.dp.toPx(), 9.dp.toPx()))
            }
        }
    }
}

private val Shape = listOf(DrumParam.Volume, DrumParam.Pan, DrumParam.Tune, DrumParam.Length, DrumParam.Attack, DrumParam.Drive)
private val Equaliser = listOf(DrumParam.Low, DrumParam.MidFreq, DrumParam.Mid, DrumParam.High)

@Composable
private fun PadPanel(vm: DawViewModel, t: Track, index: Int, note: Int, modifier: Modifier) {
    val d = t.drum(note)
    var choosing by remember { mutableStateOf(false) }
    val errors by AudioController.audioErrors.collectAsState()
    Column(modifier.background(Studio.Panel).verticalScroll(rememberScrollState()).padding(10.dp), Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Column(Modifier.weight(1f)) {
                Text(t.drumName(note).orEmpty(), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("Pad ${index + 1}", style = MaterialTheme.typography.labelSmall, color = Studio.Dim)
            }
            StudioButton(R.drawable.ic_play, "Hear this pad", { vm.hearDrum(t.id, note) }, size = 36.dp)
            TextToggle("Mute", "Mute this pad", d.muted, { vm.setDrum(t, note) { it.copy(muted = !it.muted) } }, active = Studio.Cycle, height = 36.dp, padding = 10.dp)
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            Text("Drum", color = Studio.Dim, style = MaterialTheme.typography.labelMedium)
            Choice("Which drum this pad plays", DrumNames[note] ?: noteName(note), DrumNames.entries.sortedBy { it.key }.map { it.value to it.key }) { n -> vm.setTrack(null, t.id) { it.withPad(index, n) }; vm.hearDrum(t.id, n) }
            Text("Sound", color = Studio.Dim, style = MaterialTheme.typography.labelMedium)
            TextToggle("${if (note in t.samples) "Your own" else (d.kit ?: t.instrument).label}: ${t.drumName(note)} ▾", "Choose the sound of this pad", false, { choosing = true }, height = 36.dp, padding = 10.dp)
        }
        t.samples[note]?.let { errors[it] }?.let { Text(it, color = Studio.Record, style = MaterialTheme.typography.bodySmall) }
        Knobs(vm, t, note, d, "Sound", Shape) {}
        Knobs(vm, t, note, d, "EQ", Equaliser) { EqShape(d) }
        Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp)) {
            TextToggle("Copy settings", "Copy this pad's settings", false, { vm.padClip = d }, height = 36.dp, padding = 10.dp)
            // Settings only: the sound is what tells one pad from another.
            vm.padClip?.let { c -> TextToggle("Paste settings", "Paste settings on this pad", false, { vm.setDrum(t, note) { it.copy(values = c.values) }; vm.hearDrum(t.id, note) }, height = 36.dp, padding = 10.dp) }
            if (t.changed(note)) TextToggle("Reset pad", "Reset this pad", false, { vm.setTrack(null, t.id) { it.withoutChanges(note) } }, height = 36.dp, padding = 10.dp)
        }
        Text("Changes apply to every ${DrumNames[note] ?: "note"} on this track, in the song as well.", color = Studio.Dim, style = MaterialTheme.typography.bodySmall)
    }
    if (choosing) DrumSoundDialog(vm, t, note) { choosing = false }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Knobs(vm: DawViewModel, t: Track, note: Int, d: DrumSound, name: String, params: List<DrumParam>, top: @Composable () -> Unit) {
    val color = Studio.track(t)
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Color(0x40000000)).padding(10.dp), Arrangement.spacedBy(8.dp)) {
        Text(name, style = MaterialTheme.typography.labelLarge, color = color)
        top()
        FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), Arrangement.spacedBy(10.dp), maxItemsInEachRow = if (params.size > 4) 3 else 4) {
            params.forEach { p ->
                key(t.id, note, p) {
                    Knob(p.spec.name, d[p], ParamRange(p.min, p.max, p.default), p.format(d[p]), { v -> vm.setDrum(t, note, p.name) { it.with(p, v) } }, log = p.spec.log, color = color, size = 46.dp, tip = knobTip(p.spec.name, "Drums"))
                }
            }
        }
    }
}

/** Roughly what the equaliser does, from 40 Hz to 16 kHz. */
@Composable
private fun EqShape(d: DrumSound) = Canvas(Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFF101214)).semantics { contentDescription = "Equaliser shape" }) {
    val y = { db: Float -> size.height * (0.5f - db.coerceIn(-20f, 20f) / 42f) }
    val gain = { hz: Float ->
        val octaves = ln(hz / d[DrumParam.MidFreq]) / ln(2f)
        d[DrumParam.Low] / (1 + (hz / 110f).pow(2)) + d[DrumParam.Mid] * exp(-octaves * octaves * 0.9f) + d[DrumParam.High] / (1 + (6000f / hz).pow(2))
    }
    drawLine(Color(0x33FFFFFF), Offset(0f, y(0f)), Offset(size.width, y(0f)))
    val path = Path()
    for (i in 0..80) { val x = size.width * i / 80; val v = y(gain(40f * 400f.pow(i / 80f))); if (i == 0) path.moveTo(x, v) else path.lineTo(x, v) }
    drawPath(path, Studio.Accent, style = Stroke(2.dp.toPx()))
}

/** Any piece of any kit, or a file. Each is put on the pad and heard as it is chosen. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DrumSoundDialog(vm: DawViewModel, t: Track, note: Int, onClose: () -> Unit) {
    val d = t.drum(note)
    var kit by remember { mutableStateOf(d.kit ?: t.instrument) }
    var picking by remember { mutableStateOf(false) }
    AlertDialog(
        onClose, title = { Text("Sound for ${DrumNames[note]}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(10.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Kits.forEach { k -> TextToggle(k.label, "Sounds of the ${k.label}", kit == k, { kit = k }, height = 40.dp, padding = 12.dp) }
                }
                HorizontalDivider()
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    kit.pieces.forEach { p ->
                        val on = note !in t.samples && (d.kit ?: t.instrument) == kit && (d.piece ?: note) == p
                        TextToggle(DrumNames.getValue(p), "Use ${DrumNames.getValue(p)}", on, { vm.setTrack(null, t.id) { it.withRecording(note, kit, p) }; vm.hearDrum(t.id, note) }, active = Studio.track(t), height = 40.dp, padding = 12.dp)
                    }
                }
                HorizontalDivider()
                TextToggle(t.samples[note]?.removeSuffix(".wav") ?: "Your own recording…", "Use your own recording", note in t.samples, { picking = true }, active = Studio.track(t), height = 40.dp, padding = 12.dp)
            }
        },
        confirmButton = { TextButton(onClose) { Text("Done") } },
    )
    if (picking) AudioPicker(vm, "Sound for ${DrumNames[note]}", t.samples[note], { picking = false }) { f ->
        vm.setTrack(null, t.id) { if (f == null) it.copy(samples = it.samples - note) else it.withRecording(note, f) }
        vm.hearDrum(t.id, note)
    }
}
