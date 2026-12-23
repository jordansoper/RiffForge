package com.riffforge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.riffforge.R
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio

/** A summing stack looks like its bus; a folder has no channel of its own. */
fun stackColor(s: Stack) = s.bus?.let(Studio::track) ?: Color(0xFF9A9AA2)

/** Chooses the tracks for a new stack, and its kind. */
@Composable
fun StackDialog(vm: DawViewModel, first: Track, onClose: () -> Unit) {
    var kind by remember { mutableStateOf(StackKind.Summing) }
    var chosen by remember { mutableStateOf(setOf(first.id)) }
    val full = kind == StackKind.Summing && vm.project.buses.size >= MaxBuses
    AlertDialog(
        onClose, title = { Text("New track stack") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                StackKind.entries.forEach { k ->
                    val shape = RoundedCornerShape(10.dp)
                    Column(
                        Modifier.fillMaxWidth().clip(shape).background(Studio.Raised).border(2.dp, if (k == kind) Studio.Accent else Color.Transparent, shape)
                            .clickable(role = Role.RadioButton) { kind = k }.semantics { selected = k == kind }.padding(12.dp),
                    ) {
                        Text(k.label, style = MaterialTheme.typography.labelLarge)
                        Text(k.about, style = MaterialTheme.typography.bodySmall, color = Studio.Dim)
                    }
                }
                Text("Tracks in it", Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelMedium, color = Studio.Dim)
                vm.project.tracks.forEach { t ->
                    val on = t.id in chosen
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 44.dp).toggleable(on, role = Role.Checkbox) { chosen = if (it) chosen + t.id else chosen - t.id }
                            .semantics { contentDescription = "Put ${t.name} in the stack" },
                        Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
                    ) {
                        Checkbox(on, null)
                        Icon(painterResource(t.instrument.icon), null, Modifier.size(18.dp), tint = Studio.track(t.slot))
                        Text(t.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        vm.project.stackOf(t)?.let { Text("in ${it.name}", color = Studio.Dim, style = MaterialTheme.typography.bodySmall, maxLines = 1) }
                    }
                }
                if (full) Text("All $MaxBuses buses are in use, so there is none for a summing stack.", color = Studio.Record, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton({ onClose(); vm.addStack(chosen, kind) }, enabled = chosen.isNotEmpty() && !full) { Text("Create") } },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}

@Composable
fun Disclosure(vm: DawViewModel, s: Stack, size: Dp = 32.dp) = Box(
    Modifier.size(size).clip(RoundedCornerShape(6.dp)).clickable { vm.toggleStack(s) }.semantics { contentDescription = "${if (s.open) "Close" else "Open"} ${s.name}" },
    contentAlignment = Alignment.Center,
) { Text(if (s.open) "▼" else "▶", color = Studio.Text, style = MaterialTheme.typography.labelMedium) }

@Composable
fun StackMuteSolo(vm: DawViewModel, s: Stack) {
    val sum = vm.project.sum(s)
    TextToggle("M", "Mute ${s.name}", sum?.muted ?: s.muted, {
        vm.edit { p -> if (sum != null) p.updateTrack(sum.id) { it.copy(muted = !it.muted) } else p.updateStack(s.id) { it.copy(muted = !it.muted) } }
    }, active = Studio.Mute, height = 28.dp)
    TextToggle("S", "Solo ${s.name}", s.soloed, { vm.edit { p -> p.updateStack(s.id) { it.copy(soloed = !it.soloed) } } }, active = Studio.Solo, height = 28.dp)
}

/** The main track of a stack, in the track list. */
@Composable
fun StackHeader(vm: DawViewModel, s: Stack, compact: Boolean, height: Dp) {
    val sum = vm.project.sum(s)
    val on = sum != null && sum.id == vm.trackId
    val color = stackColor(s)
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().height(height).padding(bottom = 1.dp).background(if (on) Color(0xFF48484D) else Color(0xFF2A2A2E))
            .clickable { if (sum != null) vm.selectTrack(sum.id) else vm.toggleStack(s) }
            .semantics { selected = on; contentDescription = "${s.name} stack" },
    ) {
        Box(Modifier.width(5.dp).fillMaxHeight().background(color))
        Column(Modifier.weight(1f).padding(end = 2.dp, top = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Disclosure(vm, s)
                Text(s.name, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Box {
                    Box(Modifier.size(32.dp).clickable { menu = true }.semantics { contentDescription = "${s.name} options" }, Alignment.Center) {
                        Icon(painterResource(R.drawable.ic_more), null, Modifier.size(16.dp), tint = Studio.Dim)
                    }
                    DropdownMenu(menu, { menu = false }) {
                        val item = @Composable { text: String, action: () -> Unit -> DropdownMenuItem({ Text(text) }, { menu = false; action() }) }
                        item("Rename") { renaming = true }
                        if (sum != null) item("Show plug-ins") { vm.selectTrack(sum.id); vm.pane = Pane.Plugins }
                        val other = if (sum == null) StackKind.Summing else StackKind.Folder
                        item("Change to ${other.label}") { vm.convertStack(s, other) }
                        item("Move up") { vm.edit { it.moveLine(s.id, -1) } }
                        item("Move down") { vm.edit { it.moveLine(s.id, 1) } }
                        HorizontalDivider()
                        item("Flatten stack") { vm.edit { it.flattenStack(s.id) } }
                        item("Delete stack and its tracks") { vm.edit { it.deleteStack(s.id) } }
                    }
                }
            }
            if (vm.automating && sum != null) AutomationTarget(vm, sum, Modifier.fillMaxWidth().padding(start = 8.dp, end = 6.dp))
            else Row(Modifier.padding(start = 8.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
                StackMuteSolo(vm, s)
                if (!compact) MiniFader(sum?.gain ?: s.gain, color, "${s.name} volume", { vm.setStackGain(s, it) }, Modifier.weight(1f).padding(horizontal = 6.dp),
                    shown = { sum?.let { vm.shown(it, null to VolumeParam) } ?: s.gain }, onTouch = { on -> sum?.let { vm.touchControl(it, null to VolumeParam, on) } })
            }
        }
    }
    if (renaming) NameDialog("Rename stack", s.name, { renaming = false }) { n -> vm.edit { it.renameStack(s.id, n) } }
}
