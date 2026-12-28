package com.riffforge.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import com.riffforge.R
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private val KeysWidth = 64.dp
val EditorRulerHeight = 20.dp
private val LaneHeight = 64.dp

/** Vertical mapping: pitch rows, highest at the top. Some pitches may have none. */
@Stable
internal class PitchViewport(initialRow: Float) {
    var row by mutableFloatStateOf(initialRow)
    var scroll by mutableFloatStateOf(0f)  // pixels from pitch 127
    var height = 0f
    /** The pitches that have a row, from the lowest. */
    var rows by mutableStateOf((0..127).toList()); private set
    private val at get() = rows.lastIndex
    private val highest get() = max(0f, rows.size * row - height)
    fun has(pitch: Int) = rows.binarySearch(pitch) >= 0
    /** From the bottom. Without a row of its own, that of the next one up. */
    private fun index(pitch: Int) = rows.binarySearch(pitch).let { if (it < 0) -it - 1 else it }.coerceAtMost(at)
    fun y(pitch: Int) = (at - index(pitch)) * row - scroll
    /** The middle of the row, or somewhere between two. */
    fun y(pitch: Float) = (127.5f - pitch) * row - scroll
    fun pitch(y: Float) = rows[(at - floor((y + scroll) / row).toInt()).coerceIn(0, at)]
    fun pan(dy: Float) { scroll = (scroll - dy).coerceIn(0f, highest) }
    fun center(pitch: Float) { val near = floor(pitch).toInt().coerceIn(0, 127); scroll = ((at - index(near) - (pitch - near)) * row - height / 2).coerceIn(0f, highest) }
    /** Those on screen, from the lowest. */
    fun shown(height: Float) = rows.subList(index(pitch(height)), index(pitch(0f)) + 1)
    /** Changes which pitches have rows, with what is in the middle staying there. */
    fun show(new: List<Int>) { if (new == rows) return; val middle = pitch(height / 2); rows = new; center(middle.toFloat()) }
    /** Where each of [pitches] goes when all are moved up by [by] rows, or as far as they can be. */
    fun moved(pitches: Collection<Int>, by: Int): Map<Int, Int> {
        val all = pitches.map(::index); val step = by.coerceIn(-all.min(), at - all.max())
        return pitches.associateWith { rows[index(it) + step] }
    }
}

@Composable
fun PianoRoll(vm: DawViewModel, modifier: Modifier = Modifier) {
    val track = vm.track
    if (track == null) { EmptyHint("Add a track to start writing."); return }
    vm.region?.let { r -> if (r.isFolder && (r.isAudio || !vm.takeNotes)) { TakeEditor(vm, track, r, modifier); return } }
    vm.region?.let { r -> if (r.clip != null && !vm.showInput) { FlexEditor(vm, track, r, modifier); return } }
    if (!track.instrument.hasNotes) { NoNotes(vm, track, modifier); return }
    if (!vm.madeNotes) vm.region?.let { r ->
        r.session?.let { SessionEditor(vm, track, r, it, modifier); return }
        r.motion?.let { MotionEditor(vm, track, r, it, modifier); return }
        r.pattern?.let { StepEditor(vm, track, r, it, modifier); return }
    }
    val density = LocalDensity.current
    val view = rememberEditorView(vm)
    val pitches = remember { PitchViewport(with(density) { 20.dp.toPx() }) }
    var gridSize by remember { mutableStateOf(Size.Zero) }
    FollowPlayhead(view, vm.head) { gridSize.width }

    ShowRegion(vm, view) { gridSize.width }
    val key = vm.project.key.takeIf { !track.instrument.isKit }
    val limited = key != null && vm.onlyScale
    val used = if (limited) vm.sheet.flatMapTo(sortedSetOf<Int>()) { r -> r.notes.map { it.pitch } } else null
    LaunchedEffect(key, limited, used) { pitches.show(if (key != null && used != null) key.rows(used) else (0..127).toList()) }
    // Bring the notes into view when another region or track is opened.
    LaunchedEffect(vm.regionId, vm.trackId, gridSize.height > 0) {
        if (gridSize.height <= 0) return@LaunchedEffect
        pitches.height = gridSize.height
        val r = vm.region
        val used = r?.notes?.map { it.pitch }.orEmpty()
        pitches.center(if (used.isNotEmpty()) (used.min() + used.max()) / 2f else track.instrument.let { if (it.isBass) 36f else if (it.isKit || it.isStringed) 44f else it.middle.toFloat() })
    }

    Column(modifier.background(Studio.Window)) {
        EditorToolbar(vm, track) { RollTools(vm, track) }
        Row(Modifier.fillMaxWidth().weight(1f)) {
            Keys(vm, track, pitches)
            Column(Modifier.weight(1f)) {
                EditorRuler(vm, view)
                Box(Modifier.weight(1f).fillMaxWidth().onSizeChanged { gridSize = Size(it.width.toFloat(), it.height.toFloat()); pitches.height = gridSize.height }) {
                    NoteGrid(vm, track, view, pitches) { if (it != gridSize) { gridSize = it; pitches.height = it.height } }
                    Canvas(Modifier.fillMaxSize().clipToBounds()) { playhead(view, vm.head, vm.recording) }
                }
                vm.wheelLane.let { n -> if (n == null) VelocityLane(vm, track, view) else WheelLane(vm, track, n, view, Modifier.height(LaneHeight)) }
            }
        }
    }
}

