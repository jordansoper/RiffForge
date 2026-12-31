package com.riffforge.ui

import com.riffforge.platform.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio
import kotlin.math.max
import kotlin.math.roundToInt

/** What can be asked about the regions that are chosen. */
enum class RegionDialog { Repeat, Transpose, Quantize, Humanize, Velocity, Rename, Colour, Loop, Bounce, Export, Strip, Hits, TakeFeel, GiveFeel }

@Composable
fun RegionMenu(vm: DawViewModel) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextToggle("Region", "Region actions", false, { open = true }, height = 26.dp)
        DropdownMenu(open, { open = false }) { RegionItems(vm) { open = false } }
    }
}

private enum class Page { Main, Arrange, Change, Audio }

/** Everything that can be done to the chosen regions, on a page and three more behind it. */
@Composable
fun RegionItems(vm: DawViewModel, close: () -> Unit) {
    val r = vm.region
    var page by remember { mutableStateOf(Page.Main) }
    val item = @Composable { text: String, on: Boolean, f: () -> Unit -> MenuItem(text, on) { close(); f() } }
    if (r == null) { MenuItem("Tap a region to select it first", false) {}; return }
    if (vm.cell != null) {
        DeleteItem("Delete cell") { close(); vm.deleteRegion() }
        if (r.generated) { HorizontalDivider(); ConvertItems(vm, r, close) }
        return
    }
    val all = vm.chosenRegions; val one = all.size == 1
    val notes = all.any { !it.second.isAudio }
    val ask = @Composable { text: String, on: Boolean, d: RegionDialog -> item(text, on) { vm.regionDialog = d } }
    if (!one) Text("${all.size} regions", Modifier.padding(horizontal = 12.dp, vertical = 6.dp), color = Studio.Dim, style = MaterialTheme.typography.labelLarge)
    if (page != Page.Main) { MenuItem("‹ Back") { page = Page.Main }; HorizontalDivider() }
    when (page) {
        Page.Arrange -> {
            item("Duplicate", true, vm::duplicateRegion)
            item("Repeat to end of song", true, vm::repeatToEnd)
            if (one) item("Join with next region", vm.project.joinable(r.id) != null, vm::joinRegion)
            item("Set cycle to ${if (one) "region" else "regions"}", true, vm::cycleRegions)
            if (one) item("Copy to Live Loops", true, vm::regionToGrid)
            if (one) ask("Save to loop library…", all[0].first.instrument.hasAudio, RegionDialog.Loop)
        }
        Page.Change -> {
            ask("Quantize…", notes, RegionDialog.Quantize)
            ask("Humanize…", notes, RegionDialog.Humanize)
            ask("Velocity…", notes, RegionDialog.Velocity)
            if (one) ask("Take its groove…", all[0].second.let { it.notes.isNotEmpty() || it.clip != null }, RegionDialog.TakeFeel)
            ask("Give it a groove…", notes || all.any { it.second.clip != null }, RegionDialog.GiveFeel)
            vm.project.key?.let { k -> item("Fit to ${k.name}", !vm.transposable.isEmpty(), vm::fitRegionsToKey) }
            if (one) vm.project.key?.let { val on = r.inKey != null; item("${if (on) "✓ " else ""}Follow the key of the song", !all[0].first.instrument.isKit) { vm.edit { it.followKey(r.id, !on) } } }
            HorizontalDivider()
            item("Double speed", true) { vm.stretchRegions(0.5) }
            item("Half speed", true) { vm.stretchRegions(2.0) }
            item("Reverse", !vm.busy, vm::reverseRegions)
            val clips = all.any { it.second.clip != null }
            ask("Strip silence…", clips, RegionDialog.Strip)
            ask("Split at hits…", clips, RegionDialog.Hits)
        }
        Page.Audio -> {
            ask("Bounce in place…", all.any { it.first.instrument.hasAudio }, RegionDialog.Bounce)
            ask("Export…", true, RegionDialog.Export)
        }
        Page.Main -> {
            DeleteItem(if (one) "Delete region" else "Delete regions") { close(); vm.deleteRegion() }
            item("Cut", true, vm::cutRegion)
            item("Copy", true, vm::copyRegion)
            item("Paste at playhead", vm.canPasteRegion(vm.track)) { vm.track?.let { vm.pasteRegion(it, vm.project.bars.down(max(0.0, vm.live.beat))) } }
            HorizontalDivider()
            ask("Repeat…", true, RegionDialog.Repeat)
            ask("Transpose…", !vm.transposable.isEmpty(), RegionDialog.Transpose)
            item(if (one) "Split region at playhead" else "Split regions at playhead", vm.canSplit, vm::splitRegion)
            if (one) item("Scissors…", !vm.gridShown && !vm.scissors, vm::toggleScissors) else item("Merge regions", vm.canMerge, vm::mergeRegions)
            val muted = all.all { it.second.muted }
            item(if (muted) "Unmute" else "Mute", true) { vm.muteRegions(!muted) }
            ask("Rename…", true, RegionDialog.Rename)
            ask("Colour…", true, RegionDialog.Colour)
            if (one) item("Add drums that follow it", !all[0].first.instrument.isKit, vm::drumsForRegion)
            HorizontalDivider()
            MenuItem("Repeat, join and cycle  ›") { page = Page.Arrange }
            MenuItem("Change notes and audio  ›") { page = Page.Change }
            MenuItem("Bounce and export  ›") { page = Page.Audio }
            if (vm.picked == null) item("Select more regions", !vm.gridShown, vm::startPicking)
            if (one) SingleItems(vm, all[0].second, close)
        }
    }
}

