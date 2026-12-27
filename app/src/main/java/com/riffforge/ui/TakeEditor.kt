package com.riffforge.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import com.riffforge.platform.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.riffforge.R
import com.riffforge.audio.AudioController
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio
import kotlin.math.abs

private val NamesWidth = 104.dp
private val LaneHeight = 60.dp

/** The takes of a folder under each other, with the comp on top. Swipe across the best parts of each to use them. */
@Composable
fun TakeEditor(vm: DawViewModel, track: Track, folder: Region, modifier: Modifier = Modifier) {
    val view = rememberEditorView(vm)
    var width by remember { mutableFloatStateOf(0f) }
    var snapMenu by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var draft by remember(folder.id) { mutableStateOf<Region?>(null) }
    FollowPlayhead(view, vm.head) { width }
    ShowRegion(vm, view) { width }
    val shown = draft?.takeIf { it.takes === folder.takes } ?: folder

    Column(modifier.background(Studio.Window)) {
        Row(
            Modifier.fillMaxWidth().background(Studio.Panel).horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 4.dp),
            Arrangement.spacedBy(4.dp), Alignment.CenterVertically,
        ) {
            Box {
                TextToggle("Snap ${vm.snap.label}", "Snap ${vm.snap.label}", false, { snapMenu = true }, height = 36.dp)
                DropdownMenu(snapMenu, { snapMenu = false }) { Snap.entries.forEach { DropdownMenuItem({ Text(it.label) }, { vm.snap = it; snapMenu = false }) } }
            }
            if (!folder.isAudio) TextToggle("Edit notes", "Edit notes of the comp", false, { vm.takeNotes = true }, height = 36.dp, padding = 12.dp)
            TextToggle("Flatten", "Flatten take folder", false, vm::flattenTakes, height = 36.dp, padding = 12.dp)
            Box {
                TextToggle("Region ▾", "Folder actions", false, { menu = true }, height = 36.dp)
                DropdownMenu(menu, { menu = false }) { RegionItems(vm) { menu = false } }
            }
            Text("Swipe across the parts to use. Tap a name for the whole take.", Modifier.padding(horizontal = 8.dp), color = Studio.Dim, style = MaterialTheme.typography.labelMedium, maxLines = 1)
        }
        Row(Modifier.fillMaxWidth()) {
            Spacer(Modifier.width(NamesWidth).height(EditorRulerHeight).background(Studio.Panel))
            Box(Modifier.weight(1f)) { EditorRuler(vm, view) }
        }
        Row(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Column(Modifier.width(NamesWidth)) {
                Box(Modifier.fillMaxWidth().height(LaneHeight).background(Studio.Panel).padding(8.dp), Alignment.CenterStart) {
                    Column {
                        Text("Comp", style = MaterialTheme.typography.labelLarge)
                        Text("${folder.takes.size} takes", color = Studio.Dim, style = MaterialTheme.typography.labelSmall)
                    }
                }
                // The newest is on top, where the comp is.
                folder.takes.asReversed().forEach { t -> key(t.id) { TakeName(vm, folder, t, shown.compParts().all { it.third?.id == t.id }) } }
            }
            Box(Modifier.weight(1f).height(LaneHeight * (folder.takes.size + 1))) {
                TakeLanes(vm, track, folder, shown, view, { width = it }) { draft = it }
                Canvas(Modifier.fillMaxSize().clipToBounds()) { playhead(view, vm.head, vm.recording) }
            }
        }
    }
}

