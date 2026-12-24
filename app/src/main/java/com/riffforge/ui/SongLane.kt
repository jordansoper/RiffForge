package com.riffforge.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio
import kotlin.math.abs
import kotlin.math.max

val SongLaneHeight = 30.dp

/** Sections, tempo and time signature changes. Tap a bar to edit what happens there. */
@Composable
fun SongLane(vm: DawViewModel, view: TimeViewport, headerWidth: Dp) {
    var editing by remember { mutableStateOf<Int?>(null) }
    val m = rememberTextMeasurer(64)
    val style = MaterialTheme.typography.labelSmall
    Row(Modifier.fillMaxWidth().height(SongLaneHeight).background(Studio.Panel)) {
        Row(Modifier.width(headerWidth).fillMaxHeight().padding(horizontal = 6.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
            RegionMenu(vm)
            TextToggle("Auto", "Automation", vm.automating, { vm.automating = !vm.automating }, height = 26.dp)
        }
        Canvas(
            Modifier.weight(1f).fillMaxHeight().clipToBounds().semantics { contentDescription = "Song sections. Tap a bar to add a section, tempo or time signature." }
                .pointerInput(Unit) { detectTapGestures { at -> editing = vm.project.bars.bar(view.beat(at.x)) } },
        ) {
            drawRect(Color(0xFF242427))
            val p = vm.project
            timeGrid(view, p.bars, 0.0)
            p.markers.forEachIndexed { i, mark ->
                val x = view.x(mark.beat); val to = p.markers.getOrNull(i + 1)?.let { view.x(it.beat) } ?: size.width
                if (to < 0 || x > size.width) return@forEachIndexed
                drawRoundRect(Studio.track(i).copy(alpha = 0.35f), Offset(x + 1, 2f), Size(to - x - 2, size.height - 4), CornerRadius(4.dp.toPx()))
                label(m, mark.name, Offset(maxOf(x, 0f) + 5.dp.toPx(), 1.dp.toPx()), to - maxOf(x, 0f) - 8.dp.toPx(), style, Studio.Text)
            }
            val changes = (p.tempoChanges.map { it.beat to "${it.bpm} bpm" } + p.meterChanges.map { p.bars.barStart(it.bar) to "${it.signature}" })
                .groupBy({ it.first }, { it.second }).toSortedMap()
            changes.forEach { (beat, text) ->
                val x = view.x(beat)
                if (x > size.width || x < -120.dp.toPx()) return@forEach
                drawLine(Studio.Cycle, Offset(x, 0f), Offset(x, size.height), 2.dp.toPx())
                label(m, text.joinToString(" "), Offset(x + 5.dp.toPx(), 14.dp.toPx()), 110.dp.toPx(), style, Studio.Cycle)
            }
        }
    }
    editing?.let { bar -> SongPointDialog(vm.project, bar, { editing = null }) { name, bpm, ts -> vm.edit { it.setSongPoint(bar, name, bpm, ts) } } }
}

@Composable
private fun SongPointDialog(p: Project, bar: Int, onClose: () -> Unit, onDone: (String?, Int?, TimeSignature?) -> Unit) {
    val beat = p.bars.barStart(bar)
    val first = bar == 0
    var name by remember { mutableStateOf(p.markers.find { abs(it.beat - beat) < 1e-6 }?.name.orEmpty()) }
    var bpm by remember { mutableStateOf((if (first) p.bpm else p.tempoChanges.find { abs(it.beat - beat) < 1e-6 }?.bpm)?.toString().orEmpty()) }
    var signature by remember { mutableStateOf(if (first) p.timeSignature else p.meterChanges.find { it.bar == bar }?.signature) }
    var menu by remember { mutableStateOf(false) }
    val tempo = bpm.toIntOrNull()?.takeIf { it in 20..400 }
    val valid = tempo != null || (bpm.isEmpty() && !first)
    AlertDialog(
        onClose, title = { Text("Bar ${bar + 1}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(name, { name = it.take(40) }, label = { Text("Section name") }, singleLine = true, placeholder = { Text("Chorus") })
                OutlinedTextField(
                    bpm, { bpm = it.filter(Char::isDigit).take(3) }, label = { Text(if (first) "Tempo" else "New tempo from here") }, singleLine = true, isError = !valid,
                    placeholder = { Text("No change") }, suffix = { Text("BPM") }, supportingText = { Text("20 to 400") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Time signature")
                    Box {
                        TextToggle(signature?.toString() ?: "No change", "Time signature from here", signature != null && !first, { menu = true }, height = 36.dp)
                        DropdownMenu(menu, { menu = false }) {
                            if (!first) DropdownMenuItem({ Text("No change") }, { signature = null; menu = false })
                            TimeSignature.Presets.forEach { DropdownMenuItem({ Text("$it") }, { signature = it; menu = false }) }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton({ onClose(); onDone(name.trim().ifEmpty { null }, tempo, signature) }, enabled = valid) { Text("Set") } },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}

// --- Region actions -------------------------------------------------------------------------------

@Composable
private fun RegionMenu(vm: DawViewModel) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextToggle("Region", "Region actions", false, { open = true }, height = 26.dp)
        DropdownMenu(open, { open = false }) { RegionItems(vm) { open = false } }
    }
}

@Composable
fun RegionItems(vm: DawViewModel, close: () -> Unit) {
    val r = vm.region
    val item = @Composable { text: String, on: Boolean, f: () -> Unit -> DropdownMenuItem({ Text(text) }, { close(); f() }, enabled = on) }
    if (r == null) { DropdownMenuItem({ Text("Tap a region to select it first") }, close, enabled = false); return }
    if (vm.cell != null) {
        DeleteItem("Delete cell") { close(); vm.deleteRegion() }
        if (r.generated) { HorizontalDivider(); ConvertItems(vm, r, close) }
        return
    }
    DeleteItem("Delete region") { close(); vm.deleteRegion() }
    item("Cut", true, vm::cutRegion)
    item("Copy", true, vm::copyRegion)
    item("Paste at playhead", vm.canPasteRegion(vm.track)) { vm.track?.let { vm.pasteRegion(it, vm.project.bars.down(max(0.0, vm.live.beat))) } }
    item("Repeat…", true) { vm.repeating = r.id }
    if (!r.isAudio && vm.track?.instrument?.isKit != true) item("Transpose…", !r.transposable.isEmpty()) { vm.transposing = r.id }
    HorizontalDivider()
    item("Split region at playhead", vm.canSplit, vm::splitRegion)
    item("Join with next region", vm.project.joinable(r.id) != null, vm::joinRegion)
    item("Duplicate region", true, vm::duplicateRegion)
    item("Copy to Live Loops", true, vm::regionToGrid)
    if (r.isFolder) {
        HorizontalDivider()
        item("Flatten take folder", true, vm::flattenTakes)
        item("Unpack takes to new tracks", true, vm::unpackTakes)
    } else if (vm.project.overlapping(r.id).isNotEmpty()) item("Pack overlapping regions as takes", true, vm::packRegion)
    if (r.isAudio) { HorizontalDivider(); item("Fades and crossfade…", true) { vm.fading = r.id } }
    if (r.generated) { HorizontalDivider(); ConvertItems(vm, r, close) }
    r.clip?.let { clip ->
        HorizontalDivider()
        Column(Modifier.padding(horizontal = 12.dp).width(200.dp)) {
            Text("Clip level ${gainText(clip.gain)} dB", style = MaterialTheme.typography.labelMedium)
            MiniFader(clip.gain, Studio.Accent, "Clip level", { g -> vm.edit("clip${r.id}") { p -> p.updateRegion(r.id) { it.copy(clip = clip.copy(gain = g)) } } }, Modifier.fillMaxWidth())
        }
    }
}

/** How many copies to make, or how far to move the notes, once either has been asked for. */
@Composable
fun RegionDialogs(vm: DawViewModel) {
    vm.repeating?.let { id -> vm.project.regionOf(id)?.let { r -> RepeatDialog(vm, r) { vm.repeating = null } } }
    vm.transposing?.let { id -> vm.project.regionOf(id)?.let { r -> TransposeDialog(r, { vm.transposing = null }) { vm.transposeRegion(id, it) } } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RepeatDialog(vm: DawViewModel, r: Region, onClose: () -> Unit) {
    var times by remember { mutableIntStateOf(1) }
    val end = r.end + times * r.length
    val others = vm.project.tracks.find { t -> t.regions.any { it.id == r.id } }?.regions.orEmpty().any { it.id != r.id && it.start < end - 1e-6 && it.end > r.end + 1e-6 }
    AlertDialog(
        onClose, title = { Text("Repeat region") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("How many more times?", color = Studio.Dim)
                Stepper("$times", "Fewer", "More", { if (times > 1) times-- }) { if (times < MaxRepeats) times++ }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { listOf(1, 3, 7, 15, 31).forEach { n -> TextToggle("$n", "Repeat $n times", times == n, { times = n }, height = 40.dp, padding = 14.dp) } }
                Text("The last one ends in bar ${vm.project.bars.bar(max(0.0, end - 1e-3)) + 1}." + if (others) " Other regions are in the way, and will sound at the same time." else "", color = Studio.Dim, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton({ onClose(); vm.repeatRegion(r.id, times) }) { Text("Repeat") } },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}
private const val MaxRepeats = 64

@Composable
private fun TransposeDialog(r: Region, onClose: () -> Unit, onDone: (Int) -> Unit) {
    var by by remember { mutableIntStateOf(0) }
    val range = r.transposable
    val move = { n: Int -> if (by + n in range) by += n }
    AlertDialog(
        onClose, title = { Text("Transpose region") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Stepper(if (by > 0) "+$by" else "$by", "Semitone down", "Semitone up", { move(-1) }) { move(1) }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextToggle("Octave down", "Octave down", false, { move(-12) }, height = 40.dp)
                    TextToggle("Octave up", "Octave up", false, { move(12) }, height = 40.dp)
                }
                Text("In semitones." + if (r.session != null) " This makes it a MIDI region, as its player would play the old notes again." else "", color = Studio.Dim, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton({ onClose(); onDone(by) }, enabled = by != 0) { Text("Transpose") } },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}

@Composable
private fun Stepper(value: String, less: String, more: String, onLess: () -> Unit, onMore: () -> Unit) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    TextToggle("−", less, false, onLess, height = 44.dp)
    Text(value, Modifier.width(56.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center, style = MaterialTheme.typography.titleLarge)
    TextToggle("+", more, false, onMore, height = 44.dp)
}

// --- Feel ------------------------------------------------------------------------------------------

@Composable
fun SwingDialog(vm: DawViewModel, onClose: () -> Unit) {
    var percent by remember { mutableFloatStateOf(62f) }
    var sixteenths by remember { mutableStateOf(true) }
    AlertDialog(
        onClose, title = { Text("Swing") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Puts notes on the grid, then delays every second one. 50% is straight and 67% is a triplet feel.", color = Studio.Dim)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextToggle("1/8", "Swing eighths", !sixteenths, { sixteenths = false }, height = 36.dp)
                    TextToggle("1/16", "Swing sixteenths", sixteenths, { sixteenths = true }, height = 36.dp)
                }
                Text("${percent.toInt()}%")
                Slider(percent, { percent = it }, valueRange = 50f..72f)
            }
        },
        confirmButton = { TextButton({ onClose(); vm.swing(if (sixteenths) 0.25 else 0.5, percent.toInt() / 100.0) }) { Text("Apply") } },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}

@Composable
fun HumanizeDialog(vm: DawViewModel, onClose: () -> Unit) {
    var time by remember { mutableFloatStateOf(8f) }
    var force by remember { mutableFloatStateOf(8f) }
    AlertDialog(
        onClose, title = { Text("Humanize") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Timing: up to ${time.toInt()} ms early or late")
                Slider(time, { time = it }, valueRange = 0f..30f)
                Text("Velocity: up to ${force.toInt()}% softer or harder")
                Slider(force, { force = it }, valueRange = 0f..30f)
            }
        },
        confirmButton = { TextButton({ onClose(); vm.humanize(time.toInt(), force.toInt() / 100f) }) { Text("Apply") } },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}