@Composable
private fun SingleItems(vm: DawViewModel, r: Region, close: () -> Unit) {
    val item = @Composable { text: String, on: Boolean, f: () -> Unit -> MenuItem(text, on) { close(); f() } }
    if (r.isFolder) {
        HorizontalDivider()
        item("Flatten take folder", true, vm::flattenTakes)
        item("Unpack takes to new tracks", true, vm::unpackTakes)
    } else if (vm.project.overlapping(r.id).isNotEmpty()) item("Pack overlapping regions as takes", true, vm::packRegion)
    if (r.isAudio) { HorizontalDivider(); item("Fades and crossfade…", true) { vm.fading = r.id } }
    if (r.generated) { HorizontalDivider(); ConvertItems(vm, r, close) }
    r.clip?.let { clip ->
        HorizontalDivider()
        Column(Modifier.padding(horizontal = 12.dp).width(200.dp)) {
            Text("Clip level ${gainText(clip.gain)} dB", style = MaterialTheme.typography.labelMedium)
            MiniFader(clip.gain, Studio.Accent, "Clip level", { g -> vm.edit("clip${r.id}") { p -> p.updateRegion(r.id) { it.copy(clip = clip.copy(gain = g)) } } }, Modifier.fillMaxWidth())
        }
    }
}

/** While several regions are being selected: how many there are, and what to do with them. */
@Composable
fun PickBar(vm: DawViewModel, wide: Boolean) {
    val n = vm.picked?.size ?: return
    var open by remember { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxWidth().background(Studio.Panel)) { val room = maxWidth; Column {
        HorizontalDivider(color = Studio.Line)
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            Text(if (n == 0) "Tap regions, or drag a box around them" else "$n selected", Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
            if (wide && n > 0 && room >= 560.dp) {
                TextToggle("Merge", "Merge the selected regions", false, vm::mergeRegions, height = 40.dp)
                TextToggle("Split", "Split the selected regions at the playhead", false, vm::splitRegion, height = 40.dp)
            }
            if (wide && n > 0 && room >= 720.dp) {
                TextToggle("Repeat…", "Repeat the selected regions", false, { vm.regionDialog = RegionDialog.Repeat }, height = 40.dp)
                TextToggle("Copy", "Copy the selected regions", false, vm::copyRegion, height = 40.dp)
                TextToggle("Delete", "Delete the selected regions", false, vm::deleteRegion, height = 40.dp)
            }
            TextToggle("Track", "Select all on this track", false, vm::pickTrack, height = 40.dp)
            TextToggle("All", "Select all regions", false, vm::pickAll, height = 40.dp)
            Box {
                TextToggle("Options", "Options for the selected regions", n > 0, { open = n > 0 }, height = 40.dp)
                DropdownMenu(open, { open = false }) { RegionItems(vm) { open = false } }
            }
            TextToggle("Done", "Stop selecting regions", false, vm::stopPicking, height = 40.dp)
        }
    } }
}