/** Opens the notes of a region that is made from something else. */
@Composable
fun NotesButton(vm: DawViewModel, height: androidx.compose.ui.unit.Dp = 40.dp) = TextToggle("Edit notes", "Show the notes in the piano roll", false, { vm.madeNotes = true }, height = height, padding = 12.dp)

@Composable
fun EditorToolbar(vm: DawViewModel, track: Track, extra: @Composable RowScope.() -> Unit = {}) {
    var snapMenu by remember { mutableStateOf(false) }
    var editMenu by remember { mutableStateOf(false) }
    var regionPage by remember { mutableStateOf(false) }
    var dialog by remember { mutableIntStateOf(0) }
    if (dialog == 1) SwingDialog(vm) { dialog = 0 }
    if (dialog == 2) HumanizeDialog({ dialog = 0 }, vm::humanize)
    Row(
        Modifier.fillMaxWidth().background(Studio.Panel).horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (vm.region?.isFolder == true && vm.pane == Pane.Roll) TextToggle("‹ Takes", "Show takes", false, { vm.takeNotes = false }, height = 36.dp)
        vm.region?.takeIf { it.generated && vm.pane == Pane.Roll }?.let { r ->
            val what = if (r.motion != null) "Chords" else if (r.session != null) "Player" else "Steps"
            TextToggle("‹ $what", "Show ${what.lowercase()}", false, { vm.madeNotes = false }, height = 36.dp)
        }
        StudioButton(R.drawable.ic_pencil, "Draw tool", { vm.tool = Tool.Draw }, on = vm.tool == Tool.Draw, size = 36.dp)
        StudioButton(R.drawable.ic_pointer, "Select tool", { vm.tool = Tool.Select }, on = vm.tool == Tool.Select, size = 36.dp)
        StudioButton(R.drawable.ic_eraser, "Erase tool", { vm.tool = Tool.Erase }, on = vm.tool == Tool.Erase, size = 36.dp)
        Spacer(Modifier.width(4.dp))
        Box {
            TextToggle("Snap ${vm.snap.label}", "Snap ${vm.snap.label}", false, { snapMenu = true }, height = 36.dp)
            DropdownMenu(snapMenu, { snapMenu = false }) {
                Snap.entries.forEach { DropdownMenuItem({ Text(it.label) }, { vm.snap = it; snapMenu = false }) }
            }
        }
        Box {
            TextToggle("Edit", "Edit notes", false, { editMenu = true; regionPage = false }, height = 36.dp)
            DropdownMenu(editMenu, { editMenu = false }) {
                val some = vm.notes.isNotEmpty()
                val item = @Composable { text: String, on: Boolean, f: () -> Unit -> DropdownMenuItem({ Text(text) }, { editMenu = false; f() }, enabled = on) }
                if (regionPage) {
                    MenuItem("‹ Notes") { regionPage = false }; HorizontalDivider()
                    RegionItems(vm) { editMenu = false }
                } else {
                    if (some) NoteItems(vm, track) { editMenu = false } else {
                        item("Select all", vm.region?.notes?.isNotEmpty() == true) { vm.selectNotes { true } }
                        item("Paste at playhead", vm.clipboard.isNotEmpty() && vm.region != null) { vm.paste() }
                        item("Quantize region", vm.region != null) { vm.quantize() }
                        item("Swing", vm.region != null) { dialog = 1 }
                        item("Humanize", vm.region != null) { dialog = 2 }
                    }
                    HorizontalDivider()
                    MenuItem("Region  ›", vm.region != null) { regionPage = true }
                }
            }
        }
        if (track.instrument.isStringed) {
            Spacer(Modifier.width(4.dp))
            TechniqueButtons(vm, track)
            ClearTechniques(vm)
        }
        if (vm.notes.isNotEmpty()) StudioButton(R.drawable.ic_delete, "Delete selected notes", { vm.deleteNotes() }, size = 36.dp)
        extra()
    }
}

