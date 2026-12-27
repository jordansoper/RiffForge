package com.riffforge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import com.riffforge.platform.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.riffforge.R
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio
import kotlinx.coroutines.delay

/** Does [onClick] when tapped, and shows options when held. */
@Composable
fun Modifier.holdable(options: String, role: Role? = null, onHold: () -> Unit, onClick: () -> Unit): Modifier {
    val haptic = LocalHapticFeedback.current
    return rightClick(onHold).combinedClickable(role = role, onLongClickLabel = options, onLongClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); onHold() }, onClick = onClick)
}

@Composable
fun MenuItem(text: String, enabled: Boolean = true, icon: Int? = null, color: Color = Color.Unspecified, action: () -> Unit) =
    DropdownMenuItem({ Text(text, color = if (enabled) color else Color.Unspecified) }, action, enabled = enabled, leadingIcon = icon?.let { { Icon(painterResource(it), null, Modifier.size(20.dp), tint = if (enabled && color != Color.Unspecified) color else LocalContentColor.current) } })

@Composable
fun DeleteItem(text: String, enabled: Boolean = true, action: () -> Unit) = MenuItem(text, enabled, R.drawable.ic_delete, Color(0xFFFF7A70), action)

@Composable
fun UndoItems(vm: DawViewModel, close: () -> Unit) {
    HorizontalDivider()
    MenuItem("Undo", vm.canUndo, R.drawable.ic_undo) { close(); vm.undo() }
    MenuItem("Redo", vm.canRedo, R.drawable.ic_redo) { close(); vm.redo() }
}

/** Everything that can be done to a track or bus. */
@Composable
fun TrackMenu(vm: DawViewModel, t: Track, open: Boolean, onClose: () -> Unit) {
    var renaming by remember { mutableStateOf(false) }
    var colouring by remember { mutableStateOf(false) }
    var grouping by remember { mutableStateOf(false) }
    var tuning by remember { mutableStateOf(false) }
    var stacking by remember { mutableStateOf<StackKind?>(null) }
    DropdownMenu(open, onClose) {
        val item = @Composable { text: String, action: () -> Unit -> MenuItem(text) { onClose(); action() } }
        if (t.instrument.hasNotes && t.instrument.hasAudio) item("Change sound…") { vm.selectTrack(t.id); vm.browsing = true }
        item("Rename") { renaming = true }
        item("Colour…") { colouring = true }
        if (t.instrument.isTrack) item("Duplicate") { vm.duplicateTrack(t.id) }
        if (t.frozen != null) item("Unfreeze") { vm.unfreeze(listOf(t.id)) }
        else if (t.instrument.isTrack && t.instrument.hasAudio) MenuItem("Freeze", t.toFreeze().isNotEmpty()) { onClose(); vm.freeze(listOf(t.id)) }
        item(if (t.instrument.hasAudio) "Show plug-ins" else "MIDI destination…") { vm.selectTrack(t.id); vm.openPlugins() }
        if (t.instrument.isStringed) item("Tuning and strings…") { tuning = true }
        if (t.instrument.isKit) item("Edit drum pads") { vm.openPads(t) }
        if (t.instrument.isPatched) item(if (t.instrument == Instrument.Sampler) "Samples" else "Edit synthesizer") { vm.selectTrack(t.id); vm.patchOpen = true; vm.openPlugins() }
        item("Channel groups…") { grouping = true }
        DeleteItem(if (t.instrument.isTrack) "Delete track" else "Delete bus") { onClose(); vm.deleteTrack(t.id) }
        UndoItems(vm, onClose)
        if (t.instrument.isTrack) {
            HorizontalDivider()
            item("New folder…") { stacking = StackKind.Folder }
            item("New summing stack…") { stacking = StackKind.Summing }
            vm.project.stacks.filter { it.id != t.stack }.forEach { s -> item("Move into ${s.name}") { vm.edit { it.moveToStack(t.id, s.id) } } }
            if (t.stack != null) item("Take out of ${vm.project.stackOf(t)?.name}") { vm.edit { it.moveToStack(t.id, null) } }
            item("Move up") { vm.edit { it.moveLine(t.id, -1) } }
            item("Move down") { vm.edit { it.moveLine(t.id, 1) } }
        }
        if (t.instrument.hasNotes) {
            HorizontalDivider()
            t.instrument.kinds.forEach { k ->
                item("${if (k == t.regionKind) "✓ " else ""}New regions: ${k.label}") { vm.setTrack(null, t.id) { it.copy(regionKind = k) } }
            }
        }
    }
    if (colouring) ColourDialog(t.color, "Usual colour", Studio.track(t.slot), { colouring = false }) { c -> vm.setTrack(null, t.id) { it.copy(color = c) } }
    GroupMenu(vm, t, grouping) { grouping = false }
    if (tuning) TrackTuning(vm, t) { tuning = false }
    stacking?.let { StackDialog(vm, t, it) { stacking = null } }
    if (renaming) NameDialog("Rename ${if (t.instrument.isTrack) "track" else "bus"}", t.name, { renaming = false }) { n -> vm.setTrack(null, t.id) { it.copy(name = n) } }
}