/** While the scissors are out. */
@Composable
fun ScissorsBar(vm: DawViewModel) = Column(Modifier.fillMaxWidth().background(Studio.Panel)) {
    HorizontalDivider(color = Studio.Line)
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        Text(if (vm.cutEqually) "Touch where the first part ends" else "Touch a region to cut it. Slide to aim.", Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
        TextToggle("Equal parts", "Cut into equal parts", vm.cutEqually, { vm.cutEqually = !vm.cutEqually }, height = 40.dp)
        TextToggle("Done", "Put the scissors away", false, vm::stopCutting, height = 40.dp)
    }
}

// --- Dialogs -----------------------------------------------------------------------------------------------

/** Always composed, as the save dialogs need somewhere to return to. */
@Composable
fun RegionDialogs(vm: DawViewModel) {
    val toast = rememberToast()
    var bits by remember { mutableIntStateOf(24) }
    val saveAudio = rememberSave(FileKind.Wav) { vm.exportRegions(it, bits) }
    val saveMidi = rememberSave(FileKind.Midi) { vm.exportRegionsMidi(it, toast) }
    val dialog = vm.regionDialog ?: return
    val close = { vm.regionDialog = null }
    val all = vm.chosenRegions
    if (all.isEmpty()) { SideEffect(close); return }
    val name = all[0].let { (t, r) -> r.name ?: t.name }
    when (dialog) {
        RegionDialog.Repeat -> RepeatDialog(vm, close)
        RegionDialog.Transpose -> TransposeDialog(vm.transposable, "In semitones. Drums stay as they are, and audio lasts as long as before." + if (all.any { it.second.session != null || it.second.motion != null }) " A session player's or chord region becomes a MIDI region, as it would play the old notes again." else "", close, vm::transposeRegions)
        RegionDialog.Quantize -> QuantizeDialog("Moves the start of every note to the nearest of these. Recordings are quantized with Flex, in their editor.", close, vm::quantizeRegions)
        RegionDialog.Humanize -> HumanizeDialog(close, vm::humanizeRegions)
        RegionDialog.Velocity -> VelocityDialog(close, vm::scaleVelocity)
        RegionDialog.Rename -> NameDialog(if (all.size == 1) "Rename region" else "Rename ${all.size} regions", name, close, onDone = vm::nameRegions)
        RegionDialog.Colour -> ColourDialog(all.map { it.second.color }.distinct().singleOrNull(), "Same as the track", Studio.track(all[0].first), close, vm::colorRegions)
        RegionDialog.Loop -> SaveLoopDialog(vm, all[0].first, all[0].second, close)
        RegionDialog.Strip -> StripDialog(vm, close)
        RegionDialog.Hits -> HitsDialog(vm, close)
        RegionDialog.TakeFeel -> TakeFeelDialog(vm, all[0].second, name, close)
        RegionDialog.GiveFeel -> GiveFeelDialog(vm, close)
        RegionDialog.Bounce -> BounceDialog(all, close, vm::bounce)
        RegionDialog.Export -> ExportDialog(all, bits, { bits = it }, close, { saveAudio("${name.fileName()}.wav") }) { saveMidi("${name.fileName()}.mid") }
    }
}

