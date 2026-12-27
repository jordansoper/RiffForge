package com.riffforge.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.riffforge.model.*

/** Chooses the key of the song. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KeyDialog(vm: DawViewModel, onClose: () -> Unit) {
    val now = vm.project.key
    var root by remember { mutableIntStateOf(now?.root ?: 0) }
    var scale by remember { mutableStateOf(now?.scale ?: Scale.Major) }
    val likely = remember { vm.project.likelyKey() }
    AlertDialog(
        onClose, title = { Text("Key of the song") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(10.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    PitchNames.forEachIndexed { i, n -> TextToggle(n, "Key of $n", root == i, { root = i }, height = 40.dp, padding = 12.dp) }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Scale.entries.forEach { s -> TextToggle(s.label, s.label, scale == s, { scale = s }, height = 36.dp, padding = 10.dp) }
                }
                likely?.let { k -> TextToggle("From the notes: ${k.name}", "Use ${k.name}, which the notes look like", false, { root = k.root; scale = k.scale }, height = 36.dp, padding = 10.dp) }
                Hint("The piano roll shows which notes belong to it, and the chords page starts with it. Loops, and regions set to follow the key, move with it. Nothing else changes.")
            }
        },
        confirmButton = { TextButton({ onClose(); vm.setKey(SongKey(root, scale)) }) { Text("Set") } },
        dismissButton = { Row { if (now != null) TextButton({ onClose(); vm.setKey(null) }) { Text("No key") }; TextButton(onClose) { Text("Cancel") } } },
    )
}

/** What the piano roll shows besides the notes of its own track. */
@Composable
fun RollTools(vm: DawViewModel, track: Track) {
    val key = vm.project.key
    var asking by remember { mutableStateOf(false) }
    if (!track.instrument.isKit) TextToggle(
        key?.short?.let { "Only $it" } ?: "Scale", if (key == null) "Choose a key to show only its rows" else "Show only the rows of ${key.name}", key != null && vm.onlyScale,
        { if (key == null) asking = true else vm.showOnlyScale(!vm.onlyScale) }, height = 36.dp,
    )
    if (asking) KeyDialog(vm) { asking = false; if (vm.project.key != null) vm.showOnlyScale(true) }
    // The time in a cell is its own, so there is nothing to lay beside it.
    if (vm.cell != null) return
    var open by remember { mutableStateOf(false) }
    val others = vm.project.tracks.filter { it.id != track.id && it.instrument.hasNotes && it.instrument.isKit == track.instrument.isKit }
    if (others.isNotEmpty()) Box {
        TextToggle("Ghosts", "Notes of other tracks", vm.ghosts, { open = true }, height = 36.dp)
        DropdownMenu(open, { open = false }) {
            val item = @Composable { text: String, on: Boolean, f: () -> Unit -> MenuItem((if (on) "✓ " else "") + text) { open = false; f() } }
            val one = others.find { it.id == vm.ghostOf }
            item("Off", !vm.ghosts) { vm.showGhosts(false) }
            item("All tracks", vm.ghosts && one == null) { vm.showGhosts(true) }
            HorizontalDivider()
            others.forEach { t -> item(t.name, vm.ghosts && one == t) { vm.showGhosts(true, t.id) } }
        }
    }
}
