package com.riffforge.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.riffforge.audio.AudioController
import com.riffforge.audio.ParamRange
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Which sample plays where, and the chosen one's wave and settings. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SamplerZones(vm: DawViewModel, t: Track) {
    val zones = t.sampleZones
    var chosen by remember(t.id) { mutableIntStateOf(0) }
    var adding by remember { mutableStateOf(false) }
    val at = chosen.coerceIn(0, max(0, zones.lastIndex)); val z = zones.getOrNull(at)
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Color(0x40000000)).padding(10.dp), Arrangement.spacedBy(8.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Samples", Modifier.align(Alignment.CenterVertically).padding(end = 6.dp), style = MaterialTheme.typography.labelLarge, color = SynthColor)
            TextToggle("Add samples", "Add samples", false, { adding = true }, height = 36.dp)
            if (z != null) {
                TextToggle("Hear it", "Hear the sample", false, { vm.preview(z.root, t) }, height = 36.dp)
                TextToggle("Slice to keys", "Slice to keys", false, { vm.sliceZone(t.id, at) }, height = 36.dp)
                TextToggle("Remove", "Remove the sample", false, { vm.setZones(t.id) { l -> l.filterIndexed { i, _ -> i != at } } }, height = 36.dp)
            }
            if (vm.busy) Text("Working…", Modifier.align(Alignment.CenterVertically), color = Studio.Dim, style = MaterialTheme.typography.bodySmall)
        }
        if (z == null) Text("Add recordings of your own. Those with a pitch are spread over the keys by it.", color = Studio.Dim, style = MaterialTheme.typography.bodyMedium)
        else {
            KeyMap(zones, at) { chosen = it }
            ZoneEditor(vm, t, z) { key, f -> vm.setZones(t.id, key?.let { "zone$at.$it." }) { l -> l.mapIndexed { i, x -> if (i == at) f(x) else x } } }
            TextToggle("Find its key", "Find the sample's key", false, { vm.findRoot(t.id, at) }, height = 36.dp)
        }
    }
    if (adding) AddSamplesDialog(vm, t) { adding = false }
}

/** Keys from left to right, velocity upwards. A tap chooses a zone, and again the one beneath it. */
@Composable
private fun KeyMap(zones: List<SampleZone>, chosen: Int, onChoose: (Int) -> Unit) {
    val all by rememberUpdatedState(zones); val now by rememberUpdatedState(chosen)
    Canvas(
        Modifier.fillMaxWidth().height(72.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFF101214)).semantics { contentDescription = "Key map. Tap to choose a sample." }.pointerInput(Unit) {
            detectTapGestures { p ->
                val key = (p.x / size.width * 128).toInt(); val v = 1 - p.y / size.height
                val under = all.indices.filter { key in all.keysOf(all[it]) && v >= all[it].softest && v <= all[it].hardest }
                (under.firstOrNull { it > now } ?: under.firstOrNull())?.let(onChoose)
            }
        },
    ) {
        val w = size.width / 128
        for (c in 0..127 step 12) drawLine(Color(0x22FFFFFF), Offset(c * w, 0f), Offset(c * w, size.height))
        zones.forEachIndexed { i, z ->
            val keys = zones.keysOf(z)
            if (keys.isEmpty()) return@forEachIndexed
            val from = Offset(keys.first * w, (1 - z.hardest) * size.height); val box = Size(max(2f, (keys.last - keys.first + 1) * w - 1), max(2f, (z.hardest - z.softest) * size.height - 1))
            drawRect(SynthColor.copy(alpha = if (i == chosen) 0.55f else 0.22f), from, box)
            drawRect(SynthColor.copy(alpha = if (i == chosen) 1f else 0.5f), from, box, style = Stroke(1.dp.toPx()))
            if (i == chosen) drawRect(Color.White, Offset(z.root * w, 0f), Size(max(2f, w), size.height), alpha = 0.7f)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ZoneEditor(vm: DawViewModel, t: Track, z: SampleZone, set: (String?, (SampleZone) -> SampleZone) -> Unit) {
    val waves by AudioController.waveforms.collectAsState(); val errors by AudioController.audioErrors.collectAsState()
    val wave = waves[z.file]; val keys = t.sampleZones.keysOf(z)
    Text(z.file.removeSuffix(".wav"), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    errors[z.file]?.let { Text(it, color = Studio.Record, style = MaterialTheme.typography.bodySmall) }
    if (wave != null && wave.isNotEmpty() && wave[0] > 0) WaveEditor(z, wave, set)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        KeyChoice("Recorded on", z.root) { k -> set(null) { it.copy(root = k) }; vm.preview(k, t) }
        TextToggle(if (z.automatic) "Keys: automatic" else "Keys: set", "Choose keys automatically", z.automatic, { set(null) { if (it.automatic) it.copy(low = keys.first, high = max(keys.first, keys.last)) else it.copy(low = null, high = null) } }, active = SynthColor, height = 36.dp)
        if (!z.automatic) {
            KeyChoice("From", z.low!!) { k -> if (k <= z.high!!) set(null) { it.copy(low = k) } }
            KeyChoice("To", z.high!!) { k -> if (k >= z.low) set(null) { it.copy(high = k) } }
        } else Text("${noteName(keys.first.coerceIn(0, 127))} to ${noteName(keys.last.coerceIn(0, 127))}", Modifier.align(Alignment.CenterVertically), color = Studio.Dim, style = MaterialTheme.typography.labelMedium)
        TextToggle("Loop", "Loop", z.loop, { set(null) { it.copy(loop = !it.loop) } }, active = SynthColor, height = 36.dp)
        TextToggle("Reverse", "Reverse", z.reverse, { set(null) { it.copy(reverse = !it.reverse) } }, active = SynthColor, height = 36.dp)
    }
    FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), Arrangement.spacedBy(10.dp)) {
        val percent = { v: Float -> "${(v * 100).roundToInt()} %" }
        Knob("Level", 20 * kotlin.math.log10(z.gain.coerceAtLeast(0.01f)), LevelRange, "%+.1f dB".format(20 * kotlin.math.log10(z.gain.coerceAtLeast(0.01f))), { v -> set("gain") { it.copy(gain = Math.pow(10.0, v / 20.0).toFloat()) } }, color = SynthColor, size = 46.dp)
        Knob("Pan", z.pan, PanRange, control(null to PanParam).text(z.pan), { v -> set("pan") { it.copy(pan = v) } }, color = SynthColor, size = 46.dp)
        Knob("Tune", z.tune, TuneRange, "${z.tune.roundToInt()} ct", { v -> set("tune") { it.copy(tune = v.roundToInt().toFloat()) } }, color = SynthColor, size = 46.dp)
        Knob("Softest", z.softest, SoftRange, percent(z.softest), { v -> set("soft") { it.copy(softest = min(v, it.hardest)) } }, color = SynthColor, size = 46.dp)
        Knob("Hardest", z.hardest, HardRange, percent(z.hardest), { v -> set("hard") { it.copy(hardest = max(v, it.softest)) } }, color = SynthColor, size = 46.dp)
        if (z.loop) Knob("Loop fade", (z.fade * 1000).toFloat(), FadeRange, "${(z.fade * 1000).roundToInt()} ms", { v -> set("fade") { it.copy(fade = v / 1000.0) } }, color = SynthColor, size = 46.dp)
    }
}