@Composable
internal fun Ask(title: String, done: String, onClose: () -> Unit, enabled: Boolean = true, onDone: () -> Unit, content: @Composable ColumnScope.() -> Unit) = AlertDialog(
    onClose, title = { Text(title) }, text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp), content = content) },
    confirmButton = { TextButton({ onClose(); onDone() }, enabled = enabled) { Text(done) } },
    dismissButton = { TextButton(onClose) { Text("Cancel") } },
)

@Composable
internal fun Hint(text: String) = Text(text, color = Studio.Dim, style = MaterialTheme.typography.bodySmall)

private const val MaxRepeats = 64

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TimesPicker(times: Int, onChange: (Int) -> Unit) {
    Stepper("$times", "Fewer", "More", { if (times > 1) onChange(times - 1) }) { if (times < MaxRepeats) onChange(times + 1) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { listOf(1, 3, 7, 15, 31).forEach { n -> TextToggle("$n", "Repeat $n times", times == n, { onChange(n) }, height = 40.dp, padding = 14.dp) } }
}

@Composable
private fun RepeatDialog(vm: DawViewModel, onClose: () -> Unit) {
    var times by remember { mutableIntStateOf(1) }
    val span = vm.project.spanOf(vm.chosen) ?: return
    val end = span.endInclusive + times * (span.endInclusive - span.start)
    val ids = vm.chosen.toSet()
    val others = vm.chosenRegions.map { it.first }.distinctBy { it.id }.any { t -> t.regions.any { it.id !in ids && it.start < end - 1e-6 && it.end > span.endInclusive + 1e-6 } }
    Ask(if (ids.size == 1) "Repeat region" else "Repeat ${ids.size} regions", "Repeat", onClose, onDone = { vm.repeatRegions(times) }) {
        Text("How many more times?", color = Studio.Dim)
        TimesPicker(times) { times = it }
        Hint("The last one ends in bar ${vm.project.bars.bar(max(0.0, end - 1e-3)) + 1}." + if (others) " Other regions are in the way, and will sound at the same time." else "")
    }
}

@Composable
internal fun TransposeDialog(range: IntRange, about: String, onClose: () -> Unit, onDone: (Int) -> Unit) {
    var by by remember { mutableIntStateOf(0) }
    val move = { n: Int -> if (by + n in range) by += n }
    Ask("Transpose by", "Transpose", onClose, by != 0, { onDone(by) }) {
        Stepper(if (by > 0) "+$by" else "$by", "Semitone down", "Semitone up", { move(-1) }) { move(1) }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TextToggle("Octave down", "Octave down", false, { move(-12) }, height = 40.dp)
            TextToggle("Octave up", "Octave up", false, { move(12) }, height = 40.dp)
        }
        Hint(about)
    }
}

private val Grids = listOf("1/4" to 1.0, "1/8" to 0.5, "1/8 triplet" to 1.0 / 3, "1/16" to 0.25, "1/16 triplet" to 1.0 / 6, "1/32" to 0.125)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun QuantizeDialog(about: String, onClose: () -> Unit, onDone: (Double) -> Unit) {
    var grid by remember { mutableDoubleStateOf(0.25) }
    Ask("Quantize notes", "Quantize", onClose, onDone = { onDone(grid) }) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { Grids.forEach { (name, g) -> TextToggle(name, "Quantize to $name", grid == g, { grid = g }, height = 40.dp, padding = 12.dp) } }
        Hint(about)
    }
}

@Composable
internal fun VelocityDialog(onClose: () -> Unit, onDone: (Float) -> Unit) {
    var percent by remember { mutableFloatStateOf(100f) }
    Ask("Velocity", "Apply", onClose, percent.roundToInt() != 100, { onDone(percent.roundToInt() / 100f) }) {
        Text("${percent.roundToInt()}%", style = MaterialTheme.typography.titleLarge)
        Slider(percent, { percent = it }, Modifier.semantics { contentDescription = "Velocity" }, valueRange = 25f..200f)
        Hint("Below 100% every note is softer, and above it harder. Notes that reach the top stay there.")
    }
}

