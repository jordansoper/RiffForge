package com.riffforge.ui

import com.riffforge.platform.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.riffforge.R
import com.riffforge.model.StackKind
import com.riffforge.ui.theme.Studio

@Composable
fun ProjectMenu(vm: DawViewModel) {
    var open by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var projects by remember { mutableStateOf(false) }
    var audio by remember { mutableStateOf(false) }
    var folder by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf(false) }
    var clock by remember { mutableStateOf(false) }
    var click by remember { mutableStateOf(false) }
    var versions by remember { mutableStateOf(false) }
    val saveFile = rememberSave(FileKind.Project, vm::saveProjectFile)
    Box {
        StudioButton(R.drawable.ic_more, "Project menu", { open = true }, size = 32.dp)
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem({ Text("Projects") }, { open = false; projects = true })
            DropdownMenuItem({ Text("Versions…") }, { open = false; versions = true })
            DropdownMenuItem({ Text("Share with a device…") }, { open = false; vm.sharing = true })
            DropdownMenuItem({ Text("Loop library…") }, { open = false; vm.loops = LoopDesk() })
            DropdownMenuItem({ Text("New folder…") }, { open = false; folder = true }, enabled = vm.project.tracks.isNotEmpty())
            DropdownMenuItem({ Text(if (vm.showChords) "Hide chord track" else "Show chord track") }, { open = false; vm.showChords = !vm.showChords })
            DropdownMenuItem({ Text("Keep what was just played") }, { open = false; vm.keepPlayed() }, enabled = vm.canKeep && !vm.recording)
            DropdownMenuItem({ Text("${if (vm.midiTakes) "✓ " else ""}Record MIDI as takes") }, { vm.toggleMidiTakes() })
            DropdownMenuItem({ Text("${if (vm.project.punchOn) "✓ " else ""}Punch recording") }, { open = false; vm.edit { it.copy(punchOn = !it.punchOn) } })
            DropdownMenuItem({ Text("Save as a file…") }, { open = false; saveFile(vm.projectFileName) })
            DropdownMenuItem({ Text("Export audio") }, { open = false; audio = true }, enabled = vm.project.end > 0)
            DropdownMenuItem({ Text("Export MIDI") }, { open = false; exporting = true }, enabled = vm.project.tracks.any { t -> t.regions.any { it.notes.isNotEmpty() } })
            HorizontalDivider()
            DropdownMenuItem({ Text("Metronome…") }, { open = false; click = true })
            DropdownMenuItem({ Text("MIDI learn") }, { open = false; vm.learn.listen(true) })
            DropdownMenuItem({ Text("MIDI clock…") }, { open = false; clock = true })
            PlatformMenu { open = false }
            DropdownMenuItem({ Text("Settings") }, { open = false; settings = true })
        }
    }
    // Always composed: the save dialog's result must have somewhere to return to.
    ExportDialog(vm, exporting) { exporting = false }
    ExportAudioDialog(vm, audio) { audio = false }
    if (projects) ProjectsDialog(vm) { projects = false }
    if (folder) StackDialog(vm, null, StackKind.Folder) { folder = false }
    if (click) ClickDialog(vm) { click = false }
    if (versions) VersionsDialog(vm) { versions = false }
    if (clock) ClockDialog(vm) { clock = false }
    if (settings) SettingsDialog { settings = false }
}

@Composable
private fun ExportDialog(vm: DawViewModel, visible: Boolean, onClose: () -> Unit) {
    val toast = rememberToast()
    var split by rememberSaveable { mutableStateOf(false) }
    val save = rememberSave(FileKind.Midi) { vm.exportMidi(it, split, done = toast) }
    if (!visible) return
    AlertDialog(
        onClose, title = { Text("Export MIDI") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Saves every track with its notes, tempo, time signature, volume and pan. Bends, slides and vibrato become pitch bend with a range of 24 semitones, so set your synth to match.")
                Row(Modifier.fillMaxWidth().toggleable(split, role = Role.Switch) { split = it }, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Separate techniques")
                        Text(
                            "Puts palm mutes, harmonics, scrapes and dead notes on their own MIDI tracks. When off, they export as normal notes.",
                            style = MaterialTheme.typography.bodySmall, color = Studio.Dim,
                        )
                    }
                    Switch(split, null)
                }
            }
        },
        confirmButton = { TextButton({ onClose(); save("${vm.project.name.replace(Regex("[^\\w -]"), "_")}.mid") }) { Text("Save") } },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}

@Composable
internal fun LicencesDialog(onClose: () -> Unit) {
    val assets = rememberHost()
    val lines = remember { assets.assets("").filter { it.startsWith("licences") }.sortedByDescending { it == "licences.txt" }.flatMap { f -> assets.open(f).bufferedReader().use { it.readText() }.split("\n\n") } }
    AlertDialog(
        onClose, title = { Text("Open-source licences") },
        text = { LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) { items(lines) { Text(it, style = MaterialTheme.typography.bodySmall) } } },
        confirmButton = { TextButton(onClose) { Text("Close") } },
    )
}