@Composable
private fun TakeName(vm: DawViewModel, folder: Region, t: Take, only: Boolean) {
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().height(LaneHeight).padding(top = 1.dp).background(if (only) Color(0xFF48484D) else Studio.Panel)
            .clickable { vm.edit { p -> p.updateRegion(folder.id) { it.solo(t.id) } } }
            .semantics { contentDescription = "Use all of ${t.name}"; selected = only }.padding(start = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(t.name, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Box {
            val more = rememberTip("Options")
            Box(Modifier.width(36.dp).height(LaneHeight).tip(more).clickable { menu = true }.semantics { contentDescription = "${t.name} options" }, Alignment.Center) { TipBubble(more);
                Icon(painterResource(R.drawable.ic_more), null, Modifier.size(16.dp), tint = Studio.Dim)
            }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text("Rename") }, { menu = false; renaming = true })
                DropdownMenuItem({ Text("Delete take") }, { menu = false; vm.edit { it.deleteTake(folder.id, t.id) } })
                t.clip?.let { clip ->
                    Column(Modifier.padding(horizontal = 12.dp).width(200.dp)) {
                        Text("Level ${gainText(clip.gain)} dB", style = MaterialTheme.typography.labelMedium)
                        MiniFader(clip.gain, Studio.Accent, "${t.name} level", { g -> vm.edit("take${t.id}") { p -> p.updateTake(folder.id, t.id) { it.copy(clip = clip.copy(gain = g)) } } }, Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }
    if (renaming) NameDialog("Rename take", t.name, { renaming = false }) { n -> vm.edit { p -> p.updateTake(folder.id, t.id) { it.copy(name = n) } } }
}

private enum class Swipe { Pending, View, Use, Join }

@Composable
private fun TakeLanes(vm: DawViewModel, track: Track, folder: Region, shown: Region, view: TimeViewport, onWidth: (Float) -> Unit, onDraft: (Region?) -> Unit) {
    val waves by AudioController.waveforms.collectAsState()
    val now by rememberUpdatedState(folder)
    val color = Studio.track(track)
    Canvas(
        Modifier.fillMaxSize().clipToBounds().wheelTime(view).semantics { contentDescription = "Take lanes. Swipe across the parts of each take to use." }.pointerInput(folder.id) {
            awaitEachGesture {
                val down = awaitFirstDown()
                val r = now
                val take = r.takes.asReversed().getOrNull((down.position.y / LaneHeight.toPx()).toInt() - 1)
                val at = view.beat(down.position.x) - r.start
                // On the grid of the song, not of the region. Off the ends it is wherever the folder ends.
                val grid = { x: Float -> (snap(view.beat(x), vm.snap.beats) - r.start).coerceIn(0.0, r.length) }
                val join = r.comp.indices.drop(1).minByOrNull { abs(r.comp[it].from - at) }?.takeIf { abs(r.comp[it].from - at) * view.pxPerBeat < 14.dp.toPx() }
                var mode = Swipe.Pending; var result: Region? = null
                try {
                    while (true) {
                        val e = awaitPointerEvent()
                        val pressed = e.changes.filter { it.pressed }
                        if (pressed.isEmpty()) break
                        if (pressed.size > 1) { mode = Swipe.View; result = null; onDraft(null) }
                        if (mode == Swipe.View) {
                            if (pressed.size > 1) view.zoom(e.calculateZoom(), e.calculateCentroid().x)
                            view.pan(e.calculatePan().x)
                            e.changes.forEach { it.consume() }
                            continue
                        }
                        val c = pressed[0]; val d = c.position - down.position
                        if (mode == Swipe.Pending) {
                            if (d.getDistance() < viewConfiguration.touchSlop) continue
                            if (abs(d.y) > abs(d.x)) return@awaitEachGesture  // let the lanes scroll
                            mode = if (join != null) Swipe.Join else if (take == null) Swipe.View else Swipe.Use
                        }
                        c.consume()
                        result = when (mode) {
                            Swipe.Join -> r.moveJoin(join!!, grid(c.position.x))
                            Swipe.Use -> r.swipe(take!!.id, grid(down.position.x), grid(c.position.x))
                            else -> null
                        }
                        onDraft(result)
                    }
                    if (mode == Swipe.Pending && take != null && at >= 0 && at < r.length) result = r.choose(take.id, at)
                    result?.let { new -> vm.edit { p -> p.updateRegion(r.id) { if (it.takes === r.takes) new else it } } }
                } finally { onDraft(null) }
            }
        },
    ) {
        onWidth(size.width)
        val h = LaneHeight.toPx(); val tempo = vm.project.tempo
        val from = view.x(shown.start); val to = view.x(shown.end)
        for (i in 0..shown.takes.size) drawRect(if (i % 2 == 0) Studio.Lane else Studio.LaneAlt, Offset(0f, i * h), Size(size.width, h - 1f))
        timeGrid(view, vm.project.bars, vm.snap.beats)
        val light = lerp(color, Color.White, 0.6f)
        // The comp, then every take whole, lit up where it is in use.
        box(from, to, 0f, h, color, false)
        shown.pieces(tempo).forEach { p -> waves[p.clip.file]?.let { wave(view, tempo, it, p, 3f, h - 4f, light) } }
        noteStrip(view, shown.notes, shown.start, shown.length, 6.dp.toPx(), h - 7.dp.toPx(), light)
        shown.takes.asReversed().forEachIndexed { i, t ->
            val top = (i + 1) * h; val start = shown.start + t.start
            val contents = { tint: Color ->
                t.clip?.let { clip -> waves[clip.file]?.let { wave(view, tempo, it, Piece(0, start, start + t.length, clip), top + 3f, top + h - 4f, tint) } }
                noteStrip(view, t.notes, start, t.length, top + 6.dp.toPx(), top + h - 7.dp.toPx(), tint)
            }
            box(maxOf(from, view.x(start)), minOf(to, view.x(start + t.length)), top, h, Color(0xFF7C7C84), false)
            contents(Color(0xFF9A9AA0))
            shown.compParts().filter { it.third?.id == t.id }.forEach { (a, b) ->
                val left = view.x(shown.start + a); val right = view.x(shown.start + b)
                box(left, right, top, h, color, true)
                if (right > 0 && left < size.width) clipRect(maxOf(0f, left), top, minOf(size.width, right), top + h) { contents(light) }
            }
        }
        shown.comp.drop(1).forEach { p -> view.x(shown.start + p.from).let { drawLine(Color.White, Offset(it, 0f), Offset(it, size.height), 1.dp.toPx()) } }
    }
}

private fun DrawScope.box(from: Float, to: Float, top: Float, height: Float, color: Color, outline: Boolean) {
    if (to <= from || to < 0 || from > size.width) return
    val at = Offset(from + 1f, top + 2f); val box = Size(to - from - 2f, height - 5f); val r = CornerRadius(5.dp.toPx())
    drawRoundRect(lerp(color, Color.Black, 0.45f), at, box, r)
    if (outline) drawRoundRect(color, at, box, r, style = Stroke(1.5.dp.toPx()))
}