/** The time axis both note editors share. */
@Composable
fun rememberEditorView(vm: DawViewModel): TimeViewport {
    val density = LocalDensity.current
    return remember(vm) { vm.editorView ?: TimeViewport(with(density) { 92.dp.toPx() }).also { vm.editorView = it } }
}

/** Scrolls to a newly opened region unless some of it is already on screen. */
@Composable
fun ShowRegion(vm: DawViewModel, view: TimeViewport, width: () -> Float) = LaunchedEffect(vm.regionId, width() > 0) {
    val r = vm.region
    val w = width()
    if (r != null && w > 0 && !vm.live.playing && (view.x(r.end) <= 0 || view.x(r.start) >= w * 0.9f)) view.scroll = r.start
}

/** The piano down the side. Press to hear a note, drag to scroll. */
@Composable
private fun Keys(vm: DawViewModel, track: Track, pitches: PitchViewport) {
    val m = rememberTextMeasurer(64)
    val style = MaterialTheme.typography.labelSmall
    var down by remember { mutableStateOf<Int?>(null) }
    val drums = track.instrument.isKit
    Column(Modifier.width(KeysWidth)) {
        Box(Modifier.fillMaxWidth().height(EditorRulerHeight).background(Studio.Panel))
        Canvas(
            Modifier.fillMaxWidth().weight(1f).clipToBounds().semantics { contentDescription = "Piano keys" }.pointerInput(track.id, track.instrument) {
                awaitEachGesture {
                    val first = awaitFirstDown()
                    first.consume()
                    val pitch = pitches.pitch(first.position.y)
                    vm.noteOn(track, pitch, 0.8f, vm.articulation)
                    down = pitch
                    try { drag(first.id) { pitches.pan(it.position.y - it.previousPosition.y); it.consume() } }
                    finally { vm.noteOff(track, pitch); down = null }
                }
            },
        ) {
            drawRect(if (drums) Studio.Panel else Color(0xFFE9E9EC))
            val lit = Studio.track(track)
            val all = pitches.rows.size == 128
            for (p in pitches.shown(size.height)) {
                val y = pitches.y(p); val h = pitches.row
                if (drums) {
                    if (p == down) drawRect(lit, Offset(0f, y), Size(size.width, h))
                    track.drumName(p)?.let { label(m, it, Offset(4.dp.toPx(), y + (h - 13.dp.toPx()) / 2), size.width - 4.dp.toPx(), style, Studio.Text) }
                    drawLine(Studio.Line, Offset(0f, y + h), Offset(size.width, y + h))
                } else if (!all) {
                    // With some left out they are no longer a keyboard, so each has its name.
                    val black = isBlackKey(p)
                    drawRect(if (p == down) lit else if (black) Color(0xFF1A1A1C) else Color(0xFFE9E9EC), Offset(0f, y), Size(size.width, h))
                    drawLine(Color(0xFF9A9AA0), Offset(0f, y + h), Offset(size.width, y + h))
                    label(m, noteName(p), Offset(6.dp.toPx(), y + (h - 13.dp.toPx()) / 2), size.width - 6.dp.toPx(), style, if (black) Color(0xFFC8C8CC) else Color(0xFF55555A))
                } else if (isBlackKey(p)) {
                    // The gap between white keys falls behind the middle of each black key.
                    drawLine(Color(0xFF9A9AA0), Offset(0f, y + h / 2), Offset(size.width, y + h / 2))
                    drawRoundRect(if (p == down) lit else Color(0xFF1A1A1C), Offset(0f, y), Size(size.width * 0.6f, h), CornerRadius(3.dp.toPx()))
                } else {
                    if (p == down) drawRect(lit, Offset(0f, y), Size(size.width, h))
                    if (p % 12 == 0 || p % 12 == 5) drawLine(Color(0xFF9A9AA0), Offset(0f, y + h), Offset(size.width, y + h))
                    if (p % 12 == 0) label(m, noteName(p), Offset(size.width - 24.dp.toPx(), y + (h - 13.dp.toPx()) / 2), 24.dp.toPx(), style, Color(0xFF55555A))
                }
            }
        }
        Column(Modifier.fillMaxWidth().height(LaneHeight).background(Studio.Panel).padding(2.dp), Arrangement.SpaceBetween) {
            if (vm.wheelLane == null && track.instrument.isStringed) Text("Technique", Modifier.padding(horizontal = 4.dp), style = style, color = Studio.Dim)
            LaneChoice(vm, track)
        }
    }
}

