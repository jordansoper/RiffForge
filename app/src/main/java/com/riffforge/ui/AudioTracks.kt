package com.riffforge.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.riffforge.audio.AudioController
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio

/** Returns a function that runs an action once the app may use the microphone, asking if needed. */
@Composable
fun rememberMicrophone(vm: DawViewModel): (() -> Unit) -> Unit {
    val context = LocalContext.current
    var waiting by remember { mutableStateOf<(() -> Unit)?>(null) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) waiting?.invoke() else vm.message = "RiffForge needs microphone access to record. You can allow it in Android's settings."
        waiting = null
    }
    return { action ->
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) action()
        else { waiting = action; ask.launch(Manifest.permission.RECORD_AUDIO) }
    }
}

/** What the note editors show for channels that have no notes. */
@Composable
fun NoNotes(vm: DawViewModel, track: Track, modifier: Modifier = Modifier) {
    if (track.instrument == Instrument.Audio) AudioInput(vm, track, modifier)
    else EmptyHint("${track.name} is a mixer channel, so it has no notes. Its effects are under Plug-ins.", modifier)
}

@Composable
fun AudioInput(vm: DawViewModel, track: Track, modifier: Modifier = Modifier) {
    val microphone = rememberMicrophone(vm)
    val on = vm.monitored == track.id
    var choosing by remember { mutableStateOf(false) }
    Column(modifier.fillMaxSize().background(Studio.Window).padding(20.dp), Arrangement.spacedBy(12.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Text("Plug in a guitar interface or use the microphone, then press Record.", textAlign = TextAlign.Center)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextToggle(if (on) "Listening to input" else "Listen to input", "Hear the input through ${track.name}'s plug-ins", on, { if (on) vm.monitor(null) else microphone { vm.monitor(track.id) } }, active = Studio.Cycle, height = 44.dp, padding = 14.dp)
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

/** Chooses a file from the library, or imports one. [current] can be cleared, which gives null. */
@Composable
fun AudioPicker(vm: DawViewModel, title: String, current: String?, onClose: () -> Unit, onChosen: (String?) -> Unit) {
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) { onClose(); vm.importAudio(uri, onChosen) } }
    val files = remember { vm.audio.list() }
    AlertDialog(
        onClose, title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton({ pick.launch(arrayOf("audio/*", "application/ogg")) }) { Text("Import a file") }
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

/** Which file each drum plays. */
@Composable
fun SamplesDialog(vm: DawViewModel, track: Track, onClose: () -> Unit) {
    val errors by AudioController.audioErrors.collectAsState()
    var note by remember { mutableStateOf<Int?>(null) }
    AlertDialog(
        onClose, title = { Text("Drum samples") },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                item { Text("Swap any drum for a sample of your own.", color = Studio.Dim) }
                items(DrumNames.keys.toList()) { n ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(DrumNames.getValue(n), Modifier.width(92.dp))
                        TextToggle(track.samples[n]?.removeSuffix(".wav") ?: "Built-in", "Sample for ${DrumNames.getValue(n)}", track.samples[n] != null, { note = n }, height = 36.dp)
                    }
                    track.samples[n]?.let { errors[it] }?.let { Text(it, color = Studio.Record, style = MaterialTheme.typography.bodySmall) }
                }
            }
        },
        confirmButton = { TextButton(onClose) { Text("Done") } },
    )
    note?.let { n -> AudioPicker(vm, DrumNames.getValue(n), track.samples[n], { note = null }) { vm.setSample(track.id, n, it) } }
}
