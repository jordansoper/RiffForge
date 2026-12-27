package com.riffforge.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.riffforge.R
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio

private const val LowestString = 16
private const val HighestString = 84
private val StringCount = 3..10

private fun Tuning.about() = "$name  (${strings.joinToString(" ") { noteName(it) }})"

/** Presets, the player's own tunings, and making a new one. */
@Composable
fun TuningChoice(vm: DawViewModel, bass: Boolean, current: Tuning, onChoose: (Tuning) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var making by remember { mutableStateOf(false) }
    val own = vm.tunings.filter { it.bass == bass }.map { it.tuning }
    Box {
        TextToggle("${current.name} ▾", "Tuning: ${current.name}", false, { open = true }, height = 36.dp, padding = 10.dp)
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem({ Text("Custom tuning…") }, { open = false; making = true })
            HorizontalDivider()
            own.forEach { t ->
                DropdownMenuItem(
                    { Text(t.about()) }, { open = false; onChoose(t) },
                    trailingIcon = { StudioButton(R.drawable.ic_delete, "Forget ${t.name}", { vm.forgetTuning(bass, t) }, size = 32.dp) },
                )
            }
            if (own.isNotEmpty()) HorizontalDivider()
            (if (bass) BassTunings else GuitarTunings).forEach { t -> DropdownMenuItem({ Text(t.about()) }, { open = false; onChoose(t) }) }
        }
    }
    if (making) TuningDialog(vm, bass, current, { making = false }) { vm.saveTuning(bass, it); onChoose(it) }
}

/** Each string a semitone at a time, highest at the top as in tab. */
@Composable
private fun TuningDialog(vm: DawViewModel, bass: Boolean, from: Tuning, onClose: () -> Unit, onDone: (Tuning) -> Unit) {
    val presets = if (bass) BassTunings else GuitarTunings
    var name by remember { mutableStateOf(if (from in presets) "My tuning" else from.name) }
    var strings by remember { mutableStateOf(from.strings) }
    val taken = presets.any { it.name.equals(name.trim(), true) }
    AlertDialog(
        onClose, modifier = Modifier.wideDialog(), properties = WideDialog, title = { Text("Custom tuning") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(name, { name = it.take(30) }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true, isError = taken, supportingText = if (taken) ({ Text("A preset has this name") }) else null)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextToggle("All down", "Tune all strings down a semitone", false, { if (strings.min() > LowestString) strings = strings.map { it - 1 } }, height = 36.dp)
                    TextToggle("All up", "Tune all strings up a semitone", false, { if (strings.max() < HighestString) strings = strings.map { it + 1 } }, height = 36.dp)
                }
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp)) {
                    if (strings.size < StringCount.last) TextToggle("Add high string", "Add high string", false, { strings = strings + (strings.last() + 5).coerceAtMost(HighestString) }, height = 36.dp)
                    strings.indices.reversed().forEach { i ->
                        val number = strings.size - i  // players count from the thinnest
                        val set = { to: Int -> if (to in LowestString..HighestString) { strings = strings.toMutableList().also { it[i] = to }; vm.preview(to) } }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("String $number", Modifier.width(66.dp), style = MaterialTheme.typography.labelLarge, color = Studio.Dim)
                            TextToggle("−", "String $number down", false, { set(strings[i] - 1) }, height = 40.dp)
                            Text(noteName(strings[i]), Modifier.width(44.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium)
                            TextToggle("+", "String $number up", false, { set(strings[i] + 1) }, height = 40.dp)
                            if (strings.size > StringCount.first && (i == 0 || i == strings.lastIndex)) StudioButton(R.drawable.ic_delete, "Remove string $number", { strings = strings.filterIndexed { k, _ -> k != i } }, size = 36.dp)
                        }
                    }
                    if (strings.size < StringCount.last) TextToggle("Add low string", "Add low string", false, { strings = listOf((strings.first() - 5).coerceAtLeast(LowestString)) + strings }, height = 36.dp)
                }
            }
        },
        confirmButton = { TextButton({ onClose(); onDone(Tuning(name.trim(), strings)) }, enabled = name.isNotBlank() && !taken) { Text("Use tuning") } },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}
