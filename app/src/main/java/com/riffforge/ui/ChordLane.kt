package com.riffforge.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio
import kotlin.math.abs
import kotlin.math.max

/** The chords that bass and keyboard players follow. Tap to write or change one. */
@Composable
fun ChordLane(vm: DawViewModel, view: TimeViewport, headerWidth: Dp) {
    var editing by remember { mutableStateOf<Double?>(null) }
    var writing by remember { mutableStateOf(false) }
    val m = rememberTextMeasurer(64)
    val style = MaterialTheme.typography.labelMedium
    Row(Modifier.fillMaxWidth().height(28.dp).background(Studio.Panel)) {
        Row(Modifier.width(headerWidth).fillMaxHeight().padding(horizontal = 6.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            TextToggle("Chords…", "Write a chord progression", false, { writing = true }, height = 24.dp)
        }
        Canvas(
            Modifier.weight(1f).fillMaxHeight().clipToBounds()
                .semantics { contentDescription = "Chord track. Tap to write a chord."; onClick { editing = vm.project.bars.down(max(0.0, vm.live.beat)); true } }
                .pointerInput(Unit) {
                    detectTapGestures { at ->
                        val p = vm.project; val beat = max(0.0, view.beat(at.x)); val bar = p.bars.down(beat); val half = p.bars.barLength(beat) / 2
                        // A chord is edited anywhere in its half of the bar; elsewhere a new one starts on the bar or halfway.
                        val here = p.chords.findLast { it.beat <= beat && it.beat >= bar }?.beat
                        val slot = bar + if (half % 1.0 == 0.0 && beat - bar >= half) half else 0.0
                        editing = here?.takeIf { it >= slot - 1e-6 } ?: slot
                    }
                },
        ) {
            drawRect(Color(0xFF202024))
            timeGrid(view, vm.project.bars, 0.0)
            val chords = vm.project.chords
            chords.forEachIndexed { i, c ->
                val x = view.x(c.beat); val to = chords.getOrNull(i + 1)?.let { view.x(it.beat) } ?: size.width
                if (to < 0 || x > size.width) return@forEachIndexed
                drawRoundRect(Studio.Click.copy(alpha = 0.45f), Offset(x + 1, 2f), Size(max(2f, to - x - 2), size.height - 4), CornerRadius(4.dp.toPx()))
                label(m, c.chord.name, Offset(max(x, 0f) + 5.dp.toPx(), 4.dp.toPx()), to - max(x, 0f) - 6.dp.toPx(), style, Studio.Text)
            }
        }
    }
    editing?.let { beat -> ChordDialog(vm, beat) { editing = null } }
    if (writing) ProgressionDialog(vm) { writing = false }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChordDialog(vm: DawViewModel, at: Double, onClose: () -> Unit) {
    val bars = vm.project.bars; val bar = bars.down(at); val signature = bars.signature(at)
    val old = vm.project.chords.find { abs(it.beat - at) < 1e-6 }
    var chord by remember { mutableStateOf(old?.chord ?: vm.project.chordAt(at)) }
    var beat by remember { mutableStateOf(at) }
    val chips = @Composable { content: @Composable () -> Unit -> FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) { content() } }
    AlertDialog(
        onClose, title = { Text("${chord.name} in bar ${bars.bar(at) + 1}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                chips { PitchNames.forEachIndexed { i, n -> TextToggle(n, "Root $n", chord.root == i, { chord = chord.copy(root = i) }, height = 38.dp) } }
                HorizontalDivider(color = Studio.Line)
                chips { ChordType.entries.forEach { t -> TextToggle(t.label, "Chord type ${t.label}", chord.type == t, { chord = chord.copy(type = t) }, height = 38.dp) } }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Choice("Bass note", "Bass: ${chord.bass?.let { PitchNames[it] } ?: "root"}", listOf<Pair<String, Int?>>("Root" to null) + PitchNames.mapIndexed { i, n -> n to i }) { b -> chord = chord.copy(bass = b) }
                    val beats = (0 until signature.numerator).map { "Beat ${it + 1}" to bar + it * signature.beatLength }
                    Choice("Starts on", beats.find { abs(it.second - beat) < 1e-6 }?.first ?: "Between beats", beats) { beat = it }
                }
            }
        },
        confirmButton = { TextButton({ onClose(); vm.edit { p -> (if (old != null) p.setChord(at, null) else p).setChord(beat, chord) } }) { Text("Set") } },
        dismissButton = {
            if (old != null) TextButton({ onClose(); vm.edit { it.setChord(at, null) } }) { Text("Delete", color = Studio.Record) }
            TextButton(onClose) { Text("Cancel") }
        },
    )
}

@Composable
private fun ProgressionDialog(vm: DawViewModel, onClose: () -> Unit) {
    var progression by remember { mutableStateOf(Progressions[0]) }
    var key by remember { mutableIntStateOf(0) }
    var count by remember { mutableIntStateOf(8) }
    val from = remember { vm.project.bars.bar(max(0.0, vm.live.beat)) }
    AlertDialog(
        onClose, title = { Text("Write chords") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("One chord a bar from the playhead, bar ${from + 1}. Tap the chord track to change single chords.", color = Studio.Dim)
                ProgressionChoice(progression, key, { progression = it }, { key = it })
                Choice("Length", "$count bars", listOf(4, 8, 12, 16, 24, 32, 64).map { "$it bars" to it }) { count = it }
            }
        },
        confirmButton = { TextButton({ onClose(); vm.edit { it.writeProgression(progression, key, from, count) } }) { Text("Write") } },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProgressionChoice(progression: Progression, key: Int, onProgression: (Progression) -> Unit, onKey: (Int) -> Unit) =
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Choice("Key", "Key of ${PitchNames[key]}", PitchNames.mapIndexed { i, n -> n to i }, onKey)
        Choice("Progression", progression.name, Progressions.map { it.name to it }, onProgression)
    }
