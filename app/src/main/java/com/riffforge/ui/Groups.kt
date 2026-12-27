package com.riffforge.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.riffforge.model.*
import com.riffforge.platform.painterResource
import com.riffforge.ui.theme.Studio

fun groupColor(g: ChannelGroup) = g.color?.let(Studio.colors::getOrNull) ?: Color(0xFFB79AE0)

/** The groups a channel is in, to switch, change or make them. */
@Composable
fun GroupMenu(vm: DawViewModel, t: Track, open: Boolean, onClose: () -> Unit) {
    var editing by remember { mutableStateOf<ChannelGroup?>(null) }
    var adding by remember { mutableStateOf(false) }
    DropdownMenu(open, onClose) {
        val own = vm.project.groupsOf(t.id)
        own.forEach { g ->
            MenuItem("${if (g.on) "✓ " else ""}${g.name}: linked") { vm.edit { p -> p.updateGroup(g.id) { it.copy(on = !it.on) } } }
            MenuItem("Change ${g.name}…") { onClose(); editing = g }
        }
        if (own.isNotEmpty()) HorizontalDivider()
        vm.project.groups.filter { it !in own }.forEach { g -> MenuItem("Join ${g.name}") { onClose(); vm.edit { p -> p.updateGroup(g.id) { it.copy(members = it.members + t.id) } } } }
        MenuItem("New group…", vm.project.groups.size < MaxGroups) { onClose(); adding = true }
    }
    if (adding) GroupDialog(vm, null, t) { adding = false }
    editing?.let { GroupDialog(vm, it, t) { editing = null } }
}

/** Makes a group, with [first] in it, or changes one. */
@Composable
fun GroupDialog(vm: DawViewModel, g: ChannelGroup?, first: Track?, onClose: () -> Unit) {
    var name by remember { mutableStateOf(g?.name.orEmpty()) }
    var members by remember { mutableStateOf(g?.members ?: setOfNotNull(first?.id)) }
    var links by remember { mutableStateOf(g?.links ?: GroupLink.entries.toSet()) }
    var vca by remember { mutableStateOf(g?.vca ?: false) }
    AlertDialog(
        onClose, modifier = Modifier.wideDialog(), properties = WideDialog, title = { Text(if (g == null) "New channel group" else "Channel group") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it.take(40) }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Moves together", style = MaterialTheme.typography.labelMedium, color = Studio.Dim)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        GroupLink.entries.forEach { l -> TextToggle(l.label, "Link ${l.label.lowercase()}", l in links, { links = if (l in links) links - l else links + l }, height = 40.dp) }
                    }
                    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).toggleable(vca, role = Role.Switch) { vca = it }, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Fader for the group (VCA)")
                            Text("Turns them all up or down in the mixer, while their own faders stay where they are.", color = Studio.Dim, style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(vca, null)
                    }
                    Text("Channels in it", style = MaterialTheme.typography.labelMedium, color = Studio.Dim)
                    (vm.project.tracks + vm.project.buses).forEach { t ->
                        val on = t.id in members
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 44.dp).toggleable(on, role = Role.Checkbox) { members = if (it) members + t.id else members - t.id }.semantics { contentDescription = "Put ${t.name} in the group" },
                            Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
                        ) {
                            Checkbox(on, null)
                            Icon(painterResource(t.instrument.icon), null, Modifier.size(18.dp), tint = Studio.track(t))
                            Text(t.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton({
                onClose()
                val title = name.trim()
                if (g == null) vm.edit { it.addGroup(title.ifEmpty { null }, members, links, vca) }
                else vm.edit { p -> p.updateGroup(g.id) { it.copy(name = title.ifEmpty { it.name }, members = members, links = links, vca = vca) } }
            }, enabled = members.isNotEmpty()) { Text(if (g == null) "Create" else "Done") }
        },
        dismissButton = {
            Row {
                if (g != null) TextButton({ onClose(); vm.edit { it.deleteGroup(g.id) } }) { Text("Delete group", color = Color(0xFFFF7A70)) }
                TextButton(onClose) { Text("Cancel") }
            }
        },
    )
}
