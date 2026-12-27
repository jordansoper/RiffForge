package com.riffforge.ui

import com.riffforge.platform.*
import androidx.compose.foundation.background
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.riffforge.share.Place
import com.riffforge.share.SharePort
import com.riffforge.share.ShareState
import com.riffforge.share.ownAddresses
import com.riffforge.ui.theme.Studio

/** Everything about passing projects to and from devices nearby. One that comes in asks here, whatever is on the screen. */
@Composable
fun ShareDialogs(vm: DawViewModel) {
    val state by vm.nearby.state.collectAsState()
    if (vm.sharing && state == ShareState.Idle) DevicesDialog(vm) { vm.sharing = false }
    ShareProgress(state, vm.nearby::cancel) { id -> vm.nearby.cancel(); vm.sharing = false; if (id != null) vm.openProject(id) else vm.listProjects() }
}

/** The devices to send the project to. */
@Composable
private fun DevicesDialog(vm: DawViewModel, onClose: () -> Unit) {
    val peers by vm.nearby.peers.collectAsState()
    val on by vm.nearby.on.collectAsState()
    var refused by remember { mutableStateOf<String?>(null) }
    var typing by remember { mutableStateOf(false) }
    var address by remember { mutableStateOf("") }
    val access = rememberNetworkAccess { refused = it }
    val active = vm.shares && rememberHost().mayUseNetwork
    AlertDialog(
        onClose, modifier = Modifier.wideDialog(), properties = WideDialog, title = { Text("Share “${vm.project.name}”", maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    Modifier.fillMaxWidth().toggleable(active, role = Role.Switch) { want -> refused = null; if (want) access { vm.share(true) } else vm.share(false) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Share with nearby devices")
                        Text("Devices on the same network find each other while RiffForge is open on both. Turn this on there too.", style = MaterialTheme.typography.bodySmall, color = Studio.Dim)
                    }
                    Switch(active, null)
                }
                refused?.let { Text(it, color = Studio.Record, style = MaterialTheme.typography.bodySmall) }
                if (active) {
                    HorizontalDivider(color = Studio.Line)
                    peers.forEach { p ->
                        Column(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Studio.Panel)
                                .clickable(onClickLabel = "Send the project", role = Role.Button) { vm.sendTo(p) }.padding(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            Text(p.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(p.system, style = MaterialTheme.typography.bodySmall, color = Studio.Dim)
                        }
                    }
                    if (peers.isEmpty()) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Text("Looking for devices…", color = Studio.Dim)
                    }
                    val own = remember(on) { if (on) ownAddresses().map { if (vm.nearby.port == SharePort) it else "$it:${vm.nearby.port}" } else emptyList() }
                    Text("This device is “${vm.nearby.name}”" + if (own.isEmpty()) "." else ", at ${own.joinToString(" or ")}.", style = MaterialTheme.typography.bodySmall, color = Studio.Dim)
                    if (!typing) TextButton({ typing = true }, contentPadding = PaddingValues(0.dp)) { Text("Not in the list? Type its address") }
                    else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(address, { address = it.take(21) }, Modifier.weight(1f), singleLine = true, label = { Text("Address shown on the other device") })
                        TextButton({ vm.sendTo(null, address) }, enabled = address.isNotBlank()) { Text("Send") }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClose) { Text("Close") } },
    )
}

/** What is going on with the other device. [onEnd] gets a project to open, or null. */
@Composable
internal fun ShareProgress(state: ShareState, onCancel: () -> Unit, onEnd: (String?) -> Unit) {
    if (state == ShareState.Idle) return
    // A touch beside the dialog must not decide anything.
    val stay = DialogProperties(dismissOnClickOutside = false)
    if (state !is ShareState.Ended) KeepAwake()
    when (state) {
        ShareState.Idle -> {}
        is ShareState.Calling -> AlertDialog(
            onCancel, title = { Text("Connecting to ${state.peer}") }, text = { LinearProgressIndicator(Modifier.fillMaxWidth()) },
            confirmButton = { TextButton(onCancel) { Text("Cancel") } }, properties = stay,
        )
        is ShareState.Check -> AlertDialog(
            { if (state.answered) onCancel() else state.answer(false) }, properties = stay,
            title = { Text(if (state.sending) "Send to ${state.peer}?" else "${state.peer} wants to send a project") },
            text = {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Check that both devices show this code:")
                    Text(state.code, Modifier.align(Alignment.CenterHorizontally), fontSize = 34.sp, letterSpacing = 2.sp)
                    Text(if (state.answered) "Waiting for ${state.peer}…" else "If the codes differ, someone else is in between. Do not go on.", style = MaterialTheme.typography.bodySmall, color = Studio.Dim)
                    if (state.answered) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            },
            confirmButton = { if (!state.answered) TextButton({ state.answer(true) }) { Text(if (state.sending) "Same code, send" else "Same code, accept") } },
            dismissButton = { TextButton({ if (state.answered) onCancel() else state.answer(false) }) { Text(if (state.sending || state.answered) "Cancel" else "Decline") } },
        )
        is ShareState.Clash -> AlertDialog(
            { state.answer(null) }, properties = stay, title = { Text("“${state.name}” is already here") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Here: changed ${timeAgo(state.here).lowercaseFirst()}\nFrom ${state.peer}: changed ${timeAgo(state.there).lowercaseFirst()}")
                    if (state.here > state.there) Text("The one here was changed later.", color = Studio.Cycle)
                    Text("Replacing loses what was changed only here, and cannot be undone.", style = MaterialTheme.typography.bodySmall, color = Studio.Dim)
                }
            },
            confirmButton = {
                TextButton({ state.answer(Place.Replace) }) { Text("Replace", color = Studio.Record) }
                TextButton({ state.answer(Place.Beside) }) { Text("Keep both") }
            },
            dismissButton = { TextButton({ state.answer(null) }) { Text("Cancel") } },
        )
        is ShareState.Moving -> AlertDialog(
            onCancel, properties = stay, title = { Text(if (state.sending) "Sending to ${state.peer}" else "Receiving from ${state.peer}") },
            text = { val done = state.done; if (done == null) LinearProgressIndicator(Modifier.fillMaxWidth()) else LinearProgressIndicator({ done }, Modifier.fillMaxWidth()) },
            confirmButton = { TextButton(onCancel) { Text("Cancel") } },
        )
        is ShareState.Ended -> AlertDialog(
            { onEnd(null) }, title = { Text(if (state.good) "Done" else "Not shared") }, text = { Text(state.text) },
            confirmButton = { TextButton({ onEnd(null) }) { Text("Close") } },
            dismissButton = state.project?.let { id -> { TextButton({ onEnd(id) }) { Text("Open it") } } },
        )
    }
}

private fun String.lowercaseFirst() = replaceFirstChar { it.lowercase() }
