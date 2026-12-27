package com.riffforge.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio

/** What can be asked about the notes that are selected. */
enum class NoteDialog { Repeat, Transpose, Quantize, Swing, Humanize, Velocity }

/** Where a finger was held in a note editor: [beat] is in song time, and [note] whether it was on one. */
class HeldNote(val at: Offset, val beat: Double, val note: Boolean)

/** The menu of a held finger, where it was. */
@Composable
fun HeldNoteMenu(vm: DawViewModel, track: Track, held: HeldNote?, close: () -> Unit) {
    if (held == null) return
    Box(Modifier.offset { IntOffset(held.at.x.toInt(), held.at.y.toInt()) }.size(1.dp)) {
        DropdownMenu(true, close) {
            if (held.note) NoteItems(vm, track, close) else {
                MenuItem("Paste here", vm.clipboard.isNotEmpty()) { close(); vm.pasteAt(held.beat) }
                MenuItem("Select all", vm.region?.notes?.isNotEmpty() == true) { close(); vm.selectNotes { true } }
            }
            UndoItems(vm, close)
        }
    }
}

private enum class NotePage { Main, Arrange, Change }

/** Everything that can be done to the selected notes, laid out like [RegionItems]. */
@Composable
fun NoteItems(vm: DawViewModel, track: Track, close: () -> Unit) {
    val r = vm.region ?: return
    val ids = vm.notes
    val chosen = r.notes.filter { it.id in ids }
    if (chosen.isEmpty()) return
    var page by remember { mutableStateOf(NotePage.Main) }
    val item = @Composable { text: String, on: Boolean, f: () -> Unit -> MenuItem(text, on) { close(); f() } }
    val ask = @Composable { text: String, d: NoteDialog -> item(text, true) { vm.noteDialog = d } }
    val one = chosen.size == 1
    if (!one) Text("${chosen.size} notes", Modifier.padding(horizontal = 12.dp, vertical = 6.dp), color = Studio.Dim, style = MaterialTheme.typography.labelLarge)
    if (page != NotePage.Main) { MenuItem("‹ Back") { page = NotePage.Main }; HorizontalDivider() }
    when (page) {
        NotePage.Main -> {
            DeleteItem(if (one) "Delete note" else "Delete notes") { close(); vm.deleteChosenNotes() }
            item("Cut", true, vm::cutNotes)
            item("Copy", true, vm::copyNotes)
            item("Paste at playhead", vm.clipboard.isNotEmpty()) { vm.paste() }
            HorizontalDivider()
            item("Duplicate", true, vm::duplicateNotes)
            ask("Repeat…", NoteDialog.Repeat)
            ask("Transpose…", NoteDialog.Transpose)
            val muted = chosen.all { it.muted }
            item(if (muted) "Unmute" else "Mute", true) { vm.muteNotes(!muted) }
            HorizontalDivider()
            MenuItem("Repeat, join and select  ›") { page = NotePage.Arrange }
            MenuItem("Timing, speed and reverse  ›") { page = NotePage.Change }
        }
        NotePage.Arrange -> {
            item("Repeat to end of region", true, vm::fillWithNotes)
            item("Split at playhead", vm.canSplitNotes, vm::splitNotes)
            item("Join notes", r.canJoin(ids), vm::joinNotes)
            if (vm.cell == null) item("Set cycle to ${if (one) "note" else "notes"}", true, vm::cycleNotes)
            HorizontalDivider()
            item("Select all", true) { vm.selectNotes { true } }
            val pitches = chosen.map { it.pitch }.toSet()
            item("Select all of the same pitch", true) { vm.selectNotes { it.pitch in pitches } }
            item("Select everything after", true) { val from = chosen.minOf { it.start }; vm.selectNotes { it.start >= from - 1e-6 } }
        }
        NotePage.Change -> {
            ask("Quantize…", NoteDialog.Quantize)
            ask("Swing…", NoteDialog.Swing)
            ask("Humanize…", NoteDialog.Humanize)
            ask("Velocity…", NoteDialog.Velocity)
            vm.project.key?.let { k -> if (!track.instrument.isKit) item("Fit to ${k.name}", chosen.any { it.pitch !in k }, vm::fitNotesToKey) }
            if (track.instrument.isStringed) item("Alternate strokes", true, vm::alternateStrokes)
            HorizontalDivider()
            item("Double speed", true) { vm.stretchNotes(0.5) }
            item("Half speed", true) { vm.stretchNotes(2.0) }
            item("Reverse", !one, vm::reverseNotes)
        }
    }
}

@Composable
fun NoteDialogs(vm: DawViewModel) {
    val dialog = vm.noteDialog ?: return
    val close = { vm.noteDialog = null }
    val chosen = vm.region?.notes?.filter { it.id in vm.notes }.orEmpty()
    if (chosen.isEmpty()) { SideEffect(close); return }
    when (dialog) {
        NoteDialog.Repeat -> RepeatNotesDialog(vm, chosen.size, close)
        NoteDialog.Transpose -> TransposeDialog(-chosen.minOf { it.pitch }..127 - chosen.maxOf { it.pitch }, "In semitones.", close) { by -> vm.changeNotes { it.copy(pitch = it.pitch + by) } }
        NoteDialog.Quantize -> QuantizeDialog("Moves the start of each selected note to the nearest of these.", close) { vm.quantize(it) }
        NoteDialog.Swing -> SwingDialog(vm, close)
        NoteDialog.Humanize -> HumanizeDialog(close, vm::humanize)
        NoteDialog.Velocity -> VelocityDialog(close) { by -> vm.changeNotes { it.copy(velocity = it.velocity * by) } }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RepeatNotesDialog(vm: DawViewModel, count: Int, onClose: () -> Unit) {
    var times by remember { mutableIntStateOf(1) }
    val r = vm.region ?: return
    var spacing by remember { mutableStateOf(r.usualSpacing(vm.notes)) }
    val every = vm.project.spacing(r.id, vm.notes, spacing, vm.step)
    val end = (r.spanOf(vm.notes) ?: return).endInclusive + times * every
    Ask(if (count == 1) "Repeat note" else "Repeat $count notes", "Repeat", onClose, onDone = { vm.repeatNotes(times, every) }) {
        Text("How many more times?", color = Studio.Dim)
        TimesPicker(times) { times = it }
        Text("Each one starts", color = Studio.Dim)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { NoteSpacing.entries.forEach { s -> TextToggle(s.label, s.label, spacing == s, { spacing = s }, height = 40.dp, padding = 12.dp) } }
        if (end > r.length + 1e-6) Hint("The region grows to hold them all.")
    }
}
