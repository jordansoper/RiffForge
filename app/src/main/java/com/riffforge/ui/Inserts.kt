package com.riffforge.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.riffforge.R
import com.riffforge.model.*
import com.riffforge.platform.painterResource
import com.riffforge.ui.theme.Studio

/** Everything that can be done to a plug-in where it stands. */
@Composable
fun EffectMenu(vm: DawViewModel, t: Track, e: EffectSlot, open: Boolean, onClose: () -> Unit) {
    var moving by remember { mutableStateOf<Boolean?>(null) }
    DropdownMenu(open, onClose) {
        MenuItem(if (e.bypassed) "Turn on" else "Turn off") { onClose(); vm.setEffects(t.id) { l -> l.map { if (it.type == e.type) it.copy(bypassed = !it.bypassed) else it } } }
        MenuItem("Copy to another track…") { onClose(); moving = false }
        MenuItem("Move to another track…") { onClose(); moving = true }
        DeleteItem("Remove ${e.label}") { onClose(); vm.setEffects(t.id) { l -> l.filter { it.type != e.type } } }
        UndoItems(vm, onClose)
    }
    moving?.let { m -> PutEffectDialog(vm, t, e.type, m) { moving = null } }
}

/** Asks where a plug-in is to go. */
@Composable
fun PutEffectDialog(vm: DawViewModel, from: Track, type: EffectType, move: Boolean, onClose: () -> Unit) {
    val to = vm.project.channels.filter { it.id != from.id && it.instrument.hasAudio }
    AlertDialog(
        onClose, title = { Text("${if (move) "Move" else "Copy"} ${from.labelOf(type)} to") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LazyColumn(Modifier.heightIn(max = 380.dp)) {
                    items(to, { it.id }) { t ->
                        val fits = t.takes(type); val has = !type.isHosted && t.effects.any { it.type == type }
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(fits, role = Role.Button) { onClose(); vm.putEffect(from, type, t, move) }.semantics(mergeDescendants = true) { contentDescription = "To ${t.name}" },
                            Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
                        ) {
                            Icon(painterResource(if (t.id == MasterId) R.drawable.ic_mixer else t.instrument.icon), null, Modifier.size(20.dp), tint = if (fits) Studio.track(t) else Studio.Dim)
                            Column {
                                Text(t.name, color = if (fits) Studio.Text else Studio.Dim)
                                if (has || !fits) Text(if (has) "Replaces the ${type.label} there" else "Has $MaxInserts plug-ins already", style = MaterialTheme.typography.bodySmall, color = Studio.Dim)
                            }
                        }
                    }
                }
                Hint(if (move) "Its settings and automation go with it." else "Its settings are copied, but not its automation.")
            }
        },
        confirmButton = { TextButton(onClose) { Text("Cancel") } },
    )
}
