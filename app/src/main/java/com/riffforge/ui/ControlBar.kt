package com.riffforge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.riffforge.R
import com.riffforge.model.Instrument
import com.riffforge.model.MidiDoes
import com.riffforge.model.MidiTarget
import com.riffforge.model.TimeSignature
import com.riffforge.ui.theme.Studio
import kotlin.math.max

@Composable
fun ControlBar(vm: DawViewModel, compact: Boolean, roomy: Boolean) {
    val microphone = rememberMicrophone(vm)
    // Folded, they only just fit side by side.
    val size = if (compact) 36.dp else 40.dp; val gap = if (compact) 3.dp else 4.dp
    val transport = @Composable {
        Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
            StudioButton(R.drawable.ic_to_start, "Go to start", { vm.press(MidiTarget(MidiDoes.ToStart)) }, size = size)
            StudioButton(if (vm.live.playing) R.drawable.ic_stop else R.drawable.ic_play, if (vm.live.playing) "Stop" else "Play", { vm.press(MidiTarget(MidiDoes.Play)) }, on = vm.live.playing, active = Studio.Play, size = size)
            StudioButton(R.drawable.ic_record, "Record", { if (vm.recordsAudio.isNotEmpty() && !vm.recording && vm.cellTake == null && !vm.learn.on) microphone(vm::toggleRecord) else vm.press(MidiTarget(MidiDoes.Record)) }, on = vm.recording || vm.cellTake != null, active = Studio.Record, size = size)
            // Folded, this is in the project menu, and above the keys.
            if (roomy) StudioButton(R.drawable.ic_keep, "Keep what was just played", { vm.press(MidiTarget(MidiDoes.Keep)) }, enabled = (vm.canKeep || vm.learn.on) && !vm.recording, size = size)
            StudioButton(R.drawable.ic_cycle, "Cycle", { vm.press(MidiTarget(MidiDoes.Cycle)) }, on = vm.project.loopOn, active = Studio.Cycle, size = size)
            // Folded, there is no room for this: it is in the project menu.
            if (!compact) StudioButton(R.drawable.ic_punch, "Punch recording", { vm.edit { it.copy(punchOn = !it.punchOn) } }, on = vm.project.punchOn, active = Studio.Record, size = size)
            StudioButton(R.drawable.ic_pointer, "Select regions", vm::togglePointer, on = vm.picked != null, size = size)
            // Without the room, this is in the region menu.
            if (roomy) StudioButton(R.drawable.ic_scissors, "Scissors", vm::toggleScissors, on = vm.scissors, size = size)
        }
    }
    val tools = @Composable {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            var settings by remember { mutableStateOf(false) }
            StudioButton(R.drawable.ic_metronome, "Metronome", { vm.press(MidiTarget(MidiDoes.Click)) }, on = vm.metronome, active = Studio.Click, size = size, onHold = { settings = true })
            if (settings) ClickDialog(vm) { settings = false }
            TextToggle("1234", "Count-in", vm.countIn, { vm.countIn = !vm.countIn }, active = Studio.Click, height = 40.dp)
            NamedButton(R.drawable.ic_undo, "Undo", vm.canUndo, vm::undo)
            NamedButton(R.drawable.ic_redo, "Redo", vm.canRedo, vm::redo)
        }
    }
    if (compact) Column(Modifier.fillMaxWidth().background(Studio.Panel).padding(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Lcd(vm, Modifier.fillMaxWidth())
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { transport(); tools() }
    } else Row(
        Modifier.fillMaxWidth().background(Studio.Panel).padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
    ) { transport(); Lcd(vm, Modifier.weight(1f, fill = false).padding(horizontal = 8.dp).widthIn(max = 420.dp)); tools() }
}