private val LevelRange = ParamRange(-36f, 18f, 0f)
private val PanRange = ParamRange(-1f, 1f, 0f)
private val TuneRange = ParamRange(-100f, 100f, 0f)
private val SoftRange = ParamRange(0f, 1f, 0f)
private val HardRange = ParamRange(0f, 1f, 1f)
private val FadeRange = ParamRange(0f, 500f, 20f)

@Composable
private fun KeyChoice(name: String, key: Int, onChange: (Int) -> Unit) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
    Text(name, style = MaterialTheme.typography.labelMedium, color = Studio.Dim)
    TextToggle("−", "$name: lower", false, { if (key > 0) onChange(key - 1) }, height = 36.dp)
    Text(noteName(key), Modifier.width(38.dp), textAlign = TextAlign.Center)
    TextToggle("+", "$name: higher", false, { if (key < 127) onChange(key + 1) }, height = 36.dp)
}

private enum class Edge { Start, End, LoopStart, LoopEnd }

/** The file, with handles for where it starts and ends (white) and what repeats (green). */
@Composable
private fun WaveEditor(z: SampleZone, wave: FloatArray, set: (String?, (SampleZone) -> SampleZone) -> Unit) {
    val seconds = wave[0].toDouble()
    val zone by rememberUpdatedState(z); val put by rememberUpdatedState(set)
    fun SampleZone.edge(e: Edge) = when (e) { Edge.Start -> start; Edge.End -> if (end > 0) min(end, seconds) else seconds; Edge.LoopStart -> max(loopStart, start); Edge.LoopEnd -> if (loopEnd > 0) min(loopEnd, edge0(seconds)) else edge0(seconds) }
    Canvas(
        Modifier.fillMaxWidth().height(110.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFF101214)).semantics { contentDescription = "Wave. Drag the ends, or the loop's." }.pointerInput(seconds) {
            var held: Edge? = null; var x = 0f; var drag = 0L
            detectHorizontalDragGestures(
                onDragStart = { p ->
                    x = p.x; drag = System.nanoTime()
                    // The loop's handles are held by the lower half, as they often lie over the others.
                    val edges = if (zone.loop && p.y > size.height / 2) listOf(Edge.LoopStart, Edge.LoopEnd) else listOf(Edge.Start, Edge.End)
                    held = edges.minByOrNull { abs(zone.edge(it) / seconds * size.width - p.x) }
                },
            ) { c, dx ->
                c.consume(); x += dx
                val at = (x / size.width).coerceIn(0f, 1f) * seconds
                put("edge$drag") {
                    when (held) {
                        Edge.Start -> it.copy(start = at.coerceIn(0.0, max(0.0, it.edge(Edge.End) - 0.01)))
                        Edge.End -> it.copy(end = if (at >= seconds - 1e-3) 0.0 else at.coerceAtLeast(min(seconds, it.start + 0.01)))
                        Edge.LoopStart -> it.copy(loopStart = at.coerceIn(it.start, max(it.start, it.edge(Edge.LoopEnd) - 0.005)))
                        Edge.LoopEnd -> it.copy(loopEnd = at.coerceIn(min(it.edge(Edge.LoopStart) + 0.005, it.edge(Edge.End)), it.edge(Edge.End)))
                        null -> it
                    }
                }
            }
        },
    ) {
        val x = { e: Edge -> (z.edge(e) / seconds * size.width).toFloat() }
        val mid = size.height / 2; val n = wave.size - 1
        if (z.loop) drawRect(Studio.Play.copy(alpha = 0.16f), Offset(x(Edge.LoopStart), 0f), Size(x(Edge.LoopEnd) - x(Edge.LoopStart), size.height))
        var px = 0f
        while (px < size.width && n > 0) {
            val i = (px / size.width * n).toInt(); val j = max(i + 1, ((px + 2) / size.width * n).toInt()).coerceAtMost(n)
            var top = 0f
            for (k in i until j) top = max(top, wave[k + 1])
            val inside = px >= x(Edge.Start) && px <= x(Edge.End)
            drawLine(if (inside) SynthColor else Color(0xFF45484E), Offset(px, mid - top.coerceAtMost(1f) * mid * 0.92f - 0.5f), Offset(px, mid + top.coerceAtMost(1f) * mid * 0.92f + 0.5f), 1.6f)
            px += 2
        }
        for (e in if (z.loop) Edge.entries else listOf(Edge.Start, Edge.End)) {
            val loop = e == Edge.LoopStart || e == Edge.LoopEnd; val at = x(e).coerceIn(1f, size.width - 1)
            drawLine(if (loop) Studio.Play else Color.White, Offset(at, 0f), Offset(at, size.height), 2.dp.toPx())
            drawCircle(if (loop) Studio.Play else Color.White, 6.dp.toPx(), Offset(at.coerceIn(6.dp.toPx(), size.width - 6.dp.toPx()), if (loop) size.height - 8.dp.toPx() else 8.dp.toPx()))
        }
    }
}

