package com.riffforge.ui

import com.riffforge.platform.BackHandler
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import com.riffforge.platform.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import com.riffforge.R
import com.riffforge.audio.AudioController
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal val RowHeight = 68.dp
/** How far pinching goes, in dp. */
internal val TrackHeights = 40f..240f
/** Shorter tracks have all their controls in one row. */
internal val TwoRows = 66.dp
internal val RulerHeight = 38.dp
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
            Corner(vm, Modifier.width(headerWidth))
            Ruler(vm, view, Modifier.weight(1f).fillMaxHeight())
        }
        if (vm.project.punchOn) PunchLane(vm, view, headerWidth)
        SongLane(vm, view, headerWidth)
        if (vm.showChords) ChordLane(vm, view, headerWidth)
        if (vm.lines.isEmpty()) {
            EmptyHint("Add a track with + to start writing.")
            return@Column
        }
        val scroll = rememberScrollState()
        // Done again once the list has its new size, as it cannot scroll past its end before.
        var scrollTo by remember { mutableStateOf<Float?>(null) }
        LaunchedEffect(scrollTo) {
            val to = scrollTo ?: return@LaunchedEffect
            repeat(3) { scroll.scrollTo(max(0f, to).toInt()); withFrameNanos {} }
            scrollTo = null
        }
        val row = vm.lineHeight
        var tall by remember { mutableIntStateOf(0) }
        Row(
            Modifier.weight(1f).fillMaxWidth().semantics { contentDescription = "Track list. Pinch sideways to zoom, or up and down for the height of the tracks." }
                .pinchTracks(vm, view, headerWidth, { scroll.value }) { scrollTo = it }.wheelTime(view, with(density) { headerWidth.toPx() }, { by, y ->
                    val line = (scroll.value + y) / with(density) { vm.lineHeight.toPx() }
                    vm.resizeTracks(vm.lineHeight * by); vm.keepTrackHeight(); scrollTo = line * with(density) { vm.lineHeight.toPx() } - y
                }).onSizeChanged { tall = it.height }.verticalScroll(scroll),
        ) {
            // Headers well out of sight are left out.
            val rowPx = with(density) { row.toPx() }
            val near by remember(rowPx) { derivedStateOf { (scroll.value / rowPx).toInt().div(4) * 4 - 8..((scroll.value + tall) / rowPx).toInt().div(4) * 4 + 12 } }
            Column(Modifier.width(headerWidth).dropMark(vm)) { vm.lines.forEachIndexed { i, l ->
                    key(l.id) { if (i !in near) Spacer(Modifier.height(row)) else if (l.stack != null) StackHeader(vm, l.stack, compact, row) else TrackHeader(vm, l.track!!, compact, l.inside, row) }
                } }
            // The lanes take touches in the empty space below them too, where a box may be begun.
            Box(Modifier.weight(1f).height(max(row * vm.lines.size, with(density) { tall.toDp() }))) { Lanes(vm, view, onOpenRegion) { width = it }; Box(Modifier.fillMaxWidth().height(row * vm.lines.size)) {
                if (vm.automating) AutomationLanes(vm, view)
                Canvas(Modifier.fillMaxSize().clipToBounds()) {
                    vm.takeFrom?.let { (ids, from) -> ids.forEach { id ->
                        val i = vm.lines.indexOfFirst { it.id == id }; val x = view.x(from); val h = row.toPx()
                        if (i >= 0 && vm.live.beat > from) drawRoundRect(Studio.Record.copy(alpha = 0.45f), Offset(x, i * h + 2f), Size(view.x(min(vm.live.beat, vm.takeTo)) - x, h - 5f), CornerRadius(6.dp.toPx()))
                    } }
                    playhead(view, vm.live, vm.recording)
                }
            } }
        }
        if (vm.picked != null) PickBar(vm, !compact) else if (vm.scissors) ScissorsBar(vm)
    }
}