@Composable
fun EditorRuler(vm: DawViewModel, view: TimeViewport) {
    val m = rememberTextMeasurer(64)
    val style = MaterialTheme.typography.labelSmall
    Canvas(
        Modifier.fillMaxWidth().height(EditorRulerHeight).background(Studio.Panel).clipToBounds().semantics { contentDescription = "Editor ruler" }.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(); down.consume()
                vm.seekSheet(view.beat(down.position.x), vm.snap.beats)
                drag(down.id) { it.consume(); vm.seekSheet(view.beat(it.position.x), vm.snap.beats) }
            }
        },
    ) {
        val bars = vm.project.bars
        timeGrid(view, bars, 0.0)
        var at = bars.down(view.scroll); var free = -1f
        while (view.x(at) < size.width) {
            val p = bars.position(at + 1e-6); val step = bars.signature(at).beatLength
            val x = view.x(at)
            // Beats get numbers only where there is room for all of them.
            if (x >= free && (p.beat == 0 || step * view.pxPerBeat > 34.dp.toPx())) {
                label(m, if (p.beat == 0) "${p.bar + 1}" else "${p.bar + 1}.${p.beat + 1}", Offset(x + 3.dp.toPx(), 3.dp.toPx()), 40.dp.toPx(), style, if (p.beat == 0) Studio.Text else Studio.Dim)
                free = x + 24.dp.toPx()
            }
            at += step
        }
        val x = view.x(vm.head.beat)
        if (x >= 0) drawCircle(Color.White, 4.dp.toPx(), Offset(x, size.height - 4.dp.toPx()))
    }
}

private enum class NoteDrag { Pending, Create, Move, Resize, Marquee, Erase, Transform }

/** A note positioned in song time, so notes of every region on the track share one canvas. */
private data class Placed(val region: Region, val note: Note) { val start get() = region.start + note.start }

