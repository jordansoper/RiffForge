package com.riffforge.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import com.riffforge.platform.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.riffforge.R
import com.riffforge.audio.AudioController
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio
import kotlin.math.roundToInt

private val CellWidth = 108.dp
private val StopWidth = 40.dp

/** The Live Loops grid: a row for each track, a column for each scene. */
@Composable
fun LoopGrid(vm: DawViewModel, compact: Boolean, onOpenCell: () -> Unit, modifier: Modifier = Modifier) {
    val headerWidth = if (compact) 148.dp else 200.dp
    val across = rememberScrollState()
    Column(modifier.background(Studio.Window)) {
        Row(Modifier.fillMaxWidth().height(44.dp).background(Studio.Panel), verticalAlignment = Alignment.CenterVertically) {
            Corner(vm, Modifier.width(headerWidth))
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(end = 6.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
                Choice("Cells start on the next ${vm.project.grid.label}", vm.project.grid.label, LaunchGrid.entries.map { it.label to it }) { g -> vm.edit { it.copy(grid = g) } }
                TextToggle(if (compact) "● Rec" else "● Record performance", "Record performance into the song", vm.performing, { vm.press(MidiTarget(MidiDoes.Perform)) }, active = Studio.Record, height = 36.dp)
                TextToggle(if (compact) "Stop" else "Stop all", "Stop all cells", false, { vm.press(MidiTarget(MidiDoes.StopCells)) }, height = 36.dp)
            }
        }
        if (vm.lines.isEmpty()) { EmptyHint("Add a track with + to start writing."); return@Column }
        Row(Modifier.fillMaxWidth().height(38.dp).background(Studio.Panel)) {
            Row(Modifier.width(headerWidth + StopWidth).fillMaxHeight().padding(horizontal = 8.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text("Scenes", style = MaterialTheme.typography.labelLarge, color = Studio.Dim)
                TextToggle("+", "Add scene", false, { vm.edit { it.addScene() } }, height = 30.dp)
            }
            Row(Modifier.weight(1f).horizontalScroll(across)) { vm.project.scenes.forEach { s -> key(s.id) { SceneHeader(vm, s) } } }
        }
        Row(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Column(Modifier.width(headerWidth)) {
                vm.lines.forEach { l -> key(l.id) { if (l.stack != null) StackHeader(vm, l.stack, compact, RowHeight) else TrackHeader(vm, l.track!!, compact, l.inside) } }
            }
            Column(Modifier.width(StopWidth)) { vm.lines.forEach { l -> key(l.id) { Box(Modifier.size(StopWidth, RowHeight), Alignment.Center) { l.own?.let { TurnButton(vm, it) } } } } }
            Cells(vm, across, onOpenCell, Modifier.weight(1f))
        }
    }
}

/** The track of a row that can hold cells. */
private val Line.own get() = track?.takeIf { stack == null && it.instrument.isTrack }

@Composable
private fun Cells(vm: DawViewModel, across: ScrollState, onOpen: () -> Unit, modifier: Modifier) = Column(modifier.horizontalScroll(across)) {
    vm.lines.forEach { l ->
        key(l.id) {
            Row(Modifier.height(RowHeight)) {
                val t = l.own
                vm.project.scenes.forEach { s ->
                    key(s.id) {
                        Box(Modifier.width(CellWidth).fillMaxHeight().padding(1.dp)) {
                            val c = t?.cell(s.id)
                            if (c != null) FullCell(vm, t, s, c, onOpen) else if (t != null) EmptyCell(vm, t, s)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SceneHeader(vm: DawViewModel, s: Scene) {
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    val tip = rememberTip("Start this scene. Right-click for options")
    Row(
        Modifier.width(CellWidth).fillMaxHeight().padding(2.dp).clip(RoundedCornerShape(6.dp)).background(Studio.Raised)
            .tip(tip, hold = false).holdable("Scene options", Role.Button, { menu = true }) { vm.press(MidiTarget(MidiDoes.Scene, number = s.id.toInt())) }.semantics { contentDescription = "Launch ${s.name}" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TipBubble(tip); Icon(painterResource(R.drawable.ic_play), null, Modifier.padding(start = 6.dp).size(14.dp), tint = Studio.Play)
        Text(s.name, Modifier.weight(1f).padding(start = 5.dp), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Box {
            val more = rememberTip("Options")
            Box(Modifier.size(28.dp, 34.dp).tip(more).clickable { menu = true }.semantics { contentDescription = "${s.name} options" }, Alignment.Center) { TipBubble(more); Icon(painterResource(R.drawable.ic_more), null, Modifier.size(14.dp), tint = Studio.Dim) }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text("Rename") }, { menu = false; renaming = true })
                DropdownMenuItem({ Text("Duplicate scene") }, { menu = false; vm.edit { it.duplicateScene(s.id) } }, enabled = vm.project.scenes.size < MaxScenes)
                DeleteItem("Delete scene", vm.project.scenes.size > 1) { menu = false; vm.deleteScene(s) }
                UndoItems(vm) { menu = false }
            }
        }
    }
    if (renaming) NameDialog("Rename scene", s.name, { renaming = false }) { n -> vm.edit { p -> p.copy(scenes = p.scenes.map { if (it.id == s.id) it.copy(name = n) else it }) } }
}

/** Stops whatever the track plays, and once it is silent gives it back its regions in the song. */
@Composable
private fun TurnButton(vm: DawViewModel, t: Track) {
    val now by rememberUpdatedState(t)
    val last by remember(t.id) { derivedStateOf { vm.jam?.current(t.id, vm.live.beat) } }
    // A cell that plays once is as good as stopped when it is over.
    val silent by remember(t.id) { derivedStateOf { last?.let { l -> !l.song && now.cells.find { it.region.id == l.cell }.let { c -> c == null && l.cell == null || c != null && !c.loop && c.follow == null && vm.live.beat >= l.at + c.region.length } } == true } }
    StudioButton(
        if (silent) R.drawable.ic_back else R.drawable.ic_stop, if (silent) "Return ${t.name} to the song" else "Stop ${t.name}",
        { if (silent && !vm.learn.on) vm.backToSong(t.id) else vm.press(MidiTarget(MidiDoes.StopTrack, t.id)) }, size = 32.dp, enabled = last != null || vm.live.playing, on = silent, active = Studio.Cycle,
    )
}

@Composable
private fun FullCell(vm: DawViewModel, t: Track, s: Scene, c: Cell, onOpen: () -> Unit) {
    val m = rememberTextMeasurer(16)
    val style = MaterialTheme.typography.labelSmall
    val waves by AudioController.waveforms.collectAsState()
    var menu by remember { mutableStateOf(false) }
    var following by remember { mutableStateOf(false) }
    val microphone = rememberMicrophone(vm)
    if (following) FollowDialog(vm, "${t.name}, ${s.name}", c) { following = false }
    val r = c.region
    val current by rememberUpdatedState(c)
    val waiting by remember(t.id, r.id) { derivedStateOf { vm.jam?.coming(t.id, vm.live.beat)?.let { it.cell == r.id } } }  // null when nothing is about to change
    val playing by remember(t.id, r.id) { derivedStateOf { vm.live.playing && vm.jam?.now(t.id, vm.live.beat)?.let { it.cell == r.id && it.sounds(current, vm.live.beat) } == true } }
    val chosen = r.id == vm.regionId
    val bars = r.length / vm.project.bars.barLength(0.0)
    val length = if (bars == bars.roundToInt().toDouble()) "${bars.roundToInt()}" else "%.1f".format(bars)
    val title = (if (c.loop) "" else "1× ") + (r.session?.style?.label ?: r.motion?.pattern?.name ?: if (r.pattern != null) "Pattern" else if (r.isAudio) "Audio" else "MIDI") + " · $length" + if (c.follow != null) " →" else ""
    if (vm.cellTake?.at(t.id, s.id) == true) { RecordingCell(vm, t, s); return }
    val tip = rememberTip("Start or stop this loop. Right-click for options")
    Box(
        Modifier.fillMaxSize().tip(tip, hold = false).rightClick { menu = true }.combinedClickable(role = Role.Button, onLongClick = { menu = true }) { if (!vm.learn.on) vm.selectRegion(r.id); vm.press(MidiTarget(MidiDoes.Cell, t.id, number = s.id.toInt())) }.semantics {
            contentDescription = "${t.name}, ${s.name}"
            selected = chosen
            stateDescription = if (waiting == true) "Starting" else if (playing) (if (waiting == false) "Stopping" else "Playing") else "Stopped"
        },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            region(TimeViewport((size.width / r.length).toFloat()), r, t, 0f, size.height, chosen, t.muted, vm.project.tempo, waves) { at, w -> label(m, title, at, w - 22.dp.toPx(), style, Color.Black) }
            val edge = Stroke(3.dp.toPx()); val at = Offset(2f, 3f); val box = Size(size.width - 4f, size.height - 6f); val radius = CornerRadius(6.dp.toPx())
            if (playing) {
                val x = ((vm.live.beat - (vm.jam?.now(t.id, vm.live.beat)?.at ?: 0.0)).mod(r.length) / r.length * size.width).toFloat()
                drawRect(Color(0x30FFFFFF), size = Size(x, size.height))
                drawLine(Color.White, Offset(x, 0f), Offset(x, size.height), 2.dp.toPx())
                drawRoundRect(Studio.Play, at, box, radius, style = edge)
            }
            // Blinks in time until it starts or stops.
            if ((waiting == true || playing && waiting == false) && vm.live.beat.mod(1.0) < 0.5) drawRoundRect(if (waiting == true) Studio.Play else Studio.Record, at, box, radius, style = edge)
        }
        Box(Modifier.align(Alignment.TopEnd)) {
            TipBubble(tip)
            val more = rememberTip("Options")
            Box(Modifier.size(30.dp, 28.dp).tip(more).clickable { menu = true }.semantics { contentDescription = "${t.name}, ${s.name} options" }, Alignment.TopCenter) { TipBubble(more); Icon(painterResource(R.drawable.ic_more), null, Modifier.padding(top = 3.dp).size(14.dp), tint = Color.Black) }
            DropdownMenu(menu, { menu = false }) {
                val item = @Composable { text: String, action: () -> Unit -> DropdownMenuItem({ Text(text) }, { menu = false; action() }) }
                item("Edit") { vm.selectRegion(r.id); onOpen() }
                item(if (c.loop) "✓ Loop" else "Loop") { vm.edit { p -> p.updateCell(r.id) { it.copy(loop = !it.loop) } } }
                Row(Modifier.padding(horizontal = 12.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
                    Text("Bars", style = MaterialTheme.typography.bodyLarge)
                    listOf(1, 2, 4, 8, 16).forEach { n -> TextToggle("$n", "Last $n bars", bars == n.toDouble(), { vm.edit { p -> p.updateRegion(r.id) { it.copy(length = n * p.bars.barLength(0.0)) } } }, height = 32.dp) }
                }
                item("What plays next…") { following = true }
                if (t.instrument == Instrument.Audio) RecordRow("Record over it") { bars -> menu = false; microphone { vm.recordHere(t.id, s.id, bars) } }
                HorizontalDivider()
                item("Copy") { vm.copyCell(c) }
                item("Copy to the song at the playhead") { vm.cellToSong(t.id, c) }
                item("Delete") { vm.edit { it.deleteRegion(r.id) } }
            }
        }
    }
}

@Composable
private fun EmptyCell(vm: DawViewModel, t: Track, s: Scene) {
    var menu by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    val microphone = rememberMicrophone(vm)
    if (vm.cellTake?.at(t.id, s.id) == true) { RecordingCell(vm, t, s); return }
    val tip = rememberTip("Add a loop here")
    Box(
        Modifier.fillMaxSize().tip(tip).padding(1.dp).clip(RoundedCornerShape(6.dp)).background(if (t.id == vm.trackId) Color(0xFF2C2C30) else Studio.Lane)
            .clickable(role = Role.Button) { if (!vm.learn.choose(MidiTarget(MidiDoes.Cell, t.id, number = s.id.toInt()))) menu = true }.semantics { contentDescription = "${t.name}, ${s.name}, empty" },
        Alignment.Center,
    ) {
        TipBubble(tip); Icon(painterResource(R.drawable.ic_add), null, Modifier.size(16.dp), tint = Color(0xFF55555A))
        DropdownMenu(menu, { menu = false }) {
            val item = @Composable { text: String, action: () -> Unit -> DropdownMenuItem({ Text(text) }, { menu = false; action() }) }
            if (t.instrument.hasNotes) t.instrument.kinds.forEach { k -> item("New ${k.label} cell") { vm.newCell(t.id, s.id, k) } }
            else item("Add audio file…") { choosing = true }
            item("From the loop library…") { vm.loops = LoopDesk(t.id, s.id) }
            if (t.instrument == Instrument.Audio) RecordRow("Record here") { bars -> menu = false; microphone { vm.recordHere(t.id, s.id, bars) } }
            else if (t.instrument.hasNotes) RecordRow("Record here", false) { bars -> menu = false; vm.recordHere(t.id, s.id, bars) }
            vm.region?.takeIf { vm.cell == null && t.fits(it) }?.let { r -> item("Copy the selected region here") { vm.regionToCell(r.id, t.id, s.id) } }
            vm.cellClipboard?.takeIf { t.fits(it.region) }?.let { item("Paste") { vm.pasteCell(t.id, s.id) } }
        }
    }
    if (choosing) AudioPicker(vm, "Add audio", null, { choosing = false }) { vm.audioToCell(t.id, s.id, it!!) }
}

/** How many bars to record into a cell, in a menu. With [open] it can also be decided while recording. */
@Composable
private fun RecordRow(label: String, open: Boolean = true, onChoose: (Int?) -> Unit) = Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
    Text(label, style = MaterialTheme.typography.bodyLarge)
    Row(Modifier.padding(top = 4.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
        listOf(1, 2, 4, 8).forEach { n -> TextToggle("$n", "Record $n bars", false, { onChoose(n) }, height = 36.dp) }
        if (open) TextToggle("Until tapped", "Record until tapped", false, { onChoose(null) }, height = 36.dp)
    }
}

/** A cell while audio is recorded into it. A tap ends that with the bar. */
@Composable
private fun RecordingCell(vm: DawViewModel, t: Track, s: Scene) {
    val c = vm.cellTake ?: return
    val bar = vm.project.bars.barLength(c.from)
    val text by remember(c) {
        derivedStateOf {
            val at = vm.live.beat - c.from
            if (at < 0) "Ready" else "● ${(at / bar).toInt() + 1}" + (c.to?.let { " of ${((it - c.from) / bar).roundToInt()}" } ?: "")
        }
    }
    Box(
        Modifier.fillMaxSize().padding(1.dp).clip(RoundedCornerShape(6.dp)).background(Studio.Record.copy(alpha = 0.55f)).clickable(role = Role.Button) { vm.press(MidiTarget(MidiDoes.Cell, t.id, number = s.id.toInt())) }
            .semantics { contentDescription = "${t.name}, ${s.name}"; stateDescription = "Recording" },
        Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) { c.to?.let { to -> drawRect(Color(0x40FFFFFF), size = Size((((vm.live.beat - c.from) / (to - c.from)).coerceIn(0.0, 1.0) * size.width).toFloat(), size.height)) } }
        Text(text, color = Color.White, style = MaterialTheme.typography.labelLarge)
    }
}
