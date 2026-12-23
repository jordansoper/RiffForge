package com.riffforge.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.*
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.riffforge.R
import com.riffforge.audio.AudioController
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private val RowHeight = 68.dp
private val RulerHeight = 38.dp
private val CycleHeight = 15.dp

@Composable
fun ArrangeView(vm: DawViewModel, compact: Boolean, onOpenRegion: () -> Unit, modifier: Modifier = Modifier) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val view = remember { TimeViewport(with(density) { 22.dp.toPx() }) }
    var width by remember { mutableFloatStateOf(0f) }
    FollowPlayhead(view, vm.live) { width }
    val headerWidth = if (compact) 148.dp else 200.dp

    Column(modifier.background(Studio.Window)) {
        Row(Modifier.fillMaxWidth().height(RulerHeight).background(Studio.Panel)) {
            Row(Modifier.width(headerWidth).fillMaxHeight().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                StudioButton(R.drawable.ic_add, "Add track", { vm.addingTrack = true }, size = 32.dp, enabled = vm.project.tracks.size < MaxTracks)
                Spacer(Modifier.width(8.dp))
                Text(vm.project.name, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = Studio.Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                ProjectMenu(vm)
            }
            Ruler(vm, view, Modifier.weight(1f).fillMaxHeight())
        }
        SongLane(vm, view, headerWidth)
        if (vm.showChords) ChordLane(vm, view, headerWidth)
        if (vm.lanes.isEmpty()) {
            EmptyHint("Add a track with + to start writing.")
            return@Column
        }
        Row(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Column(Modifier.width(headerWidth)) { vm.lanes.forEach { key(it.id) { TrackHeader(vm, it, compact) } } }
            Box(Modifier.weight(1f).height(RowHeight * vm.lanes.size)) {
                Lanes(vm, view, onOpenRegion) { width = it }
                if (vm.automating) AutomationLanes(vm, view, RowHeight)
                Canvas(Modifier.fillMaxSize().clipToBounds()) { playhead(view, vm.live, vm.recording) }
            }
        }
    }
}

@Composable
private fun TrackHeader(vm: DawViewModel, t: Track, compact: Boolean) {
    val selected = t.id == vm.trackId
    val color = Studio.track(t.slot)
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var sampling by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().height(RowHeight).padding(bottom = 1.dp)
            .background(if (selected) Color(0xFF48484D) else Studio.Panel)
            .clickable { vm.selectTrack(t.id) }
            .semantics { this.selected = selected; contentDescription = "${t.name} track" },
    ) {
        Box(Modifier.width(5.dp).fillMaxHeight().background(color))
        Column(Modifier.weight(1f).padding(start = 8.dp, end = 2.dp, top = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(t.instrument.icon), null, Modifier.size(18.dp), tint = color)
                Text(
                    t.name, Modifier.weight(1f).padding(start = 6.dp), style = MaterialTheme.typography.labelLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (t.instrument.isTrack) Box {
                    Box(Modifier.size(32.dp).clickable { menu = true }.semantics { contentDescription = "${t.name} options" }, Alignment.Center) {
                        Icon(painterResource(R.drawable.ic_more), null, Modifier.size(16.dp), tint = Studio.Dim)
                    }
                    DropdownMenu(menu, { menu = false }) {
                        val item = @Composable { text: String, action: () -> Unit -> DropdownMenuItem({ Text(text) }, { menu = false; action() }) }
                        item("Rename") { renaming = true }
                        item("Duplicate") { vm.duplicateTrack(t.id) }
                        item("Show plug-ins") { vm.selectTrack(t.id); vm.pane = Pane.Plugins }
                        item("Delete") { vm.deleteTrack(t.id) }
                        if (t.instrument == Instrument.Drums || t.instrument == Instrument.Sampler) item("Samples") { sampling = true }
                        if (t.instrument.hasNotes) {
                            HorizontalDivider()
                            RegionKind.entries.filter { it != RegionKind.Player || t.instrument.player != null }.forEach { k ->
                                item("${if (k == t.regionKind) "✓ " else ""}New regions: ${k.label}") { vm.setTrack(null, t.id) { it.copy(regionKind = k) } }
                            }
                        }
                        if (t.instrument != Instrument.Audio) HorizontalDivider()
                        if (t.instrument != Instrument.Audio) Instrument.entries.filter { it != t.instrument && it.hasNotes }.forEach { i ->
                            item("Change to ${i.label}") { vm.setTrack(null, t.id) { it.copy(instrument = i, tuning = if (i.isStringed) StandardTuning else null, customTuning = null) } }
                        }
                    }
                }
            }
            if (vm.automating) AutomationTarget(vm, t, Modifier.fillMaxWidth().padding(end = 6.dp))
            else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                MuteSolo(vm, t)
                if (!compact) {
                    MiniFader(t.gain, color, "${t.name} volume", { g -> vm.setTrack("gain", t.id) { it.copy(gain = g) } }, Modifier.weight(1f).padding(horizontal = 6.dp))
                }
            }
        }
    }
    if (sampling) SamplesDialog(vm, t) { sampling = false }
    if (renaming) NameDialog("Rename track", t.name, { renaming = false }) { n -> vm.setTrack(null, t.id) { it.copy(name = n) } }
}

