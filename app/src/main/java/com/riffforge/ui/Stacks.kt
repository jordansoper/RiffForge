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
import com.riffforge.platform.painterResource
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
fun stackColor(p: Project, s: Stack) = p.sum(s)?.let(Studio::track) ?: s.color?.let(Studio.colors::getOrNull) ?: Color(0xFF9A9AA2)

/** Makes a new stack: its kind, name and tracks. */
@Composable
fun StackDialog(vm: DawViewModel, first: Track?, start: StackKind, onClose: () -> Unit) {
    var kind by remember { mutableStateOf(start) }
    var name by remember { mutableStateOf("") }
    var chosen by remember { mutableStateOf(setOfNotNull(first?.id)) }
    val full = kind == StackKind.Summing && vm.project.buses.size >= MaxBuses
    AlertDialog(
        onClose, modifier = Modifier.wideDialog(), properties = WideDialog, title = { Text(if (kind == StackKind.Folder) "New folder" else "New summing stack") },
        text = {
            // The name stays in sight while the tracks scroll.
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it.take(60) }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                    TrackChoice(vm, chosen, null) { chosen = it }
                    if (full) Text("All $MaxBuses buses are in use, so there is none for a summing stack.", color = Studio.Record, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = { TextButton({ onClose(); vm.addStack(chosen, kind, name.trim().ifEmpty { null }) }, enabled = chosen.isNotEmpty() && !full) { Text("Create") } },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}

/** Changes which tracks a stack has. */
@Composable
fun MembersDialog(vm: DawViewModel, s: Stack, onClose: () -> Unit) {
    var chosen by remember { mutableStateOf(vm.project.members(s).map { it.id }.toSet()) }
    AlertDialog(
        onClose, title = { Text("Tracks in ${s.name}") },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { TrackChoice(vm, chosen, s) { chosen = it } } },
        confirmButton = { TextButton({ onClose(); vm.edit { it.setMembers(s.id, chosen) } }, enabled = chosen.isNotEmpty()) { Text("Done") } },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}

/** A box to tick for every track. Those in a stack other than [own] say so. */
@Composable
private fun TrackChoice(vm: DawViewModel, chosen: Set<Long>, own: Stack?, onChange: (Set<Long>) -> Unit) = vm.project.tracks.forEach { t ->
    val on = t.id in chosen
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp).toggleable(on, role = Role.Checkbox) { onChange(if (it) chosen + t.id else chosen - t.id) }
            .semantics { contentDescription = "Put ${t.name} in ${own?.name ?: "it"}" },
        Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
    ) {
        Checkbox(on, null)
        Icon(painterResource(t.instrument.icon), null, Modifier.size(18.dp), tint = Studio.track(t))
        Text(t.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        vm.project.stackOf(t)?.takeIf { it.id != own?.id }?.let { Text("in ${it.name}", color = Studio.Dim, style = MaterialTheme.typography.bodySmall, maxLines = 1) }
    }
}

@Composable
fun Disclosure(vm: DawViewModel, s: Stack, size: Dp = 32.dp) {
  val tip = rememberTip(if (s.open) "Hide the tracks inside" else "Show the tracks inside")
  Box(
    Modifier.size(size).tip(tip).clip(RoundedCornerShape(6.dp)).clickable { vm.toggleStack(s) }.semantics { contentDescription = "${if (s.open) "Close" else "Open"} ${s.name}" },
    contentAlignment = Alignment.Center,
) { TipBubble(tip); Text(if (s.open) "▼" else "▶", color = Studio.Text, style = MaterialTheme.typography.labelMedium) }
}

@Composable
fun StackMuteSolo(vm: DawViewModel, s: Stack) {
    val sum = vm.project.sum(s)
    TextToggle("M", "Mute ${s.name}", sum?.muted ?: s.muted, { vm.press(MidiTarget(MidiDoes.StackMute, s.id)) }, active = Studio.Mute, height = 28.dp)
    TextToggle("S", "Solo ${s.name}", s.soloed, { vm.press(MidiTarget(MidiDoes.StackSolo, s.id)) }, active = Studio.Solo, height = 28.dp)
}

/** The main track of a stack, in the track list. */
@Composable
fun StackHeader(vm: DawViewModel, s: Stack, compact: Boolean, height: Dp) {
    val sum = vm.project.sum(s)
    val on = sum != null && sum.id == vm.trackId
    val color = stackColor(vm.project, s)
    var menu by remember { mutableStateOf(false) }
    val short = height < TwoRows
    val tip = rememberTip("${s.name}: right-click for options")
    Row(
        Modifier.fillMaxWidth().height(height).padding(bottom = 1.dp).background(if (on) Color(0xFF48484D) else Color(0xFF2A2A2E))
            .tip(tip, hold = false).holdable("Stack options", onHold = { menu = true }) { if (sum != null) vm.selectTrack(sum.id) else vm.toggleStack(s) }
            .semantics { selected = on; contentDescription = "${s.name} stack" },
    ) {
        Box(Modifier.width(5.dp).fillMaxHeight().background(color)) { TipBubble(tip) }
        Column(Modifier.weight(1f).padding(end = 2.dp, top = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Disclosure(vm, s)
                if (!compact) Icon(painterResource(if (s.kind == StackKind.Folder) R.drawable.ic_folder else R.drawable.ic_mixer), null, Modifier.dragLine(vm, sum?.id ?: s.id, s.name).padding(5.dp).size(18.dp), tint = color)
                Text(s.name, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (short) Row(Modifier.padding(horizontal = 2.dp), Arrangement.spacedBy(2.dp)) { StackMuteSolo(vm, s) }
                Box {
                    val more = rememberTip("Options")
                    if (!short || !compact) Box(Modifier.size(32.dp).tip(more).clickable { menu = true }.semantics { contentDescription = "${s.name} options" }, Alignment.Center) { TipBubble(more);
                        Icon(painterResource(R.drawable.ic_more), null, Modifier.size(16.dp), tint = Studio.Dim)
                    }
                    StackMenu(vm, s, menu) { menu = false }
                }
            }
            if (vm.automating && sum != null) AutomationTarget(vm, sum, Modifier.fillMaxWidth().padding(start = 8.dp, end = 6.dp))
            else if (!short) Row(Modifier.padding(start = 8.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
                StackMuteSolo(vm, s)
                if (!compact) MiniFader(sum?.gain ?: s.gain, color, "${s.name} volume", { vm.setStackGain(s, it) }, Modifier.weight(1f).padding(horizontal = 6.dp),
                    shown = { sum?.let { vm.shown(it, null to VolumeParam) } ?: s.gain }, onTouch = { on -> if (sum != null) vm.touchControl(sum, null to VolumeParam, on) else if (on) vm.learn.choose(MidiTarget(MidiDoes.StackGain, s.id)) })
            }
        }
    }
}