@Composable
fun StackMenu(vm: DawViewModel, s: Stack, open: Boolean, onClose: () -> Unit) {
    var renaming by remember { mutableStateOf(false) }
    var colouring by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    val word = if (s.kind == StackKind.Folder) "folder" else "stack"
    val sum = vm.project.sum(s)
    DropdownMenu(open, onClose) {
        val item = @Composable { text: String, action: () -> Unit -> MenuItem(text) { onClose(); action() } }
        item("Rename") { renaming = true }
        item("Colour…") { colouring = true }
        if (sum != null) item("Show plug-ins") { vm.selectTrack(sum.id); vm.openPlugins() }
        MenuItem("New track in it…", vm.project.tracks.size < MaxTracks) { onClose(); vm.addingInto = s.id; vm.addingTrack = true }
        item("Choose its tracks…") { choosing = true }
        val inside = vm.project.tracks.filter { it.stack == s.id }
        if (inside.any { it.frozen == null && it.toFreeze().isNotEmpty() }) item("Freeze its tracks") { vm.freeze(inside.map { it.id }) }
        if (inside.any { it.frozen != null }) item("Unfreeze its tracks") { vm.unfreeze(inside.map { it.id }) }
        val other = if (sum == null) StackKind.Summing else StackKind.Folder
        item("Change to ${other.label}") { vm.convertStack(s, other) }
        item("Move up") { vm.edit { it.moveLine(s.id, -1) } }
        item("Move down") { vm.edit { it.moveLine(s.id, 1) } }
        HorizontalDivider()
        item("Remove $word, keep tracks") { vm.edit { it.flattenStack(s.id) } }
        DeleteItem("Delete $word and its tracks") { onClose(); vm.deleteStack(s) }
        UndoItems(vm, onClose)
    }
    if (renaming) NameDialog("Rename $word", s.name, { renaming = false }) { n -> vm.edit { it.renameStack(s.id, n) } }
    if (colouring) ColourDialog(if (sum != null) sum.color else s.color, "Usual colour", stackColor(vm.project.copy(buses = emptyList()), s.copy(color = null)), { colouring = false }) { c ->
        vm.edit { p -> if (sum != null) p.updateTrack(sum.id) { it.copy(color = c) } else p.updateStack(s.id) { it.copy(color = c) } }
    }
    if (choosing) MembersDialog(vm, s) { choosing = false }
}

/** Says what was just deleted, and offers it back for a few seconds. */
@Composable
fun DeletedBar(vm: DawViewModel, modifier: Modifier = Modifier) {
    val gone = vm.deleted ?: return
    LaunchedEffect(gone) { delay(6000); vm.deleted = null }
    Row(
        modifier.padding(12.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFFE8E8EC)).padding(start = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Deleted ${gone.name}", Modifier.weight(1f, fill = false).widthIn(max = 260.dp), color = Color(0xFF1C1C1E), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
        Text(
            "UNDO", Modifier.clickable(role = Role.Button) { vm.undo() }.semantics { contentDescription = "Undo deleting ${gone.name}" }.padding(horizontal = 18.dp, vertical = 14.dp),
            color = Color(0xFF0A60C8), style = MaterialTheme.typography.labelLarge,
        )
    }
}