@Composable
fun MuteSolo(vm: DawViewModel, t: Track) {
    TextToggle("M", "Mute ${t.name}", t.muted, { vm.setTrack(null, t.id) { it.copy(muted = !it.muted) } }, active = Studio.Mute, height = 28.dp)
    if (t.instrument.isTrack) TextToggle("S", "Solo ${t.name}", t.soloed, { vm.setTrack(null, t.id) { it.copy(soloed = !it.soloed) } }, active = Studio.Solo, height = 28.dp)
}

/** Upper strip sets the cycle range; the lower strip moves the playhead. */
@Composable
private fun Ruler(vm: DawViewModel, view: TimeViewport, modifier: Modifier) {
    val m = rememberTextMeasurer(64)
    val style = MaterialTheme.typography.labelSmall
    var draft by remember { mutableStateOf<ClosedRange<Double>?>(null) }
    Canvas(
        modifier.clipToBounds().semantics { contentDescription = "Bar ruler" }.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                val bars = vm.project.bars
                if (down.position.y > CycleHeight.toPx()) {
                    vm.seekNear(view.beat(down.position.x), 1.0)
                    drag(down.id) { it.consume(); vm.seekNear(view.beat(it.position.x), 1.0) }
                } else {
                    val from = bars.down(view.beat(down.position.x))
                    drag(down.id) {
                        it.consume()
                        val to = bars.down(max(0.0, view.beat(it.position.x)))
                        draft = min(from, to)..bars.barStart(bars.bar(max(from, to)) + 1)
                    }
                    val d = draft
                    if (d == null) vm.edit { it.copy(loopOn = !it.loopOn) }
                    else vm.edit { it.copy(loopOn = true, loopStart = d.start, loopEnd = d.endInclusive) }
                    draft = null
                }
            }
        },
    ) {
        val p = vm.project; val bars = p.bars; val cy = CycleHeight.toPx()
        drawRect(Color(0xFF1F1F21), size = Size(size.width, cy))
        val from = view.x(draft?.start ?: p.loopStart); val to = view.x(draft?.endInclusive ?: p.loopEnd)
        val on = p.loopOn || draft != null
        drawRoundRect(if (on) Studio.Cycle else Color(0xFF55555A), Offset(from, 1f), Size(to - from, cy - 2f), CornerRadius(4.dp.toPx()))
        timeGrid(view, bars, 0.0, cy)
        var bar = bars.bar(view.scroll); var free = -1f
        while (view.x(bars.barStart(bar)) < size.width) {
            val x = view.x(bars.barStart(bar))
            if (x >= free) { label(m, "${bar + 1}", Offset(x + 4.dp.toPx(), cy + 4.dp.toPx()), 60.dp.toPx(), style, Studio.Dim); free = x + 30.dp.toPx() }
            bar++
        }
        val x = view.x(vm.live.beat)
        if (x >= 0) drawCircle(if (vm.recording) Studio.Record else Color.White, 5.dp.toPx(), Offset(x, size.height - 6.dp.toPx()))
    }
}

