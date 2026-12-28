package com.riffforge.ui

import com.riffforge.platform.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.riffforge.R
import com.riffforge.model.*
import com.riffforge.storage.ProjectEntry
import com.riffforge.ui.theme.Studio

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProjectsDialog(vm: DawViewModel, onClose: () -> Unit) {
    var deleting by remember { mutableStateOf<ProjectEntry?>(null) }
    var renaming by remember { mutableStateOf<ProjectEntry?>(null) }
    val pickMidi = rememberOpen(FileKind.Midi) { onClose(); vm.importMidiFile(it) }
    val pickFile = rememberOpen(FileKind.Project) { onClose(); vm.openProjectFile(it) }
    val pickFolder = rememberFolder(vm.copiesIn) { onClose(); vm.restoreFrom(it) }
    var fromTemplate by remember { mutableStateOf(false) }
    var asTemplate by remember { mutableStateOf(false) }
    var logic by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { vm.listProjects() }
    AlertDialog(
        onClose, title = { Text("Projects") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextToggle("New", "New project", false, { onClose(); vm.newProject() }, height = 36.dp, padding = 12.dp)
                    Box {
                        var open by remember { mutableStateOf(false) }
                        TextToggle("New from ▾", "New project from", false, { open = true }, height = 36.dp, padding = 12.dp)
                        DropdownMenu(open, { open = false }) {
                            MenuItem("Template…") { open = false; fromTemplate = true }
                            MenuItem("Demo song") { open = false; onClose(); vm.newDemo() }
                            MenuItem("MIDI file…") { open = false; pickMidi() }
                            MenuItem("Logic Pro project…") { open = false; logic = true }
                        }
                    }
                    TextToggle("Open file", "Open a project file", false, { pickFile() }, height = 36.dp, padding = 12.dp)
                    if (vm.copiesIn != null) TextToggle("Restore…", "Restore projects from a folder", false, { pickFolder() }, height = 36.dp, padding = 12.dp)
                }
                LazyColumn(Modifier.heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(vm.projects, { it.id }) { p ->
                        val open = p.id == vm.currentProjectId
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(if (open) Studio.Accent.copy(alpha = 0.25f) else Studio.Panel)
                                .clickable { onClose(); vm.openProject(p.id) }.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(p.name, color = Studio.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(if (open) "Open now" else timeAgo(p.modified), style = MaterialTheme.typography.bodySmall, color = Studio.Dim)
                            }
                            if (open) Box {
                                var more by remember { mutableStateOf(false) }
                                StudioButton(R.drawable.ic_more, "More for this project", { more = true }, size = 36.dp)
                                DropdownMenu(more, { more = false }) {
                                    MenuItem("Duplicate") { more = false; onClose(); vm.duplicateProject() }
                                    MenuItem("Save as template…") { more = false; asTemplate = true }
                                }
                            }
                            StudioButton(R.drawable.ic_pencil, "Rename ${p.name}", { renaming = p }, size = 36.dp)
                            StudioButton(R.drawable.ic_delete, "Delete ${p.name}", { deleting = p }, size = 36.dp)
                        }
                    }
                }
                vm.copiesIn?.let { where ->
                    val trouble = vm.copyTrouble
                    Text(
                        if (vm.copying) "Copying what has changed to $where…" else trouble ?: "Every project is also kept in $where, which stays if the app is uninstalled. Restore brings them back from there.",
                        style = MaterialTheme.typography.bodySmall, color = if (trouble != null && !vm.copying) Studio.Cycle else Studio.Dim,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClose) { Text("Close") } },
    )
    if (logic) LogicDialog({ logic = false }) { logic = false; onClose(); vm.openLogic(it) }
    if (fromTemplate) TemplatesDialog(vm, { fromTemplate = false }) { fromTemplate = false; onClose() }
    if (asTemplate) SaveTemplateDialog(vm) { asTemplate = false }
    renaming?.let { p -> NameDialog("Rename project", p.name, { renaming = null }) { vm.renameProject(it, p.id) } }
    deleting?.let { p ->
        AlertDialog(
            { deleting = null }, title = { Text("Delete “${p.name}”?") },
            text = { Text("The project goes for good${if (vm.copiesIn != null) ", with its copy in ${vm.copiesIn}" else ""}, along with recordings and imported audio that no other project uses.") },
            confirmButton = { TextButton({ deleting = null; vm.deleteProject(p.id) }) { Text("Delete", color = Studio.Record) } },
            dismissButton = { TextButton({ deleting = null }) { Text("Cancel") } },
        )
    }
}

