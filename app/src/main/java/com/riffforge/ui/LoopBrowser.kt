package com.riffforge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.riffforge.R
import com.riffforge.model.*
import com.riffforge.platform.painterResource
import com.riffforge.storage.LoopShelf
import com.riffforge.ui.theme.Studio
import kotlin.math.roundToInt

private const val Favourites = "★ Favourites"
private const val Mine = "My loops"
private const val Sung = "Audio"

/** What is looked at in the loop library, and where a loop goes: the song, or a cell of [track] and [scene]. */
class LoopDesk(val track: Long? = null, val scene: Long? = null) {
    var family by mutableStateOf(SoundGroup.Drums.label)
    /** Null is every style. */
    var style by mutableStateOf<String?>(null)
    var search by mutableStateOf("")
    var times by mutableIntStateOf(1)
    /** On the selected track rather than a new one, where that can play it. */
    var here by mutableStateOf(false)
}

private val SongLoop.family get() = instrument.group?.label ?: if (instrument == Instrument.Audio) Sung else SoundGroup.Synths.label
private fun SongLoop.fits(search: String): Boolean { val text = "$name $style $sound ${instrument.label} $family"; return search.split(' ').all { text.contains(it, ignoreCase = true) } }

/** Beats and phrases to build a song from, and the player's own. A tap plays one, with the song if that is playing; + puts it in. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LoopBrowser(vm: DawViewModel, d: LoopDesk) {
    val shelf = vm.loopShelf
    // Each with the name it has among the favourites.
    val own = shelf.loops.map { LoopShelf.Own + it.name to it }
    val into = d.scene?.let { vm.project.track(d.track) }
    val all = (own + LoopBook.map { it.name to it }).filter { into == null || into.takes(it.second) }
    val words = d.search.trim()
    val shown = when {
        words.isNotEmpty() -> all.filter { it.second.fits(words) }
        d.family == Favourites -> all.filter { it.first in shelf.favourites }
        d.family == Mine -> all.filter { it.first.startsWith(LoopShelf.Own) }
        else -> all.filter { it.second.family == d.family }
    }.filter { d.style == null || it.second.style == d.style }
    val on = vm.track
    var importing by remember { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf(false) }
    AlertDialog(
        vm::closeLoops, modifier = Modifier.wideDialog(), properties = WideDialog,
        title = { Text(if (into == null) "Loop library" else "Loop for ${into.name}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(d.search, { d.search = it.take(40) }, Modifier.fillMaxWidth(), placeholder = { Text("Search all loops") }, singleLine = true,
                    trailingIcon = if (d.search.isEmpty()) null else { { TextButton({ d.search = "" }) { Text("Clear") } } })
                // Folded there is no room for these in rows.
                if (words.isEmpty()) {
                    val families = listOf(Favourites, Mine) + (SoundGroup.entries.map { it.label } + Sung).filter { f -> all.any { it.second.family == f } }
                    LaunchedEffect(families) { if (d.family !in families) d.family = families.getOrElse(2) { Mine } }
                    val chips = @Composable { families.forEach { f -> TextToggle(f, "Loops: ${f.removePrefix("★ ")}", d.family == f, { d.family = f }, height = 36.dp, padding = 10.dp) } }
                    if (LocalRoomy.current) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { chips() }
                    else Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp)) { chips() }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Choice("Style: ${d.style ?: "all"}", d.style ?: "All styles", listOf("All styles" to null) + all.map { it.second.style }.distinct().sorted().map { it to it }) { d.style = it }
                    Spacer(Modifier.weight(1f))
                    if (into == null || into.instrument == Instrument.Audio) TextToggle("Add audio…", "Make a loop of an audio file", false, { vm.endTry(); picking = true }, height = 36.dp, padding = 10.dp)
                }
                LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(shown, key = { it.first }) { (key, l) ->
                        LoopRow(vm, l, key in shelf.favourites, { vm.markLoop(key) }, if (key.startsWith(LoopShelf.Own)) ({ vm.forgetLoop(l) }) else null) {
                            if (into != null) { vm.loopToCell(l, into.id, d.scene); vm.closeLoops() }
                            else vm.putLoop(l, d.times, on?.takeIf { d.here && it.takes(l) }?.id)
                        }
                    }
                }
                if (shown.isEmpty()) Text(
                    when { words.isNotEmpty() || d.style != null -> "There is no such loop here."; d.family == Mine -> "Loops you save from a region or make of an audio file are listed here, in every project."; else -> "Tap ☆ beside a loop to keep it here." },
                    color = Studio.Dim,
                )
                if (into == null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextToggle("New track", "Put loops on a new track", !d.here, { d.here = false }, height = 40.dp, padding = 10.dp)
                    if (on != null && (on.instrument.hasNotes || on.instrument == Instrument.Audio)) TextToggle("Selected track", "Put loops on ${on.name}, with its own sound", d.here, { d.here = true }, height = 40.dp, padding = 10.dp)
                    Spacer(Modifier.weight(1f))
                    Choice("Times: ${d.times}", "× ${d.times}", listOf(1, 2, 3, 4, 6, 8, 12, 16).map { "× $it" to it }) { d.times = it }
                }
                Hint("Tap a loop to hear it. + puts it at the playhead, in the key and tempo of the song. Loops whose names begin alike go together.")
            }
        },
        confirmButton = { TextButton(vm::closeLoops) { Text("Done") } },
        dismissButton = { TextButton(vm::undo, enabled = vm.canUndo) { Text("Undo") } },
    )
    if (picking) AudioPicker(vm, "Audio for a loop", null, { picking = false }) { importing = it }
    importing?.let { f -> AudioLoopDialog(vm, f) { importing = null } }
}

private fun SongLoop.about(p: Project): String {
    val bars = region.length / meter.barLength
    val long = if (bars >= 1 && kotlin.math.abs(bars - bars.roundToInt()) < 1e-6) "${bars.roundToInt()} ${if (bars < 1.5) "bar" else "bars"}" else "${"%.4g".format(region.length)} beats"
    return listOfNotNull(style, sound ?: if (instrument == Instrument.Audio) null else instrument.label, long, meter.toString().takeIf { meter != p.timeSignature }, key?.short).joinToString(" · ")
}

@Composable
private fun LoopRow(vm: DawViewModel, l: SongLoop, favourite: Boolean, onFavourite: () -> Unit, onForget: (() -> Unit)?, onAdd: () -> Unit) {
    val on = vm.tried == l
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(if (on) Studio.Accent else Studio.Raised)
            .clickable(role = Role.Button) { vm.tryLoop(l) }.semantics { selected = on; contentDescription = if (on) "Stop ${l.name}" else "Hear ${l.name}" }.padding(start = 12.dp, end = 4.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        val color = if (on) Color.Black else Studio.Text
        Icon(painterResource(if (on) R.drawable.ic_stop else l.instrument.icon), null, Modifier.size(22.dp), tint = color)
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            Text(l.name, color = color, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(l.about(vm.project), color = if (on) Color.Black.copy(alpha = 0.7f) else Studio.Dim, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Row {
            if (onForget != null) Mark("✕", "Forget ${l.name}", color, onForget)
            Mark(if (favourite) "★" else "☆", if (favourite) "Remove ${l.name} from favourites" else "Add ${l.name} to favourites", if (favourite && !on) Studio.Cycle else color, onFavourite)
            Mark("+", "Put in ${l.name}", color, onAdd)
        }
    }
}

private val LoopStyles = (GrooveStyle.entries.map { it.label } + listOf("Cinematic", "Ambient", "World", "Classical", "Vocal", "Effects")).sorted()

@Composable
private fun KeyChoice(key: SongKey?, onChange: (SongKey?) -> Unit) = Choice(
    "Key: ${key?.name ?: "none"}", key?.name ?: "No key",
    listOf<Pair<String, SongKey?>>("No key" to null) + listOf(Scale.Major, Scale.Minor).flatMap { s -> (0..11).map { SongKey(it, s) } }.map { it.name to it }, onChange,
)

/** Asks what an audio file is, for it to follow the tempo and the key. */
@Composable
private fun AudioLoopDialog(vm: DawViewModel, file: String, onClose: () -> Unit) {
    val bar = vm.project.timeSignature.barLength
    val called = file.removeSuffix(".wav")
    var seconds by remember { mutableDoubleStateOf(0.0) }
    var beats by remember { mutableDoubleStateOf(bar) }
    var name by remember { mutableStateOf(called.take(60)) }
    var style by remember { mutableStateOf("Pop") }
    var key by remember { mutableStateOf(guessKey(called)) }
    var mode by remember { mutableStateOf(if (key == null) FlexMode.Slicing else FlexMode.Polyphonic) }
    LaunchedEffect(file) { vm.measure(file) { seconds = it; beats = guessBeats(called, it, vm.project.bpm.toDouble(), bar) } }
    val bpm = if (seconds > 0) beats * 60 / seconds else 0.0
    AlertDialog(
        onClose, modifier = Modifier.wideDialog(), properties = WideDialog, title = { Text("Loop from audio") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(name, { name = it.take(60) }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
                Text("It lasts so many beats")
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Stepper("%.4g".format(beats), "A beat fewer", "A beat more", { if (beats > 1) beats -= 1 }) { if (beats < 512) beats += 1 }
                    TextToggle("÷2", "Half as many beats", false, { if (beats >= 2) beats /= 2 }, height = 40.dp, padding = 12.dp)
                    TextToggle("×2", "Twice as many beats", false, { if (beats <= 256) beats *= 2 }, height = 40.dp, padding = 12.dp)
                }
                Text("%.2f seconds, so it was made at %.1f BPM".format(seconds, bpm), color = if (bpm in 40.0..250.0) Studio.Dim else Studio.Record)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    KeyChoice(key) { key = it }
                    Choice("Style: $style", style, LoopStyles.map { it to it }) { style = it }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("Rhythm" to FlexMode.Slicing, "One voice" to FlexMode.Monophonic, "Chords" to FlexMode.Polyphonic).forEach { (n, m) -> TextToggle(n, "It is ${n.lowercase()}", mode == m, { mode = m }, height = 40.dp, padding = 12.dp) }
                }
                Hint("Without a key it stays at its own pitch, which suits drums.")
            }
        },
        confirmButton = { TextButton({ onClose(); vm.saveLoop(audioLoop(name.trim(), style, file, seconds, beats, mode, key, vm.project.timeSignature)); vm.loops?.let { it.search = ""; it.style = null; it.family = Mine } }, enabled = seconds > 0 && name.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}

/** Asks what to call a region in the loop library. */
@Composable
internal fun SaveLoopDialog(vm: DawViewModel, t: Track, r: Region, onClose: () -> Unit) {
    val pitched = !t.instrument.isKit && vm.project.key != null
    var name by remember { mutableStateOf(r.name ?: t.name) }
    var style by remember { mutableStateOf("Pop") }
    var follow by remember { mutableStateOf(pitched) }
    AlertDialog(
        onClose, modifier = Modifier.wideDialog(), properties = WideDialog, title = { Text("Save to the loop library") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(name, { name = it.take(60) }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
                Choice("Style: $style", style, LoopStyles.map { it to it }) { style = it }
                if (pitched) Check("Follow the key of the song", "Moved to the key of whatever song it is put in.", follow) { follow = it }
                Hint("It is kept with the sound and plug-ins of ${t.name}, for every project." + if (!pitched && !t.instrument.isKit) " Give the song a key first for it to follow the key of others." else "")
            }
        },
        confirmButton = { TextButton({ onClose(); vm.saveLoopOf(r.id, name.trim(), style, follow) }, enabled = name.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}
