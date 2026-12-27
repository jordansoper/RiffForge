package com.riffforge.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio
import kotlin.math.roundToInt

/** What a track plays by itself after a cell. */
@Composable
fun FollowDialog(vm: DawViewModel, name: String, c: Cell, onClose: () -> Unit) {
    val now = vm.project.cellOf(c.region.id) ?: c
    val f = now.follow
    fun set(new: Follow?, key: String? = null) = vm.edit(key?.let { "$it${c.region.id}" }) { p -> p.updateCell(c.region.id) { it.copy(follow = new) } }
    AlertDialog(
        onClose, title = { Text("After $name") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextToggle(if (now.loop) "Goes on until stopped" else "Then silence", "No follow action", f == null, { set(null) }, height = 40.dp)
                    TextToggle("Something follows", "Something follows", f != null, { if (f == null) set(Follow()) }, height = 40.dp)
                }
                if (f != null) {
                    if (now.loop) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("After", Modifier.width(56.dp))
                        TextToggle("−", "Fewer times", false, { set(f.copy(times = (f.times - 1).coerceAtLeast(1)), "times") }, height = 40.dp)
                        Text(if (f.times == 1) "once round" else "${f.times} times round")
                        TextToggle("+", "More times", false, { set(f.copy(times = (f.times + 1).coerceAtMost(64)), "times") }, height = 40.dp)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Play", Modifier.width(56.dp))
                        Choice("What follows", f.first.label, FollowAction.entries.map { it.label to it }) { set(f.copy(first = it)) }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Chance", Modifier.width(56.dp))
                        Slider(f.chance / 100f, { set(f.copy(chance = (it * 20).roundToInt() * 5), "chance") }, Modifier.weight(1f).semantics { contentDescription = "Chance of it" })
                        Text("${f.chance}%", Modifier.width(44.dp))
                    }
                    if (f.chance < 100) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Or else", Modifier.width(56.dp))
                        Choice("What follows otherwise", f.second.label, FollowAction.entries.map { it.label to it }) { set(f.copy(second = it)) }
                    }
                    Text("Its neighbours are the cells beside it on this track, up to the first empty place.", color = Studio.Dim, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = { TextButton(onClose) { Text("Done") } },
    )
}