/** Logic's projects are folders, which only macOS shows as files, so there are two ways to choose one. */
@Composable
private fun LogicDialog(onClose: () -> Unit, onChosen: (FileRef) -> Unit) {
    val file = rememberOpen(FileKind.Logic, onChosen); val folder = rememberFolder(null, onChosen)
    AlertDialog(
        onClose, title = { Text("Open a Logic Pro project") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Tracks, MIDI and audio regions, tempo, time signatures, markers and mixer levels come into a new project. The Logic project stays as it is.")
                Text("Choose a .logicx folder, the folder it is in, or a zip file of it. On a Mac, a .logicx project is chosen as a file.", style = MaterialTheme.typography.bodySmall, color = Studio.Dim)
            }
        },
        confirmButton = { Row { TextButton({ file() }) { Text("Choose file") }; TextButton({ folder() }) { Text("Choose folder") } } },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}

/** What the user should know about a project that came from Logic. */
@Composable
fun LogicReport(vm: DawViewModel) {
    val r = vm.fromLogic ?: return
    AlertDialog(
        { vm.fromLogic = null }, title = { Text("“${r.project.name}” is open") },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item { Text("${r.project.tracks.size} track${if (r.project.tracks.size == 1) "" else "s"} came in from Logic Pro. Some things are different here:") }
                items(r.notes) { Text("• $it", style = MaterialTheme.typography.bodySmall, color = Studio.Dim) }
            }
        },
        confirmButton = { TextButton({ vm.fromLogic = null }) { Text("OK") } },
    )
}