private enum class Drag { Pending, Pan, Move, Resize, Transform }

@Composable
private fun Lanes(vm: DawViewModel, view: TimeViewport, onOpenRegion: () -> Unit, onWidth: (Float) -> Unit) {
    val m = rememberTextMeasurer(64)
    val style = MaterialTheme.typography.labelSmall
    val open by rememberUpdatedState(onOpenRegion)
    var draft by remember { mutableStateOf<Region?>(null) }
    val waves by AudioController.waveforms.collectAsState()
    Canvas(
        Modifier.fillMaxSize().clipToBounds().semantics { contentDescription = "Arrangement. Double-tap an empty lane to add a region." }.pointerInput(Unit) {
            var lastTap = 0L
            var lastTapAt = Offset.Zero
            awaitEachGesture {
                val down = awaitFirstDown()
                val track = vm.project.tracks.getOrNull((down.position.y / RowHeight.toPx()).toInt()) ?: return@awaitEachGesture
                val beat = view.beat(down.position.x)
                val hit = track.regions.findLast { beat >= it.start && beat < it.end }
                val edge = hit != null && view.x(hit.end) - down.position.x < 16.dp.toPx() && hit.length * view.pxPerBeat > 48.dp.toPx()
                var mode = Drag.Pending
                while (true) {
                    val e = awaitPointerEvent()
                    val pressed = e.changes.filter { it.pressed }
                    if (pressed.isEmpty()) break
                    if (pressed.size > 1) { mode = Drag.Transform; draft = null }
                    if (mode == Drag.Transform) {
                        if (pressed.size > 1) view.zoom(e.calculateZoom(), e.calculateCentroid().x)
                        view.pan(e.calculatePan().x)
                        e.changes.forEach { it.consume() }
                        continue
                    }
                    val c = pressed[0]
                    val d = c.position - down.position
                    if (mode == Drag.Pending) {
                        if (d.getDistance() < viewConfiguration.touchSlop) continue
                        if (abs(d.y) > abs(d.x)) return@awaitEachGesture  // let the track list scroll
                        mode = if (hit == null) Drag.Pan else if (edge) Drag.Resize else Drag.Move
                        if (hit != null) vm.selectRegion(hit.id)
                    }
                    c.consume()
                    val beats = (d.x / view.pxPerBeat).toDouble()
                    when (mode) {
                        Drag.Pan -> view.pan(c.position.x - c.previousPosition.x)
                        Drag.Move -> draft = hit!!.copy(start = max(0.0, snap(hit.start + beats, 1.0)))
                        Drag.Resize -> {
                            // Audio cannot be drawn out past the end of its file.
                            val limit = hit!!.clip?.let { c -> waves[c.file]?.let { w -> vm.project.tempo.let { it.beat(it.seconds(hit.start) + w[0] - c.offset) } - hit.start } }
                            draft = hit.copy(length = min(limit ?: Double.MAX_VALUE, max(1.0, snap(hit.length + beats, 1.0))))
                        }
                        else -> {}
                    }
                }
                draft?.let { r -> vm.edit { p -> p.updateRegion(r.id) { it.copy(start = r.start, length = r.length) } } }
                draft = null
                if (mode != Drag.Pending) return@awaitEachGesture
                val now = System.currentTimeMillis()
                val double = now - lastTap < 350 && (down.position - lastTapAt).getDistance() < 32.dp.toPx()
                lastTap = now; lastTapAt = down.position
                if (hit != null) {
                    if (double || vm.regionId == hit.id) open()
                    vm.selectRegion(hit.id)
                } else {
                    vm.selectTrack(track.id)
                    vm.selectRegion(null)
                    if (double) vm.newRegionAt(track.id, beat)
                }
            }
        },
    ) {
        onWidth(size.width)
        val h = RowHeight.toPx()
        vm.lanes.forEachIndexed { i, t ->
            drawRect(if (t.id == vm.trackId) Color(0xFF2C2C30) else if (i % 2 == 0) Studio.Lane else Studio.LaneAlt, Offset(0f, i * h), Size(size.width, h - 1f))
        }
        timeGrid(view, vm.project.bars, 0.0)
        vm.project.tracks.forEachIndexed { i, t ->
            t.regions.forEach { r ->
                val shown = draft?.takeIf { it.id == r.id } ?: r
                region(view, shown, t, i * h, h - 1f, r.id == vm.regionId, t.muted, vm.project.tempo, r.clip?.let { waves[it.file] }) { at, w -> label(m, if (r.session != null) "${t.name} · ${r.session.style.label}" else if (r.pattern != null) "${t.name} · Pattern" else t.name, at, w, style, Color.Black) }
            }
        }
    }
}

