package com.riffforge.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import kotlin.math.abs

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
            DropdownMenuItem({ Text("Tuning and strings…") }, { open = false; making = true })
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
    if (making) TuningDialog(vm, bass, current, { making = false }) { making = false; if (!it.isPreset(bass)) vm.saveTuning(bass, it); onChoose(it) }
}

/** The tuning of a track, which can be changed at any time. */
@Composable
fun TuningMenu(vm: DawViewModel, track: Track) {
    var chosen by remember { mutableStateOf<Tuning?>(null) }
    TuningChoice(vm, track.instrument.isBass, track.currentTuning) { chosen = it }
    chosen?.let { Retune(vm, track, it) { chosen = null } }
}

/** The same without its button. */
@Composable
fun TrackTuning(vm: DawViewModel, track: Track, onClose: () -> Unit) {
    var chosen by remember { mutableStateOf<Tuning?>(null) }
    val to = chosen; val bass = track.instrument.isBass
    if (to == null) TuningDialog(vm, bass, track.currentTuning, onClose) { if (!it.isPreset(bass)) vm.saveTuning(bass, it); chosen = it }
    else Retune(vm, track, to, onClose)
}

private fun Tuning.isPreset(bass: Boolean) = this in (if (bass) BassTunings else GuitarTunings)

/** Asks what becomes of the notes there are, if any. */
@Composable
private fun Retune(vm: DawViewModel, track: Track, to: Tuning, onClose: () -> Unit) {
    val asks = remember(to) { to.strings != track.strings && track.material.any { it.notes.isNotEmpty() && !it.generated } }
    if (!asks) { LaunchedEffect(to) { vm.edit { it.retune(track.id, to, false) }; onClose() }; return }
    val by = remember(to) { tuningShift(track.strings, to.strings) }
    val done = { frets: Boolean -> onClose(); vm.edit { it.retune(track.id, to, frets) } }
    @Composable
    fun Option(title: String, about: String, frets: Boolean) {
        val lost = remember(to) { vm.project.lostBy(track.id, to, frets) }
        Surface({ done(frets) }, Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp), color = Studio.Raised) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(about, style = MaterialTheme.typography.bodyMedium, color = Studio.Dim)
                if (lost > 0) Text(if (lost == 1) "1 note will not fit on the strings" else "$lost notes will not fit on the strings", style = MaterialTheme.typography.bodyMedium, color = Studio.Cycle)
            }
        }
    }
    AlertDialog(
        onClose, title = { Text("Change to ${to.name}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("What should happen to the notes of ${track.name}?")
                Option("Transpose", "Same frets. " + when {
                    by == null -> "Each note moves with its string"
                    by == 0 -> "It sounds the same"
                    else -> "It sounds ${abs(by)} semitone${if (abs(by) == 1) "" else "s"} ${if (by < 0) "lower" else "higher"}"
                }, true)
                Option("Keep the notes", "Same sound. The frets change to suit", false)
            }
        },
        confirmButton = { TextButton(onClose) { Text("Cancel") } },
    )
}

/** Another number of strings: more go on below, and on a bass with five above. */
internal fun List<Int>.withStrings(count: Int, bass: Boolean): List<Int> {
    var s = this
    while (s.size < count) s = if (bass && s.size == 5) s + minOf(s.last() + 5, HighestString) else listOf(maxOf(s.first() - 5, LowestString)) + s
    while (s.size > count) s = if (bass && s.size == 6) s.dropLast(1) else s.drop(1)
    return s
}

/** Each string a semitone at a time, highest at the top as in tab. */
@Composable
private fun TuningDialog(vm: DawViewModel, bass: Boolean, from: Tuning, onClose: () -> Unit, onDone: (Tuning) -> Unit) {
    val presets = if (bass) BassTunings else GuitarTunings
    var name by remember { mutableStateOf(if (from in presets) "My tuning" else from.name) }
    var strings by remember { mutableStateOf(from.strings) }
    val preset = presets.find { it.strings == strings }
    val taken = preset == null && presets.any { it.name.equals(name.trim(), true) }
    AlertDialog(
        onClose, modifier = Modifier.wideDialog(), properties = WideDialog, title = { Text("Tuning and strings") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                    Text("Strings", style = MaterialTheme.typography.labelLarge, color = Studio.Dim)
                    StringCount.forEach { n -> TextToggle("$n", "$n strings", strings.size == n, { strings = strings.withStrings(n, bass) }, height = 36.dp, padding = 11.dp) }
                }
                if (preset != null) Text(preset.name, style = MaterialTheme.typography.titleMedium) else OutlinedTextField(name, { name = it.take(30) }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true, isError = taken, supportingText = if (taken) ({ Text("A preset has this name") }) else null)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val own = vm.tunings.filter { it.bass == bass }.map { it.tuning }
                    Choice("Ready-made tunings", "Tunings", (own + presets).map { it.about() to it }) { t -> strings = t.strings; name = if (t in own) t.name else "My tuning" }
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
        confirmButton = { TextButton({ onDone(preset ?: Tuning(name.trim(), strings)) }, enabled = preset != null || name.isNotBlank() && !taken) { Text("Use tuning") } },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}