/** Starts a project from one of the app's templates or the player's own. */
@Composable
private fun TemplatesDialog(vm: DawViewModel, onClose: () -> Unit, onDone: () -> Unit) {
    var deleting by remember { mutableStateOf<ProjectEntry?>(null) }
    LaunchedEffect(Unit) { vm.listTemplates() }
    @Composable fun Line(name: String, about: String, onDelete: (() -> Unit)? = null, onClick: () -> Unit) = Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Studio.Panel).clickable(onClick = onClick).padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis); Text(about, style = MaterialTheme.typography.bodySmall, color = Studio.Dim) }
        if (onDelete != null) StudioButton(R.drawable.ic_delete, "Delete the template $name", onDelete, size = 36.dp)
    }
    AlertDialog(
        onClose, title = { Text("New from template") },
        text = {
            LazyColumn(Modifier.heightIn(max = 460.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(vm.templates, { it.id }) { t -> Line(t.name, "Yours, saved ${timeAgo(t.modified).replaceFirstChar { it.lowercase() }}", { deleting = t }) { onDone(); vm.newFromTemplate(t.id) } }
                items(Starters, { it.name }) { s -> Line(s.name, s.about) { onDone(); vm.newProject(s.build()) } }
            }
        },
        confirmButton = { TextButton(onClose) { Text("Cancel") } },
    )
    deleting?.let { t ->
        AlertDialog(
            { deleting = null }, title = { Text("Delete the template “${t.name}”?") }, text = { Text("Projects made from it stay as they are.") },
            confirmButton = { TextButton({ deleting = null; vm.deleteTemplate(t.id) }) { Text("Delete", color = Studio.Record) } },
            dismissButton = { TextButton({ deleting = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun SaveTemplateDialog(vm: DawViewModel, onClose: () -> Unit) {
    var name by remember { mutableStateOf(vm.project.name) }
    var regions by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { vm.listTemplates() }
    AlertDialog(
        onClose, modifier = Modifier.wideDialog(), properties = WideDialog, title = { Text("Save as template") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(name, { name = it.take(60) }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
                Row(Modifier.fillMaxWidth().toggleable(regions, role = Role.Switch) { regions = it }, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("With what is in the tracks")
                        Text("Regions, cells, automation, chords and markers. When off, only tracks, sounds, mixer and tempo are kept.", style = MaterialTheme.typography.bodySmall, color = Studio.Dim)
                    }
                    Switch(regions, null)
                }
                if (vm.templates.any { it.name.equals(name.trim(), true) }) Text("Replaces your template of that name.", color = Studio.Cycle, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton({ onClose(); vm.saveTemplate(name.trim(), regions) }, enabled = name.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}

/** While a project file is written or read. */
@Composable
fun FilingProgress(vm: DawViewModel) {
    val what = vm.filing ?: return
    KeepAwake()
    AlertDialog({}, title = { Text(what) }, text = { LinearProgressIndicator(Modifier.fillMaxWidth()) }, confirmButton = {})
}

@Composable
fun NameDialog(title: String, name: String, onClose: () -> Unit, done: String = "Rename", onDone: (String) -> Unit) {
    var text by remember { mutableStateOf(name) }
    AlertDialog(
        onClose, modifier = Modifier.wideDialog(), properties = WideDialog, title = { Text(title) }, text = { OutlinedTextField(text, { text = it.take(60) }, singleLine = true) },
        confirmButton = { TextButton({ onClose(); onDone(text.trim()) }, enabled = text.isNotBlank()) { Text(done) } },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}

/** How far an export or bounce has got. */
@Composable
fun ExportProgress(vm: DawViewModel) {
    val job = vm.export ?: return
    val progress by produceState(0f, job) { while (true) { value = job.progress; kotlinx.coroutines.delay(100) } }
    AlertDialog(
        {}, title = { Text("Making the audio") }, text = { LinearProgressIndicator({ progress }, Modifier.fillMaxWidth()) },
        confirmButton = { TextButton(job::cancel) { Text("Cancel") } },
    )
}

/** Exporting the mix or its parts: what to save. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExportAudioDialog(vm: DawViewModel, visible: Boolean, onClose: () -> Unit) {
    var cycle by remember { mutableStateOf(false) }
    var bits by remember { mutableIntStateOf(24) }
    var parts by remember { mutableStateOf<StemKind?>(null) }
    // The save dialog may outlive this screen, but what was asked for must not change under it.
    val save = rememberSave(FileKind.Wav) { vm.exportAudio(it, cycle, bits) }
    val folder = rememberFolder { vm.exportStems(it, parts ?: StemKind.Tracks, cycle, bits) }
    if (!visible) return
    AlertDialog(
        onClose, title = { Text("Export audio") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextToggle("Mix", "Export the mix", parts == null, { parts = null }, height = 36.dp, padding = 12.dp)
                    StemKind.entries.forEach { k -> TextToggle(k.label, "Export ${k.label.lowercase()}", parts == k, { parts = k }, height = 36.dp, padding = 12.dp) }
                }
                Text(parts?.about ?: "Saves the mix as you hear it, without the metronome, as a 48 kHz stereo WAV file.")
                if (vm.project.tracks.any { !it.instrument.hasAudio }) Text("External MIDI tracks are left out: their sound is made by another device.", color = Studio.Cycle)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextToggle("Whole song", "Whole song", !cycle, { cycle = false }, height = 36.dp)
                    TextToggle("Cycle range", "Cycle range", cycle, { cycle = true }, height = 36.dp)
                }
                Text(if (cycle) "Exactly as long as the cycle, so it loops cleanly." else "Rings out after the last note.", style = MaterialTheme.typography.bodySmall, color = Studio.Dim)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) { listOf(24, 16, 32).forEach { b -> TextToggle(if (b == 32) "32-bit float" else "$b-bit", "$b-bit", bits == b, { bits = b }, height = 36.dp) } }
            }
        },
        confirmButton = {
            if (parts == null) TextButton({ onClose(); save("${vm.project.name.fileName()}.wav") }) { Text("Save") }
            else TextButton({ onClose(); folder() }) { Text("Choose folder") }
        },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}
