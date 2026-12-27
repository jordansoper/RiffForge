package com.riffforge.ui

import com.riffforge.platform.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.riffforge.audio.AudioController
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio

/** Returns a function that runs an action once the app may use the microphone, asking if needed. */
@Composable
fun rememberMicrophone(vm: DawViewModel): (() -> Unit) -> Unit = rememberMicrophoneAccess { vm.message = it }

/** What the note editors show for channels that have no notes. */
@Composable
fun NoNotes(vm: DawViewModel, track: Track, modifier: Modifier = Modifier) {
    if (track.instrument == Instrument.Audio) AudioInput(vm, track, modifier)
    else EmptyHint("${track.name} is a mixer channel, so it has no notes. Its effects are under Plug-ins.", modifier)
}

@Composable
fun AudioInput(vm: DawViewModel, track: Track, modifier: Modifier = Modifier) {
    val microphone = rememberMicrophone(vm)
    val on = track.id in vm.monitored
    var choosing by remember { mutableStateOf(false) }
    Column(modifier.fillMaxSize().background(Studio.Window).padding(20.dp), Arrangement.spacedBy(12.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Text("Plug in a guitar interface or use the microphone, then press Record.", textAlign = TextAlign.Center)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            InputChoice(vm, track)
            val armed = track.id in vm.armed
            TextToggle(if (armed) "Armed" else "Arm", "Record on ${track.name} whichever track is selected", armed, { vm.arm(track.id) }, active = Studio.Record, height = 44.dp, padding = 14.dp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextToggle(if (on) "Listening to input" else "Listen to input", "Hear the input through ${track.name}'s plug-ins", on, { if (on) vm.monitor(track.id, false) else microphone { vm.monitor(track.id) } }, active = Studio.Cycle, height = 44.dp, padding = 14.dp)
            if (vm.region?.clip != null) TextToggle("‹ Region", "Show the region", false, { vm.showInput = false }, height = 44.dp, padding = 14.dp)
            TextToggle("Add audio file", "Add an audio file to ${track.name}", false, { choosing = true }, height = 44.dp, padding = 14.dp)
        }
        Text(
            if (vm.busy) "Working…" else "Use headphones while listening: through the speaker the microphone will feed back, loudly with a high-gain amp. Recordings are dry, so you can change plug-ins afterwards.",
            Modifier.widthIn(max = 460.dp), color = Studio.Dim, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium,
        )
        vm.stats?.takeIf { it.input }?.let { s ->
            val total = listOfNotNull(s.latencyMs, s.inputLatencyMs).takeIf { it.size == 2 }?.sum()
            Text(if (total != null) "Round trip about %.0f ms".format(total) else "Input open", color = Studio.Dim, style = MaterialTheme.typography.labelMedium)
        }
    }
    if (choosing) AudioPicker(vm, "Add audio", null, { choosing = false }) { vm.placeAudio(it!!) }
}

/** What a track is recorded from. */
@Composable
private fun InputChoice(vm: DawViewModel, track: Track) {
    var open by remember { mutableStateOf(false) }
    var choices by remember { mutableStateOf(emptyList<AudioInput>()) }
    LaunchedEffect(open) { if (open) choices = vm.inputs().choices }
    Box {
        TextToggle("${track.input.label} ▾", "Input of ${track.name}: ${track.input.label}", false, { open = true }, height = 44.dp, padding = 14.dp)
        DropdownMenu(open, { open = false }) {
            // One that is not plugged in now may be the right one later.
            (choices + track.input).distinct().forEach { i ->
                MenuItem((if (i == track.input) "✓ " else "") + i.label + if (choices.isNotEmpty() && i !in choices) " (not there)" else "") { open = false; vm.setTrack(null, track.id) { it.copy(input = i) } }
            }
        }
    }
}

/** Chooses a file from the library, or imports one. [current] can be cleared, which gives null. */
@Composable
fun AudioPicker(vm: DawViewModel, title: String, current: String?, onClose: () -> Unit, onChosen: (String?) -> Unit) {
    val pick = rememberOpen(FileKind.Audio) { onClose(); vm.importAudio(it, onChosen) }
    val files = remember { vm.audio.list() }
    AlertDialog(
        onClose, title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton({ pick() }) { Text("Import a file") }
                if (files.isEmpty()) Text("Recordings and imported files will be listed here.", color = Studio.Dim)
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(files) { f -> TextButton({ onClose(); onChosen(f) }, Modifier.fillMaxWidth()) { Text(f.removeSuffix(".wav"), Modifier.fillMaxWidth(), color = if (f == current) Studio.Accent else Studio.Text) } }
                }
            }
        },
        confirmButton = { TextButton(onClose) { Text("Cancel") } },
        dismissButton = { if (current != null) TextButton({ onClose(); onChosen(null) }) { Text("Remove") } },
    )
}