@Composable
private fun NoteGrid(vm: DawViewModel, track: Track, view: TimeViewport, pitches: PitchViewport, onSize: (Size) -> Unit) {
    val m = rememberTextMeasurer(256)
    val style = MaterialTheme.typography.labelSmall
    val color = Studio.track(track)
    var draft by remember { mutableStateOf<Map<Long, Note>>(emptyMap()) }  // notes mid-drag, region time
    var created by remember { mutableStateOf<Note?>(null) }                 // new note, song time
    var marquee by remember { mutableStateOf<Rect?>(null) }
    val haptic = LocalHapticFeedback.current
    var held by remember { mutableStateOf<HeldNote?>(null) }
    HeldNoteMenu(vm, track, held) { held = null }

    Canvas(
        Modifier.fillMaxSize().clipToBounds().wheelTime(view) { pitches.pan(it) }.semantics { contentDescription = "Note grid. Hold a note for its options." }.pointerInput(track.id) {
            fun hit(at: Offset): Placed? {
                val b = view.beat(at.x); val p = pitches.pitch(at.y); val pad = 6.dp.toPx() / view.pxPerBeat
                val all = vm.sheet.flatMap { r -> r.notes.filter { it.pitch == p && it.start < r.length }.map { Placed(r, it) } }
                return all.findLast { b >= it.start && b < it.start + it.note.length } ?: all.findLast { b >= it.start - pad && b < it.start + it.note.length + pad }
            }
            fun audition(pitch: Int, v: Float, a: Articulation, e: Expression) {
                vm.track?.let { com.riffforge.audio.AudioController.noteOn(it.slot, pitch, v, a, if (it.instrument.isStringed) Note(0, 0.0, 1.0, pitch, v, a, expression = e).liveTechnique() else Technique()) }
            }
            fun hush(pitch: Int) { vm.track?.let { com.riffforge.audio.AudioController.noteOff(it.slot, pitch) } }

            awaitEachGesture {
                val down = awaitPress()
                val at = down.position
                val target = hit(at)
                val grid = vm.snap.beats
                val before = vm.notes
                var mode = NoteDrag.Pending
                var sounding: Int? = null
                var time = down.uptimeMillis
                val say = { pitch: Int, v: Float, a: Articulation ->
                    if (sounding != pitch) { sounding?.let(::hush); audition(pitch, v, a, target?.note?.expression ?: vm.expression); sounding = pitch }
                }
                val eraseKey = "erase${down.uptimeMillis}"
                val nearEnd = target != null && view.x(target.start + target.note.length) - at.x < min(14.dp.toPx(), (target.note.length * view.pxPerBeat).toFloat() * 0.35f)

                fun erase(p: Offset) { hit(p)?.let { vm.selectRegion(it.region.id); vm.deleteNotes(setOf(it.note.id), eraseKey) } }
                try {
                    if (vm.tool != Tool.Erase && target != null) {
                        if (vm.regionId != target.region.id) vm.selectRegion(target.region.id)
                        if (target.note.id !in vm.notes) vm.notes = if (vm.tool == Tool.Select) vm.notes + target.note.id else setOf(target.note.id)
                        if (!vm.live.playing) say(target.note.pitch, target.note.velocity, target.note.articulation)
                    }
                    while (true) {
                        val e = if (mode != NoteDrag.Pending || vm.tool == Tool.Erase) awaitPointerEvent() else awaitUnlessHeld(down, time)
                        if (e == null) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            sounding?.let(::hush); sounding = null
                            held = HeldNote(at, view.beat(at.x), target != null)
                            // The rest of the touch does nothing.
                            do { val rest = awaitPointerEvent(); rest.changes.forEach { it.consume() } } while (rest.changes.any { it.pressed })
                            return@awaitEachGesture
                        }
                        time = e.changes[0].uptimeMillis
                        val pressed = e.changes.filter { it.pressed }
                        if (pressed.isEmpty()) break
                        if (pressed.size > 1) { mode = NoteDrag.Transform; created = null; draft = emptyMap(); marquee = null; sounding?.let(::hush); sounding = null }
                        if (mode == NoteDrag.Transform) {
                            if (pressed.size > 1) view.zoom(e.calculateZoom(), e.calculateCentroid().x)
                            val pan = e.calculatePan()
                            view.pan(pan.x); pitches.pan(pan.y)
                            e.changes.forEach { it.consume() }
                            continue
                        }
                        val c = pressed[0]
                        val d = c.position - at
                        c.consume()
                        if (mode == NoteDrag.Pending) {
                            if (d.getDistance() < viewConfiguration.touchSlop) continue
                            mode = when {
                                vm.tool == Tool.Erase -> NoteDrag.Erase
                                target != null -> if (nearEnd) NoteDrag.Resize else NoteDrag.Move
                                vm.tool == Tool.Draw -> NoteDrag.Create
                                else -> NoteDrag.Marquee
                            }
                        }
                        val beats = (d.x / view.pxPerBeat).toDouble()
                        when (mode) {
                            NoteDrag.Create -> {
                                val start = snapDown(view.beat(at.x), grid); val pitch = pitches.pitch(at.y)
                                val end = view.beat(c.position.x)
                                val len = max(if (grid > 0) grid else 0.05, if (grid > 0) snap(end - start, grid) else end - start)
                                created = Note(0, start, len, pitch, articulation = vm.articulation, expression = vm.newExpression)
                                if (!vm.live.playing) say(pitch, 0.85f, vm.articulation)
                            }
                            NoteDrag.Move -> {
                                // Snap the grabbed note; the rest keep their spacing. Whole-group limits stop bunching at edges.
                                val chosen = target!!.region.notes.filter { it.id in vm.notes }
                                var shift = if (grid > 0) snap(target.start + beats, grid) - target.start else beats
                                shift = shift.coerceIn(-chosen.minOf { it.start }, max(0.0, target.region.length - MinNoteLength - chosen.maxOf { it.start }))
                                val to = pitches.moved(chosen.map { it.pitch }.toSet(), (-d.y / pitches.row).roundToInt())
                                draft = chosen.associate { it.id to it.copy(start = it.start + shift, pitch = to.getValue(it.pitch)) }
                                if (!vm.live.playing) say(to[target.note.pitch] ?: target.note.pitch, target.note.velocity, target.note.articulation)
                            }
                            NoteDrag.Resize -> {
                                val end = target!!.start + target.note.length
                                val by = if (grid > 0) snap(end + beats, grid) - end else beats
                                draft = target.region.notes.filter { it.id in vm.notes }.associate { it.id to it.copy(length = max(if (grid > 0) min(grid, it.length) else MinNoteLength, it.length + by)) }
                            }
                            NoteDrag.Marquee -> {
                                val box = Rect(min(at.x, c.position.x), min(at.y, c.position.y), max(at.x, c.position.x), max(at.y, c.position.y))
                                marquee = box
                                val r = vm.region
                                vm.notes = before + r?.notes?.filter { n ->
                                    val x = view.x(r.start + n.start); val y = pitches.y(n.pitch)
                                    box.overlaps(Rect(x, y, x + (n.length * view.pxPerBeat).toFloat(), y + pitches.row))
                                }?.map { it.id }.orEmpty()
                            }
                            NoteDrag.Erase -> erase(c.position)
                            else -> {}
                        }
                    }
                    val moved = draft; val new = created
                    when {
                        moved.isNotEmpty() -> vm.changeNotes(ids = moved.keys) { moved[it.id] ?: it }
                        new != null -> vm.drawNote(new)
                        mode == NoteDrag.Pending && vm.tool == Tool.Erase -> erase(at)
                        mode == NoteDrag.Pending && target == null && vm.tool == Tool.Draw -> {
                            val pitch = pitches.pitch(at.y)
                            if (!vm.live.playing) say(pitch, 0.85f, vm.articulation)
                            vm.drawNote(Note(0, snapDown(view.beat(at.x), grid), if (grid > 0) grid else 0.25, pitch, articulation = vm.articulation, expression = vm.newExpression))
                        }
                        mode == NoteDrag.Pending && target == null -> vm.notes = emptySet()
                        mode == NoteDrag.Pending && target != null && vm.tool == Tool.Select && target.note.id in before -> vm.notes = before - target.note.id
                    }
                } finally {
                    draft = emptyMap(); created = null; marquee = null
                    sounding?.let(::hush)
                }
            }
        },
    ) {
        onSize(size)
        val row = pitches.row
        val drums = track.instrument.isKit
        drawRect(Studio.Lane)
        val key = vm.project.key.takeIf { !drums }
        for (p in pitches.shown(size.height)) {
            val y = pitches.y(p)
            if (key != null && (p - key.root).mod(12) == 0) drawRect(Color(0xFF3A3D47), Offset(0f, y), Size(size.width, row))
            else if (if (drums) p !in DrumNames else if (key != null) p !in key else isBlackKey(p)) drawRect(Studio.LaneAlt, Offset(0f, y), Size(size.width, row))
            drawLine(if (p % 12 == 0 && !drums) Color(0x40FFFFFF) else Color(0x0FFFFFFF), Offset(0f, y + row), Offset(size.width, y + row))
        }
        val regions = vm.sheet
        regions.forEach { r ->
            val x = view.x(r.start); val w = (r.length * view.pxPerBeat).toFloat()
            drawRect(color.copy(alpha = if (r.id == vm.regionId) 0.10f else 0.04f), Offset(x, 0f), Size(w, size.height))
        }
        timeGrid(view, vm.project.bars, vm.snap.beats)
        regions.forEach { r ->
            if (r.id != vm.regionId) return@forEach
            listOf(r.start, r.end).forEach { val x = view.x(it); drawLine(color, Offset(x, 0f), Offset(x, size.height), 2.dp.toPx()) }
        }

        if (vm.ghosts && vm.cell == null) vm.project.tracks.forEach { t ->
            if (t.id == track.id || t.instrument.isKit != drums || t.muted || (vm.ghostOf != null && vm.ghostOf != t.id && vm.project.track(vm.ghostOf) != null)) return@forEach
            val faint = lerp(Studio.track(t), Color.White, 0.2f)
            t.regions.forEach { r ->
                if (!r.muted && view.x(r.end) > 0 && view.x(r.start) < size.width) r.notes.forEach { n ->
                    if (n.start < r.length && !n.muted && pitches.has(n.pitch)) {
                        val x = view.x(r.start + n.start); val w = max(3f, (min(n.length, r.length - n.start) * view.pxPerBeat).toFloat() - 1f); val y = pitches.y(n.pitch)
                        if (x < size.width && x + w > 0 && y < size.height && y + row > 0) {
                            drawRoundRect(faint.copy(alpha = 0.22f), Offset(x, y + 1f), Size(w, row - 2f), CornerRadius(3.dp.toPx()))
                            drawRoundRect(faint.copy(alpha = 0.5f), Offset(x, y + 1f), Size(w, row - 2f), CornerRadius(3.dp.toPx()), style = Stroke(1f))
                        }
                    }
                }
            }
        }

        fun note(start: Double, n: Note, selected: Boolean, dim: Boolean) {
            val x = view.x(start); val w = max(4f, (n.length * view.pxPerBeat).toFloat() - 1f); val y = pitches.y(n.pitch)
            if (x > size.width || x + w < 0 || y > size.height || y + row < 0) return
            // Velocity shades the fill; muted techniques get a darker body, as if damped.
            var fill = lerp(lerp(color, Color.Black, 0.45f), lerp(color, Color.White, 0.25f), n.velocity)
            if (n.articulation == Articulation.PalmMute || n.articulation == Articulation.Dead) fill = lerp(fill, Color.Black, 0.35f)
            if (n.muted) fill = Color(0xFF55555A)
            if (dim) fill = fill.copy(alpha = 0.45f)
            val radius = CornerRadius(3.dp.toPx())
            drawRoundRect(fill, Offset(x, y + 1f), Size(w, row - 2f), radius)
            drawRoundRect(if (selected) Color.White else Color(0x80000000), Offset(x, y + 1f), Size(w, row - 2f), radius, style = Stroke(if (selected) 2.dp.toPx() else 1f))
            if (row >= 14.dp.toPx()) {
                val tag = if (n.articulation == Articulation.Open || drums) "" else n.articulation.tag + " "
                label(m, tag + if (drums) "" else "${noteName(n.pitch)} ${n.expression.marks}", Offset(x + 2.dp.toPx(), y + (row - 13.dp.toPx()) / 2), w - 2.dp.toPx(), style, Color.White)
            }
        }
        regions.forEach { r ->
            r.notes.forEach { n -> if (n.start < r.length) (draft[n.id] ?: n).let { note(r.start + it.start, it, n.id in vm.notes, r.id != vm.regionId) } }
        }
        created?.let { note(it.start, it, selected = true, dim = false) }
        marquee?.let {
            drawRect(Color(0x223D9BFF), it.topLeft, it.size)
            drawRect(Studio.Accent, it.topLeft, it.size, style = Stroke(1.dp.toPx()))
        }
    }
}

