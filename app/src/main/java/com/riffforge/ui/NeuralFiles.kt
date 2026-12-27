package com.riffforge.ui

import com.riffforge.platform.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.riffforge.audio.AudioController
import com.riffforge.audio.AudioController.NeuralFile
import com.riffforge.model.EffectSlot
import com.riffforge.model.Track
import com.riffforge.storage.CaptureInfo
import com.riffforge.storage.extension
import com.riffforge.ui.theme.Studio
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/** Picks the amp capture and cabinet impulse response for a Neural Amp. */
@Composable
fun NeuralFiles(vm: DawViewModel, track: Track, slot: EffectSlot) {
    val errors by AudioController.neuralErrors.collectAsState()
    var failure by remember(track.id) { mutableStateOf<String?>(null) }
    val info by produceState<CaptureInfo?>(null, slot.capture) {
        value = slot.capture?.let { withContext(Dispatchers.IO) { runCatching { vm.captures.info(it) }.getOrNull() } }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FileRow(vm, track, NeuralFile.Capture, "Capture", slot.capture) { failure = it }
        info?.summary?.takeIf { it.isNotEmpty() }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Studio.Dim) }
        FileRow(vm, track, NeuralFile.Impulse, "Cab IR", slot.impulse) { failure = it }
        val rate = info?.sampleRate
        val problem = failure ?: errors[track.slot to NeuralFile.Capture] ?: errors[track.slot to NeuralFile.Impulse]
        if (problem != null) Text(problem, style = MaterialTheme.typography.bodySmall, color = Studio.Record)
        else if (rate != null && abs(rate - 48000) > 1) {
            Text("Captured at ${"%.1f".format(rate / 1000)} kHz. RiffForge runs at 48 kHz, so its tone will shift slightly.", style = MaterialTheme.typography.bodySmall, color = Studio.Cycle)
        }
    }
}

/** The room of the convolution reverb. */
@Composable
fun RoomFile(vm: DawViewModel, track: Track, slot: EffectSlot) {
    val errors by AudioController.neuralErrors.collectAsState()
    var failure by remember(track.id) { mutableStateOf<String?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FileRow(vm, track, NeuralFile.Space, "Room", slot.impulse) { failure = it }
        (failure ?: errors[track.slot to NeuralFile.Space])?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Studio.Record) }
            ?: Hint("Import a WAV recording of a room, a plate or anything else that rings: an impulse response.")
    }
}

@Composable
private fun FileRow(vm: DawViewModel, track: Track, kind: NeuralFile, label: String, current: String?, onResult: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // The picker can outlive a track change, so remember who asked.
    var target by remember { mutableLongStateOf(track.id) }
    // Neither format has a dependable MIME type; the library checks the contents.
    val pick = rememberOpen(if (kind == NeuralFile.Capture) FileKind.Capture else FileKind.Impulse) { vm.importNeural(it, kind, target, onResult) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(68.dp), style = MaterialTheme.typography.labelMedium, color = Studio.Dim)
        Box(Modifier.weight(1f, fill = false)) {
            TextToggle(current?.removeSuffix(kind.extension) ?: "None", "$label: ${current ?: "none"}", false, { open = true }, height = 36.dp)
            DropdownMenu(open, { open = false }) {
                DropdownMenuItem({ Text("Import ${kind.extension} file") }, { open = false; onResult(null); target = track.id; pick() })
                HorizontalDivider()
                remember(open) { vm.captures.list(kind) }.forEach { name ->
                    DropdownMenuItem({ Text(name.removeSuffix(kind.extension)) }, {
                        open = false; onResult(null)
                        val id = track.id
                        scope.launch {
                            val info = if (kind == NeuralFile.Capture) withContext(Dispatchers.IO) { runCatching { vm.captures.info(name) }.getOrNull() } else null
                            vm.chooseNeural(id, kind, name, info)
                        }
                    })
                }
                if (current != null) DropdownMenuItem({ Text("None") }, { open = false; onResult(null); vm.chooseNeural(track.id, kind, null, null) })
            }
        }
    }
}