private fun SampleZone.edge0(seconds: Double) = if (end > 0) min(end, seconds) else seconds

/** Chooses any number of library files, or imports some, and says how they are laid out. */
@Composable
internal fun AddSamplesDialog(vm: DawViewModel, t: Track, onClose: () -> Unit) {
    var each by remember { mutableStateOf(false) }
    var files by remember { mutableStateOf(vm.audio.list()) }
    var chosen by remember { mutableStateOf(emptySet<String>()) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) vm.importAudio(uris) { new -> files = vm.audio.list(); chosen = chosen + new }
    }
    AlertDialog(
        onClose, title = { Text("Add samples") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextToggle("Spread by pitch", "Spread by pitch", !each, { each = false }, height = 36.dp, active = SynthColor)
                    TextToggle("One key each", "One key each", each, { each = true }, height = 36.dp, active = SynthColor)
                }
                Text(if (each) "For drums and effects: a key for each from C2 up, at its own pitch." else "Each goes on the key it was recorded on, by its sound and its name, and covers the keys around.", color = Studio.Dim, style = MaterialTheme.typography.bodySmall)
                FilledTonalButton({ pick.launch(arrayOf("audio/*", "application/ogg")) }, enabled = !vm.busy) { Text(if (vm.busy) "Working…" else "Import files") }
                if (files.isEmpty()) Text("Recordings and imported files will be listed here.", color = Studio.Dim)
                LazyColumn(Modifier.heightIn(max = 300.dp)) {
                    items(files) { f ->
                        val flip = { chosen = if (f in chosen) chosen - f else chosen + f }
                        Row(Modifier.fillMaxWidth().clickable(onClick = flip), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(f in chosen, { flip() }, Modifier.semantics { contentDescription = "Choose ${f.removeSuffix(".wav")}" })
                            Text(f.removeSuffix(".wav"), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton({ onClose(); vm.addSamples(t.id, files.filter { it in chosen }, each) }, enabled = chosen.isNotEmpty() && !vm.busy) { Text(if (chosen.size > 1) "Add ${chosen.size}" else "Add") } },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}