private val ColourNames = listOf("Orange", "Blue", "Yellow", "Green", "Purple", "Teal", "Pink", "Olive", "Red", "Brown", "Grey", "Slate")

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColourDialog(now: Int?, none: String, usual: Color, onClose: () -> Unit, onDone: (Int?) -> Unit) = AlertDialog(
    onClose, title = { Text("Colour") },
    text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Studio.colors.forEachIndexed { i, c ->
                    Box(Modifier.size(44.dp).clip(CircleShape).background(c).then(if (i == now) Modifier.border(3.dp, Color.White, CircleShape) else Modifier)
                        .clickable(role = Role.Button) { onClose(); onDone(i) }.semantics { contentDescription = ColourNames[i]; selected = i == now })
                }
            }
            TextToggle(none, none, now == null, { onClose(); onDone(null) }, height = 40.dp, padding = 12.dp, active = usual)
        }
    },
    confirmButton = { TextButton(onClose) { Text("Cancel") } },
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BounceDialog(all: List<Pair<Track, Region>>, onClose: () -> Unit, onDone: (Boolean, Bounced) -> Unit) {
    var plugins by remember { mutableStateOf(true) }
    var then by remember { mutableStateOf(Bounced.Mute) }
    val tracks = all.map { it.first }.distinctBy { it.id }
    Ask("Bounce in place", "Bounce", onClose, onDone = { onDone(plugins, then) }) {
        Hint(if (tracks.size == 1) "Turns this into a recording on a new track below." else "Turns these into recordings, each on a new track below its own.")
        Text("Plug-ins")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TextToggle("In the recording", "Plug-ins in the recording", plugins, { plugins = true }, height = 40.dp)
            TextToggle("On the new track", "Plug-ins on the new track", !plugins, { plugins = false }, height = 40.dp)
        }
        Text("The old regions")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { Bounced.entries.forEach { b -> TextToggle(b.label, b.label, then == b, { then = b }, height = 40.dp) } }
        Hint("Volume, pan and sends are copied to the new track." + if (tracks.any { !it.instrument.hasAudio }) " External MIDI is left out: its sound is made by another device." else "")
    }
}

@Composable
private fun ExportDialog(all: List<Pair<Track, Region>>, bits: Int, onBits: (Int) -> Unit, onClose: () -> Unit, onAudio: () -> Unit, onMidi: () -> Unit) {
    val sound = all.any { it.first.instrument.hasAudio }; val notes = all.any { it.second.notes.isNotEmpty() }
    var midi by remember { mutableStateOf(!sound) }
    Ask(if (all.size == 1) "Export region" else "Export ${all.size} regions", "Save", onClose, if (midi) notes else sound, { if (midi) onMidi() else onAudio() }) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TextToggle("Audio", "Export as audio", !midi, { midi = false }, height = 40.dp, padding = 14.dp)
            TextToggle("MIDI", "Export as MIDI", midi, { midi = true }, height = 40.dp, padding = 14.dp)
        }
        if (midi) Hint(if (notes) "Starts with the bar the region is in, with the tempo from there on." else "There are no notes here to save.")
        else {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { listOf(24, 16, 32).forEach { b -> TextToggle(if (b == 32) "32-bit float" else "$b-bit", "$b-bit", bits == b, { onBits(b) }, height = 40.dp) } }
            Hint("Sounds as it does in the mix, with all plug-ins, and rings out at the end.")
        }
    }
}

@Composable
internal fun Stepper(value: String, less: String, more: String, onLess: () -> Unit, onMore: () -> Unit) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    TextToggle("−", less, false, onLess, height = 44.dp)
    Text(value, Modifier.width(56.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.titleLarge)
    TextToggle("+", more, false, onMore, height = 44.dp)
}