/** Drag stems to set velocity. On strings, the strip above shows and toggles palm mutes. */
@Composable
private fun VelocityLane(vm: DawViewModel, track: Track, view: TimeViewport) {
    val m = rememberTextMeasurer(64)
    val style = MaterialTheme.typography.labelSmall
    val color = Studio.track(track)
    val strip = if (track.instrument.isStringed) 20.dp else 0.dp
    Canvas(
        Modifier.fillMaxWidth().height(LaneHeight).background(Color(0xFF1E1E20)).clipToBounds()
            .semantics { contentDescription = "Velocity lane" }
            .pointerInput(track.id, track.instrument) {
                fun near(x: Float): Set<Long> {
                    val r = vm.region ?: return emptySet()
                    val b = view.beat(x) - r.start
                    val best = r.notes.minByOrNull { abs(it.start - b) } ?: return emptySet()
                    if (abs(best.start - b) * view.pxPerBeat > 24.dp.toPx()) return emptySet()
                    return r.notes.filter { abs(it.start - best.start) < 1e-3 }.map { it.id }.toSet()
                }
                awaitEachGesture {
                    val down = awaitFirstDown(); down.consume()
                    val top = strip.toPx()
                    if (down.position.y < top) {
                        val r = vm.region ?: return@awaitEachGesture
                        val b = view.beat(down.position.x) - r.start
                        val under = r.notes.filter { b >= it.start && b < it.end }.map { it.id }.toSet().ifEmpty { near(down.position.x) }
                        val mute = r.notes.any { it.id in under && it.articulation != Articulation.PalmMute }
                        vm.changeNotes(ids = under) { it.copy(articulation = if (mute) Articulation.PalmMute else Articulation.Open) }
                        return@awaitEachGesture
                    }
                    val key = "velocity${down.uptimeMillis}"
                    val set = { p: Offset ->
                        val v = 1f - (p.y - top) / (size.height - top)
                        val ids = near(p.x)
                        // Dragging one selected stem moves the whole selection.
                        vm.changeNotes(key, if (ids.any { it in vm.notes }) vm.notes else ids) { it.copy(velocity = v) }
                    }
                    set(down.position)
                    drag(down.id) { it.consume(); set(it.position) }
                }
            },
    ) {
        val top = strip.toPx(); val r = vm.region ?: return@Canvas
        timeGrid(view, vm.project.bars, 0.0)
        if (top > 0) drawLine(Studio.Line, Offset(0f, top), Offset(size.width, top), 2f)
        r.notes.sortedBy { it.start }.forEach { n ->
            if (n.start >= r.length) return@forEach
            val x = view.x(r.start + n.start); val w = max(3f, (n.length * view.pxPerBeat).toFloat() - 1f)
            if (x > size.width || x + w < 0) return@forEach
            val marks = listOf(n.articulation.tag.takeIf { n.articulation != Articulation.Open }.orEmpty(), n.expression.marks).filter { it.isNotEmpty() }.joinToString(" ")
            if (top > 0 && marks.isNotEmpty()) {
                drawRoundRect(lerp(color, Color.Black, 0.3f), Offset(x, 2.dp.toPx()), Size(w, top - 4.dp.toPx()), CornerRadius(3.dp.toPx()))
                label(m, marks, Offset(x + 2.dp.toPx(), 3.dp.toPx()), w - 2.dp.toPx(), style, Color.White)
            }
            val y = top + (1f - n.velocity) * (size.height - top)
            val c = if (n.id in vm.notes) Color.White else color
            drawLine(c, Offset(x + 1.dp.toPx(), size.height), Offset(x + 1.dp.toPx(), y), 2.dp.toPx())
            drawCircle(c, 3.5.dp.toPx(), Offset(x + 1.dp.toPx(), max(top + 3.5.dp.toPx(), y)))
        }
    }
}