/** Above the track headers, whichever view stands next to them. */
@Composable
internal fun Corner(vm: DawViewModel, modifier: Modifier) = Row(modifier.fillMaxHeight().padding(horizontal = 6.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
    StudioButton(R.drawable.ic_add, "Add track", { vm.addingTrack = true }, size = 32.dp, enabled = vm.project.tracks.size < MaxTracks)
    StudioButton(R.drawable.ic_grid, "Live Loops", { vm.showGrid(!vm.gridShown) }, on = vm.gridShown, size = 32.dp)
    Text(vm.project.name, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = Studio.Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
    ProjectMenu(vm)
}

/** Lets a line of the track list be dragged to another place by its icon. */
@Composable
internal fun Modifier.dragLine(vm: DawViewModel, id: Long, name: String): Modifier {
    val now by rememberUpdatedState(id)
    // Not read out with every track: the menus have Move up and Move down.
    return semantics { testTag = "move $name" }.pointerHoverIcon(PointerIcon.Hand).pointerInput(vm) {
        var from = 0; var y = 0f
        detectVerticalDragGestures(
            onDragStart = { from = vm.lines.indexOfFirst { it.id == now }; y = 0f },
            onDragEnd = { vm.drop?.let { (id, at) -> vm.edit { it.dropLine(id, at) } }; vm.drop = null }, onDragCancel = { vm.drop = null },
        ) { c, dy ->
            c.consume(); y += dy
            // Over a line above it goes before that one, and over one below, after it.
            val over = ((from + 0.5f) + y / vm.lineHeight.toPx()).let { kotlin.math.floor(it).toInt() }.coerceIn(0, vm.project.lines().lastIndex)
            vm.drop = now to if (over > from) over + 1 else over
        }
    }
}

/** Shows where a dragged line would go. */
private fun Modifier.dropMark(vm: DawViewModel) = drawWithContent {
    drawContent()
    vm.drop?.let { (id, at) ->
        val h = vm.lineHeight.toPx(); val i = vm.lines.indexOfFirst { it.id == id }
        if (i >= 0) drawRect(Color(0x33FFFFFF), Offset(0f, i * h), Size(size.width, h))
        drawLine(Studio.Accent, Offset(0f, at * h), Offset(size.width, at * h), 3.dp.toPx())
    }
}

@Composable
internal fun TrackHeader(vm: DawViewModel, t: Track, compact: Boolean, inside: Boolean, height: Dp = RowHeight) {
    val short = height < TwoRows
    val selected = t.id == vm.trackId
    val color = Studio.track(t)
    var menu by remember { mutableStateOf(false) }
    val tip = rememberTip(if (t.instrument.isTrack) "${t.name}: right-click for options" else t.name)
    Row(
        Modifier.fillMaxWidth().height(height).padding(bottom = 1.dp)
            .background(if (selected) Color(0xFF48484D) else Studio.Panel)
            .tip(tip, hold = false).holdable("Track options", onHold = { if (t.instrument.isTrack) { vm.selectTrack(t.id); menu = true } }) { vm.selectTrack(t.id) }
            .semantics { this.selected = selected; contentDescription = "${t.name} track" },
    ) {
        if (inside) Box(Modifier.width(10.dp).fillMaxHeight().background(vm.project.stackOf(t)?.let { stackColor(vm.project, it) }?.copy(alpha = 0.45f) ?: Studio.Panel))
        Box(Modifier.width(5.dp).fillMaxHeight().background(color)) { TipBubble(tip) }
        Column(Modifier.weight(1f).padding(start = 8.dp, end = 2.dp, top = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!short || !compact) Icon(painterResource(t.instrument.icon), null, Modifier.dragLine(vm, t.id, t.name).padding(vertical = 5.dp).padding(end = 4.dp).size(18.dp), tint = color)
                Text(
                    t.name, Modifier.weight(1f).padding(start = if (short && compact) 0.dp else 2.dp), style = MaterialTheme.typography.labelLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (t.frozen != null) Icon(painterResource(R.drawable.ic_freeze), "${t.name} is frozen", Modifier.size(16.dp), tint = Studio.Cycle)
                if (short) Row(Modifier.padding(horizontal = 2.dp), Arrangement.spacedBy(2.dp)) { MuteSolo(vm, t); if (!compact) ArmToggle(vm, t) }
                if (t.instrument.isTrack) Box {
                    // With no room for it, holding the track still opens the menu.
                    val more = rememberTip("Options")
                    if (!short || !compact) Box(Modifier.size(32.dp).tip(more).clickable { menu = true }.semantics { contentDescription = "${t.name} options" }, Alignment.Center) { TipBubble(more);
                        Icon(painterResource(R.drawable.ic_more), null, Modifier.size(16.dp), tint = Studio.Dim)
                    }
                    TrackMenu(vm, t, menu) { menu = false }
                }
            }
            if (vm.automating) AutomationTarget(vm, t, Modifier.fillMaxWidth().padding(end = 6.dp))
            else if (!short) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                MuteSolo(vm, t)
                ArmToggle(vm, t)
                if (!compact) {
                    MiniFader(t.gain, color, "${t.name} volume", { g -> vm.setControl(t, null to VolumeParam, g, "gain${t.id}") }, Modifier.weight(1f).padding(horizontal = 6.dp),
                        shown = { vm.shown(t, null to VolumeParam) }, onTouch = { vm.touchControl(t, null to VolumeParam, it) })
                }
            }
        }
    }
}

@Composable
fun MuteSolo(vm: DawViewModel, t: Track) {
    TextToggle("M", "Mute ${t.name}", t.muted, { vm.press(MidiTarget(MidiDoes.Mute, t.id)) }, active = Studio.Mute, height = 28.dp)
    if (t.instrument.isTrack) TextToggle("S", "Solo ${t.name}", t.soloed, { vm.press(MidiTarget(MidiDoes.Solo, t.id)) }, active = Studio.Solo, height = 28.dp)
}

/** Whether an audio track is recorded even while another is selected. */
@Composable
private fun ArmToggle(vm: DawViewModel, t: Track) {
    if (t.instrument == Instrument.Audio) TextToggle("R", "Arm ${t.name} for recording", t.id in vm.armed, { vm.press(MidiTarget(MidiDoes.Arm, t.id)) }, active = Studio.Record, height = 28.dp)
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

private class Held(val at: Offset, val beat: Double, val region: Boolean)
/** The scissors over a region. */
private class Aim(val region: Long, val at: Double, val equal: Boolean)
private enum class Drag { Pending, Pan, Move, Resize, FadeIn, FadeOut, Box }

@Composable
private fun Lanes(vm: DawViewModel, view: TimeViewport, onOpenRegion: () -> Unit, onWidth: (Float) -> Unit) {
    val m = rememberTextMeasurer(64)
    val style = MaterialTheme.typography.labelSmall
    val open by rememberUpdatedState(onOpenRegion)
    var draft by remember { mutableStateOf<Region?>(null) }
    // How far the regions selected together have been dragged.
    var shift by remember { mutableDoubleStateOf(0.0) }
    var box by remember { mutableStateOf<Rect?>(null) }
    val waves by AudioController.waveforms.collectAsState()
    val haptic = LocalHapticFeedback.current
    // What a held finger was on.
    var held by remember { mutableStateOf<Held?>(null) }
    BackHandler(vm.picked != null) { vm.stopPicking() }
    BackHandler(vm.scissors) { vm.stopCutting() }
    // Where the scissors would cut.
    var aim by remember { mutableStateOf<Aim?>(null) }
    if (!vm.scissors) aim = null
    val aimAt = { p: Offset, h: Float, near: Float, alt: Boolean ->
        val beat = view.beat(p.x); val r = vm.lines.getOrNull((p.y / h).toInt())?.track?.regions?.findLast { beat >= it.start && beat < it.end }
        aim = r?.let { vm.aim(it, beat, if (vm.snap.beats * view.pxPerBeat < near) 1.0 else vm.snap.beats) }?.let { Aim(r.id, it, alt || vm.cutEqually) }
    }
    held?.let { h ->
        val close = { held = null }
        Box(Modifier.offset { IntOffset(h.at.x.toInt(), h.at.y.toInt()) }.size(1.dp)) {
            DropdownMenu(true, close) {
                if (h.region) { RegionItems(vm, close) } else {
                    if (vm.track?.instrument?.hasNotes == true) MenuItem("New region here") { close(); vm.track?.let { vm.newRegionAt(it.id, h.beat) } }
                    MenuItem("Paste region here", vm.canPasteRegion(vm.track)) { close(); vm.track?.let { vm.pasteRegion(it, vm.project.bars.down(max(0.0, h.beat))) } }
                }
                UndoItems(vm, close)
            }
        }
    }
    val tip = rememberTip("Double-click to edit, right-click for options")
    val rowPx by rememberUpdatedState(with(androidx.compose.ui.platform.LocalDensity.current) { vm.lineHeight.toPx() })
    SideEffect { tip.part = { p ->
        val row = (p.y / rowPx).toInt(); val beat = view.beat(p.x)
        if (vm.scissors) null else vm.lines.getOrNull(row)?.track?.regions?.findLast { beat >= it.start && beat < it.end }?.let { it.id to Rect(p.x, row * rowPx, p.x + 1, (row + 1) * rowPx) }
    } }
    TipBubble(tip)
    Canvas(
        Modifier.fillMaxSize().tip(tip, hold = false).clipToBounds().semantics { contentDescription = "Arrangement. Double-tap an empty lane to add a region. Hold a region for its options." }.pointerInput(Unit) {
            var lastTap = 0L
            var lastTapAt = Offset.Zero
            awaitEachGesture {
                val down = awaitPress()
                val mouse = down.isMouse; val adding = currentEvent.isAdding
                val track = vm.lines.getOrNull((down.position.y / vm.lineHeight.toPx()).toInt())?.track
                val before = vm.picked
                if (track == null && before == null && !mouse) return@awaitEachGesture
                val beat = view.beat(down.position.x)
                val hit = track?.regions?.findLast { beat >= it.start && beat < it.end }
                if (vm.scissors && !currentEvent.buttons.isSecondaryPressed) {
                    val h = vm.lineHeight.toPx(); val near = 8.dp.toPx()
                    aimAt(down.position, h, near, currentEvent.keyboardModifiers.isAltPressed)
                    var moving = false
                    while (true) {
                        val e = awaitPointerEvent()
                        val c = e.changes.firstOrNull { it.pressed }
                        // A second finger pinches, and one that goes up or down scrolls.
                        if (e.changes.any { it.isConsumed }) { aim = null; return@awaitEachGesture }
                        if (c == null) break
                        val d = c.position - down.position
                        if (!moving) {
                            if (d.getDistance() < viewConfiguration.touchSlop) continue
                            if (!mouse && abs(d.y) > abs(d.x)) { aim = null; return@awaitEachGesture }
                            moving = true
                        }
                        c.consume()
                        if (hit == null) view.pan(c.position.x - c.previousPosition.x) else aimAt(Offset(c.position.x, down.position.y), h, near, e.keyboardModifiers.isAltPressed)
                    }
                    aim?.takeIf { hit != null }?.let { vm.cutAt(it.region, it.at, it.equal) }
                    aim = null
                    return@awaitEachGesture
                }
                val edge = hit != null && vm.picked == null && view.x(hit.end) - down.position.x < 16.dp.toPx() && hit.length * view.pxPerBeat > 48.dp.toPx()
                // The handles in the top corners of the selected region.
                val grip = track?.regions?.find { vm.picked == null && it.id == vm.regionId && it.isAudio && it.length * view.pxPerBeat > 48.dp.toPx() }?.takeIf { down.position.y % vm.lineHeight.toPx() < 24.dp.toPx() }?.let { r ->
                    val (a, b) = r.fadeGrips(view).let { (a, b) -> abs(a - down.position.x) to abs(b - down.position.x) }
                    if (min(a, b) > 20.dp.toPx()) null else r to if (a <= b) Drag.FadeIn else Drag.FadeOut
                }
                var mode = Drag.Pending
                var time = down.uptimeMillis
                while (true) {
                    val e = if (mode != Drag.Pending) awaitPointerEvent() else awaitUnlessHeld(down, time)
                    if (e == null) {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        if (hit != null) { if (vm.picked != null) vm.pick(hit.id, off = false) else vm.selectRegion(hit.id) } else { if (track == null) return@awaitEachGesture; vm.selectTrack(track.id); vm.selectRegion(null) }
                        held = Held(down.position, beat, hit != null)
                        // The rest of the touch does nothing.
                        do { val rest = awaitPointerEvent(); rest.changes.forEach { it.consume() } } while (rest.changes.any { it.pressed })
                        return@awaitEachGesture
                    }
                    time = e.changes[0].uptimeMillis
                    // A second finger came down, and pinches instead.
                    if (e.changes.any { it.isConsumed }) { draft = null; shift = 0.0; if (box != null) vm.pickThese(before.orEmpty()); box = null; return@awaitEachGesture }
                    val pressed = e.changes.filter { it.pressed }
                    if (pressed.isEmpty()) break
                    val c = pressed[0]
                    val d = c.position - down.position
                    if (mode == Drag.Pending) {
                        if (d.getDistance() < viewConfiguration.touchSlop) continue
                        if (!mouse && abs(d.y) > abs(d.x) && (before == null || hit != null)) return@awaitEachGesture  // let the track list scroll
                        mode = if (grip != null) grip.second else if (hit == null) (if (before != null || mouse) Drag.Box else Drag.Pan) else if (edge) Drag.Resize else Drag.Move
                        if (hit != null && grip == null) { if (vm.picked != null) vm.pick(hit.id, off = false) else vm.selectRegion(hit.id) }
                    }
                    c.consume()
                    val beats = (d.x / view.pxPerBeat).toDouble()
                    when (mode) {
                        Drag.Pan -> view.pan(c.position.x - c.previousPosition.x)
                        Drag.Box -> {
                            val a = down.position; val b = c.position
                            val area = Rect(min(a.x, b.x), min(a.y, b.y), max(a.x, b.x), max(a.y, b.y)); val h = vm.lineHeight.toPx()
                            box = area
                            vm.pickThese(before.orEmpty().takeIf { !mouse || adding }.orEmpty() + vm.lines.flatMapIndexed { i, l ->
                                l.track?.regions.orEmpty().filter { area.overlaps(Rect(view.x(it.start), i * h, view.x(it.end), (i + 1) * h)) }.map { it.id }
                            })
                        }
                        Drag.Move -> if (vm.picked != null) shift = max(-(vm.project.spanOf(vm.chosen)?.start ?: 0.0), snap(hit!!.start + beats, 1.0) - hit.start) else draft = hit!!.copy(start = max(0.0, snap(hit.start + beats, 1.0)))
                        Drag.Resize -> {
                            // Audio cannot be drawn out past the end of its file.
                            val limit = hit!!.clip?.let { c -> waves[c.file]?.let { w -> c.flex?.beat(w[0].toDouble()) ?: vm.project.tempo.let { it.beat(it.seconds(hit.start) + w[0] - c.offset) } - hit.start } }
                            draft = hit.copy(length = min(limit ?: Double.MAX_VALUE, max(1.0, snap(hit.length + beats, 1.0))))
                        }
                        Drag.FadeIn, Drag.FadeOut -> draft = grip!!.first.let { r ->
                            val at = view.beat(c.position.x).coerceIn(r.start, r.end); val long = if (mode == Drag.FadeIn) at - r.start else r.end - at
                            val old = if (mode == Drag.FadeIn) r.fadeIn else r.fadeOut
                            val new = if (long * view.pxPerBeat < 4.dp.toPx()) null else (old ?: Fade(0.0)).copy(length = min(long, r.length - (r.heardFades.let { (a, b) -> if (mode == Drag.FadeIn) b else a }?.length ?: 0.0)))
                            if (mode == Drag.FadeIn) r.copy(fadeIn = new) else r.copy(fadeOut = new)
                        }
                        else -> {}
                    }
                }
                draft?.let { r -> vm.edit { p -> p.updateRegion(r.id) { it.copy(start = r.start, length = r.length, fadeIn = r.fadeIn, fadeOut = r.fadeOut) } } }
                draft = null
                if (shift != 0.0) vm.moveRegions(vm.chosen, shift)
                // A mouse has the wheel to scroll with, so it can always draw boxes; an empty one is as good as none.
                if (mode == Drag.Box && mouse && vm.picked.isNullOrEmpty()) vm.stopPicking()
                shift = 0.0; box = null
                if (mode != Drag.Pending) return@awaitEachGesture
                val now = System.currentTimeMillis()
                val double = now - lastTap < 350 && (down.position - lastTapAt).getDistance() < 32.dp.toPx()
                lastTap = now; lastTapAt = down.position
                if (mouse && adding && hit != null && vm.picked == null) { vm.pickThese(setOfNotNull(vm.regionId, hit.id)); return@awaitEachGesture }
                if (mouse && !adding && hit == null && vm.picked != null) { vm.stopPicking(); track?.let { vm.selectTrack(it.id) }; vm.selectRegion(null); return@awaitEachGesture }
                if (vm.picked != null) {
                    if (hit != null) vm.pick(hit.id) else { track?.let { vm.selectTrack(it.id) }; vm.pickThese(emptySet()) }
                } else if (hit != null) {
                    if (double || vm.regionId == hit.id) open()
                    vm.selectRegion(hit.id)
                } else if (track != null) {
                    vm.selectTrack(track.id)
                    vm.selectRegion(null)
                    if (double) vm.newRegionAt(track.id, beat)
                }
            }
        }.pointerInput(Unit) {
            // A mouse shows the cut before it is made.
            awaitPointerEventScope {
                while (true) {
                    val e = awaitPointerEvent()
                    if (!vm.scissors || !e.changes[0].isMouse || e.buttons.areAnyPressed) continue
                    if (e.type == PointerEventType.Exit) aim = null else if (e.type == PointerEventType.Move || e.type == PointerEventType.Enter) aimAt(e.changes[0].position, vm.lineHeight.toPx(), 8.dp.toPx(), e.keyboardModifiers.isAltPressed)
                }
            }
        },
    ) {
        onWidth(size.width)
        val h = vm.lineHeight.toPx()
        vm.lines.forEachIndexed { i, l ->
            drawRect(if (l.stack != null) Studio.Window else if (l.id == vm.trackId) Color(0xFF2C2C30) else if (i % 2 == 0) Studio.Lane else Studio.LaneAlt, Offset(0f, i * h), Size(size.width, h - 1f))
        }
        timeGrid(view, vm.project.bars, 0.0, bottom = h * vm.lines.size)
        vm.lines.forEachIndexed { i, l ->
            if (l.stack != null) { overview(view, vm.project, l.stack, i * h, h - 1f); return@forEachIndexed }
            val t = l.track!!
            t.regions.forEach { r ->
                val together = vm.picked?.contains(r.id) == true
                val shown = draft?.takeIf { it.id == r.id } ?: if (together && shift != 0.0) r.copy(start = r.start + shift) else r
                region(view, shown, t, i * h, h - 1f, if (vm.picked != null) together else r.id == vm.regionId, t.muted, vm.project.tempo, waves) { at, w -> label(m, r.title(t), at, w, style, Color.Black) }
            }
        }
        aim?.let { a ->
            val i = vm.lines.indexOfFirst { l -> l.track?.regions?.any { it.id == a.region } == true }; val r = vm.project.regionOf(a.region)
            if (i >= 0 && r != null) (if (a.equal) r.cuts(a.at - r.start) else listOf(a.at)).forEach { drawLine(Color.White, Offset(view.x(it), i * h), Offset(view.x(it), (i + 1) * h - 1f), 2.dp.toPx()) }
        }
        box?.let {
            drawRect(Color(0x223D9BFF), it.topLeft, it.size)
            drawRect(Studio.Accent, it.topLeft, it.size, style = Stroke(1.dp.toPx()))
        }
    }
}

/** A stack's tracks in miniature, one under another. */
private fun DrawScope.overview(view: TimeViewport, p: Project, s: Stack, top: Float, height: Float) {
    val members = p.members(s)
    val row = (height - 8.dp.toPx()) / members.size
    val silent = s.muted || p.sum(s)?.muted == true
    members.forEachIndexed { i, t ->
        t.regions.forEach { r ->
            val x = view.x(r.start); val w = (r.length * view.pxPerBeat).toFloat()
            if (x < size.width && x + w > 0) drawRoundRect(
                if (silent || t.muted || r.muted) Color(0xFF6B6B70) else r.tint(t).copy(alpha = 0.75f),
                Offset(x + 1f, top + 4.dp.toPx() + i * row), Size(max(1f, w - 2f), max(1f, min(row - 1f, 14.dp.toPx()))), CornerRadius(2.dp.toPx()),
            )
        }
    }
}

/** Its name, and what kind it is. */
fun Region.title(t: Track): String {
    val kind = if (isFolder) compName else if (session != null) session.style.label else if (motion != null) motion.pattern.name else if (pattern != null) "Pattern" else if (clip?.flex != null) "Flex" else null
    return (if (muted) "Muted · " else "") + (name ?: t.name) + if (kind != null) " · $kind" else ""
}

/** What is heard of a folder: a take by name, or a mixture. */
val Region.compName get() = compParts().mapNotNull { it.third }.distinctBy { it.id }.let { l -> if (l.size == 1) "${l[0].name} (of ${takes.size})" else "Comp of ${takes.size} takes" }

fun DrawScope.wave(view: TimeViewport, tempo: TempoMap, wave: FloatArray, p: Piece, top: Float, bottom: Float, color: Color) {
    val mid = (top + bottom) / 2; val tall = (bottom - top) / 2 - 2.dp.toPx()
    val last = min(size.width, view.x(p.end) - 1f)
    var px = max(0f, view.x(p.start) + 1f)
    while (px < last) {
        val a = (p.source(tempo, view.beat(px)) * 100).toInt() + 1; val b = (p.source(tempo, view.beat(px + 2f)) * 100).toInt() + 1
        var peak = 0f
        for (i in max(1, a)..min(wave.lastIndex, max(a, b))) peak = max(peak, wave[i])
        val tallness = max(1f, min(1f, peak * if (p.clip.levels.isEmpty()) p.clip.gain else p.clip.gainAt(p.source(tempo, view.beat(px)))) * tall)
        drawLine(color, Offset(px, mid - tallness), Offset(px, mid + tallness), 2f)
        px += 2f
    }
}

/** Notes in miniature, from [start] in song time for [length]. */
fun DrawScope.noteStrip(view: TimeViewport, notes: List<Note>, start: Double, length: Double, top: Float, bottom: Float, color: Color) {
    if (notes.isEmpty()) return
    val lo = notes.minOf { it.pitch }; val span = max(8, notes.maxOf { it.pitch } - lo + 1); val row = (bottom - top) / span
    val left = max(0f, view.x(start) + 1f); val right = view.x(start + length) - 1f
    if (right > left) clipRect(left, top, right, bottom) {
        notes.forEach { n ->
            if (n.start < length) drawRect(
                color, Offset(view.x(start + n.start), top + (span - 1 - (n.pitch - lo)) * row),
                Size(max(2f, (n.length * view.pxPerBeat).toFloat() - 1f), max(2f, row * 0.85f)),
            )
        }
    }
}

fun Region.tint(t: Track) = color?.let(Studio.colors::getOrNull) ?: Studio.track(t)

internal fun DrawScope.region(
    view: TimeViewport, r: Region, t: Track, top: Float, height: Float, selected: Boolean, muted: Boolean,
    tempo: TempoMap, waves: Map<String, FloatArray>, title: (Offset, Float) -> Unit,
) {
    val x = view.x(r.start); val w = (r.length * view.pxPerBeat).toFloat()
    if (x > size.width || x + w < 0) return
    val base = if (muted || r.muted) Color(0xFF6B6B70) else r.tint(t)
    val radius = CornerRadius(6.dp.toPx())
    val at = Offset(x + 1f, top + 2f); val box = Size(w - 2f, height - 4f)
    drawRoundRect(lerp(base, Color.Black, 0.45f), at, box, radius)
    val bar = 15.dp.toPx()
    drawRoundRect(base, at, Size(box.width, bar), radius)
    drawRect(base, at + Offset(0f, bar / 2), Size(box.width, bar / 2))
    title(Offset(max(at.x, 0f) + 6.dp.toPx(), at.y + 1.dp.toPx()), w - 12.dp.toPx())
    val light = lerp(base, Color.White, 0.55f)
    r.pieces(tempo).forEach { p -> waves[p.clip.file]?.let { wave(view, tempo, it, p, at.y + bar, at.y + box.height, light) } }
    noteStrip(view, r.notes, r.start, r.length, at.y + bar + 3.dp.toPx(), top + height - 6.dp.toPx(), light)
    // Where the comp goes from one take to another.
    if (r.isFolder) r.compParts().drop(1).forEach { (from) -> view.x(r.start + from).let { drawLine(Color.Black, Offset(it, at.y + bar), Offset(it, at.y + box.height), 1.5.dp.toPx()) } }
    fades(view, r, at.y + bar, at.y + box.height)
    if (selected) drawRoundRect(Color.White, at, box, radius, style = Stroke(2.dp.toPx()))
    if (selected && r.isAudio && w > 48.dp.toPx()) r.fadeGrips(view).toList().forEach { drawCircle(Color.Black, 6.dp.toPx(), Offset(it, at.y + bar / 2)); drawCircle(Color.White, 4.5.dp.toPx(), Offset(it, at.y + bar / 2)) }
}