private fun DrawScope.region(
    view: TimeViewport, r: Region, t: Track, top: Float, height: Float, selected: Boolean, muted: Boolean,
    tempo: TempoMap, wave: FloatArray?, title: (Offset, Float) -> Unit,
) {
    val x = view.x(r.start); val w = (r.length * view.pxPerBeat).toFloat()
    if (x > size.width || x + w < 0) return
    val base = if (muted) Color(0xFF6B6B70) else Studio.track(t.slot)
    val radius = CornerRadius(6.dp.toPx())
    val at = Offset(x + 1f, top + 2f); val box = Size(w - 2f, height - 4f)
    drawRoundRect(lerp(base, Color.Black, 0.45f), at, box, radius)
    val bar = 15.dp.toPx()
    drawRoundRect(base, at, Size(box.width, bar), radius)
    drawRect(base, at + Offset(0f, bar / 2), Size(box.width, bar / 2))
    title(Offset(max(at.x, 0f) + 6.dp.toPx(), at.y + 1.dp.toPx()), w - 12.dp.toPx())
    if (r.clip != null && wave != null) {
        val y0 = at.y + bar; val mid = (y0 + at.y + box.height) / 2; val tall = (at.y + box.height - y0) / 2 - 2.dp.toPx()
        val first = max(0f, at.x); val last = min(size.width, at.x + box.width)
        val from = tempo.seconds(r.start) - r.clip.offset
        var px = first
        while (px < last) {
            val a = ((tempo.seconds(view.beat(px)) - from) * 100).toInt() + 1; val b = ((tempo.seconds(view.beat(px + 2f)) - from) * 100).toInt() + 1
            var peak = 0f
            for (i in max(1, a)..min(wave.lastIndex, max(a, b))) peak = max(peak, wave[i])
            val tallness = max(1f, min(1f, peak * r.clip.gain) * tall)
            drawLine(lerp(base, Color.White, 0.55f), Offset(px, mid - tallness), Offset(px, mid + tallness), 2f)
            px += 2f
        }
    }
    if (r.notes.isNotEmpty()) {
        val lo = r.notes.minOf { it.pitch }; val span = max(8, r.notes.maxOf { it.pitch } - lo + 1)
        val y0 = at.y + bar + 3.dp.toPx(); val row = (top + height - 6.dp.toPx() - y0) / span
        clipRect(max(0f, at.x), top, at.x + box.width, top + height) {
            r.notes.forEach { n ->
                if (n.start < r.length) drawRect(
                    lerp(base, Color.White, 0.55f), Offset(view.x(r.start + n.start), y0 + (span - 1 - (n.pitch - lo)) * row),
                    Size(max(2f, (n.length * view.pxPerBeat).toFloat() - 1f), max(2f, row * 0.85f)),
                )
            }
        }
    }
    if (selected) drawRoundRect(Color.White, at, box, radius, style = Stroke(2.dp.toPx()))
}