@Composable
private fun Lcd(vm: DawViewModel, modifier: Modifier) {
    var tempo by remember { mutableStateOf(false) }
    var meter by remember { mutableStateOf(false) }
    var key by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf(false) }
    val p = vm.project
    Row(
        modifier.height(44.dp).clip(RoundedCornerShape(8.dp)).background(Studio.Lcd),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        Position(vm, Modifier.weight(1.5f))
        val here by remember(p) { derivedStateOf { p.tempo.bpm(vm.live.beat) to p.bars.signature(vm.live.beat) } }
        Cell("${here.first}", if (vm.clockIn.present) "MIDI CLOCK" else "TEMPO", "Tempo ${here.first}", Modifier.weight(1f)) { tempo = true }
        Box(Modifier.weight(1f)) {
            Cell("${here.second}", "TIME", "Time signature ${here.second}", Modifier.fillMaxWidth()) { meter = true }
            DropdownMenu(meter, { meter = false }) {
                if (p.meterChanges.isNotEmpty()) DropdownMenuItem({ Text("At the start of the song") }, {}, enabled = false)
                TimeSignature.Presets.forEach { DropdownMenuItem({ Text(it.toString()) }, { meter = false; vm.edit { p -> p.copy(timeSignature = it) } }) }
            }
        }
        Cell(p.key?.short ?: "–", "KEY", p.key?.let { "Key ${it.name}" } ?: "Key of the song", Modifier.weight(1f)) { key = true }
        Box(Modifier.weight(1f)) {
            Cell(vm.stats?.latencyMs?.let { "%.0f ms".format(it) } ?: "–", "LATENCY", "Audio status", Modifier.fillMaxWidth()) { status = true }
            DropdownMenu(status, { status = false }) { AudioStatus(vm) }
        }
    }
    if (key) KeyDialog(vm) { key = false }
    if (tempo) TempoDialog(p.bpm, p.tempoChanges.isNotEmpty(), { tempo = false }) { bpm -> vm.edit { it.copy(bpm = bpm) } }
}

/** Alone in its own scope, because it recomposes on every sixteenth while playing. */
@Composable
private fun Position(vm: DawViewModel, modifier: Modifier) {
    val bars = vm.project.bars
    val text by remember(bars) {
        derivedStateOf {
            val b = vm.live.beat + 1e-6
            val p = bars.position(b)
            "%d  %d  %d".format(if (p.bar < 0) p.bar else p.bar + 1, p.beat + 1, (p.rest / 0.25).toInt() + 1)
        }
    }
    Cell(text, "BAR  BEAT  DIV", "Position", modifier, big = true) {}
}

@Composable
private fun Cell(value: String, caption: String, description: String, modifier: Modifier, big: Boolean = false, onClick: () -> Unit) {
  val tip = rememberTip(tipFor(description))
  Column(
    modifier.fillMaxHeight().tip(tip).clickable(enabled = !big, onClick = onClick).semantics { contentDescription = description },
    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
) {
    TipBubble(tip)
    Text(value, color = Studio.LcdText, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Medium, fontSize = if (big) 18.sp else 15.sp, lineHeight = 20.sp, maxLines = 1)
    Text(caption, color = Studio.LcdText.copy(alpha = 0.6f), fontSize = 9.sp, lineHeight = 11.sp, maxLines = 1)
  }
}

/** What the device actually granted, which can differ from what we asked for. */
@Composable
private fun AudioStatus(vm: DawViewModel) = Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
    val keyboards by vm.midiDevices.collectAsState()
    Text(if (keyboards.isEmpty()) "No MIDI keyboard connected" else "MIDI: ${keyboards.values.joinToString()}", color = Studio.Dim)
    val s = vm.stats
    if (s == null) { Text("The audio stream is not running."); return@Column }
    Text(listOfNotNull(if (s.exclusive) "Exclusive" else "Shared", "MMAP".takeIf { s.mmap }, if (s.lowLatency) "Low latency" else "Normal latency").joinToString(" · "))
    Text("${s.sampleRate} Hz, burst ${s.framesPerBurst}, buffer ${s.bufferFrames}", color = Studio.Dim)
    Text("Peak load: ${(s.load * 100).toInt()}%", color = if (s.load > 0.8) Studio.Record else Studio.Dim)
    Text("Underruns: ${s.xRuns}", color = Studio.Dim)
    if (s.starved > 0) Text("Audio read too late: ${s.starved}", color = Studio.Record)
}

@Composable
private fun TempoDialog(bpm: Int, changes: Boolean, onClose: () -> Unit, onDone: (Int) -> Unit) {
    var text by remember { mutableStateOf("$bpm") }
    val taps = remember { mutableListOf<Long>() }
    val value = text.toIntOrNull()?.takeIf { it in 20..400 }
    AlertDialog(
        onClose, modifier = Modifier.wideDialog(), properties = WideDialog, title = { Text(if (changes) "Tempo at the start" else "Tempo") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    text, { text = it.filter(Char::isDigit).take(3) }, singleLine = true, isError = value == null, suffix = { Text("BPM") },
                    supportingText = { Text("20 to 400") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                FilledTonalButton({
                    val now = System.currentTimeMillis()
                    if (taps.isNotEmpty() && now - taps.last() > 2000) taps.clear()
                    taps += now
                    if (taps.size > 8) taps.removeAt(0)
                    if (taps.size > 1) text = "${(60000.0 * (taps.size - 1) / max(1L, taps.last() - taps.first())).toInt().coerceIn(20, 400)}"
                }) { Text("Tap tempo") }
            }
        },
        confirmButton = { TextButton({ onClose(); value?.let(onDone) }, enabled = value != null) { Text("Set") } },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}
