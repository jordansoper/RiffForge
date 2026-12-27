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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.riffforge.R
import com.riffforge.audio.AudioController
import com.riffforge.audio.ParamRange
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round

private val PitchKeys = 44.dp
internal enum class FlexDrag { Pending, View, Marker, Pitch, Time }

/** An audio region with its timing, and in Flex Pitch its notes, to move about. */
@Composable
fun FlexEditor(vm: DawViewModel, track: Track, region: Region, modifier: Modifier = Modifier) {
    val clip = region.clip ?: return
    val flex = clip.flex
    val view = rememberEditorView(vm)
    val density = LocalDensity.current
    val pitches = remember { PitchViewport(with(density) { 22.dp.toPx() }) }
    var width by remember { mutableFloatStateOf(0f) }
    var tall by remember { mutableFloatStateOf(0f) }
    var levelling by remember(region.id) { mutableStateOf(false) }
    var marker by remember(region.id) { mutableStateOf<Int?>(null) }
    var chosen by remember(region.id) { mutableStateOf(emptySet<Int>()) }
    var draft by remember(region.id) { mutableStateOf<Region?>(null) }
    val waves by AudioController.waveforms.collectAsState()
    val loaded = clip.file in waves
    val heard by produceState<Heard?>(null, clip.file, loaded, flex != null) { if (loaded && flex != null) value = AudioController.listen(clip.file) }
    val inPitch = flex?.mode == FlexMode.Pitch
    FollowPlayhead(view, vm.head) { width }
    ShowRegion(vm, view) { width }
    // The first time, take the notes that were found. It is one step with turning Flex Pitch on.
    LaunchedEffect(region.id, inPitch, heard) {
        val h = heard
        if (inPitch && h != null && flex.notes.isEmpty()) {
            if (h.notes.isEmpty()) vm.message = "No single notes were found in this recording. Flex Pitch needs a voice or an instrument playing one note at a time."
            else vm.edit("flex${region.id}") { p -> p.updateRegion(region.id) { r -> r.copy(clip = r.clip?.copy(flex = r.clip.flex?.copy(notes = h.notes))) } }
        }
    }
    LaunchedEffect(region.id, inPitch, flex?.notes.isNullOrEmpty(), tall > 0) {
        if (inPitch && tall > 0) flex.let { f ->
            val from = f.source(0.0); val to = f.source(region.length)
            f.notes.filter { it.end > from && it.start < to }.map { it.to }.sorted().let { if (it.isNotEmpty()) pitches.center(it[it.size / 2]) }
        }
    }
    // Undo can leave fewer than were selected.
    val selection = chosen.filterTo(HashSet()) { it < (flex?.notes?.size ?: 0) }
    val selectedMarker = marker?.takeIf { flex != null && it < flex.markers.size }
    val shown = draft ?: region
    val change = { r: Region -> vm.edit { p -> p.updateRegion(region.id) { r } } }

    Column(modifier.background(Studio.Window)) {
        FlexToolbar(vm, region, heard, selection, selectedMarker, levelling, { levelling = !levelling }, { marker = null }) { chosen = it; marker = null }
        Row(Modifier.fillMaxWidth()) {
            if (inPitch) Spacer(Modifier.width(PitchKeys).height(EditorRulerHeight).background(Studio.Panel))
            Box(Modifier.weight(1f)) { EditorRuler(vm, view) }
        }
        Row(if (inPitch) Modifier.fillMaxWidth().height(76.dp) else Modifier.fillMaxWidth().weight(1f)) {
            if (inPitch) Spacer(Modifier.width(PitchKeys).fillMaxHeight().background(Studio.Panel))
            Box(Modifier.weight(1f).fillMaxHeight()) {
                TimingLane(vm, track, region, shown, view, heard, waves[clip.file], selectedMarker, { width = it }, { marker = it; chosen = emptySet() }, { draft = it }, change)
                if (levelling) LevelLane(vm, region, shown, view, { draft = it }, change)
                Canvas(Modifier.fillMaxSize().clipToBounds()) { playhead(view, vm.head, vm.recording) }
            }
        }
        if (inPitch) {
            Row(Modifier.fillMaxWidth().weight(1f)) {
                PitchLabels(pitches)
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    PitchLane(vm, track, region, shown, view, pitches, { tall = it }, heard, selection, { chosen = it; marker = null }, { draft = it }, change)
                    Canvas(Modifier.fillMaxSize().clipToBounds()) { playhead(view, vm.head, vm.recording) }
                }
            }
            NoteControls(vm, region, flex, selection)
        }
    }
}

@Composable
private fun FlexToolbar(vm: DawViewModel, region: Region, heard: Heard?, selection: Set<Int>, marker: Int?, levelling: Boolean, onLevels: () -> Unit, deselect: () -> Unit, choose: (Set<Int>) -> Unit) {
    val clear = { choose(emptySet()) }
    val flex = region.clip!!.flex
    val working by AudioController.flexing.collectAsState()
    var modes by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var dialog by remember { mutableIntStateOf(0) }
    Row(
        Modifier.fillMaxWidth().background(Studio.Panel).horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 4.dp),
        Arrangement.spacedBy(4.dp), Alignment.CenterVertically,
    ) {
        Box {
            TextToggle(flex?.let { if (it.mode == FlexMode.Pitch) "Flex Pitch ▾" else "Flex: ${it.mode.label} ▾" } ?: "Flex: Off ▾", "Flex mode", flex != null, { modes = true }, height = 36.dp, padding = 12.dp)
            DropdownMenu(modes, { modes = false }) {
                val use = { m: FlexMode? -> modes = false; clear(); vm.edit("flex${region.id}") { it.setFlex(region.id, m) } }
                DropdownMenuItem({ Text("Off") }, { use(null) })
                FlexMode.entries.forEach { m ->
                    DropdownMenuItem({ Column { Text(m.label); Text(m.about, color = Studio.Dim, style = MaterialTheme.typography.labelMedium) } }, { use(m) })
                }
            }
        }
        Choice("Snap ${vm.snap.label}", "Snap ${vm.snap.label}", Snap.entries.map { it.label to it }) { vm.snap = it }
        if (flex != null) {
            TextToggle("Quantize", "Quantize audio", false, { dialog = 1 }, height = 36.dp, padding = 12.dp)
            if (flex.mode == FlexMode.Pitch) TextToggle(if (selection.isEmpty()) "Tune" else "Tune ${selection.size}", "Tune notes", false, { dialog = 2 }, height = 36.dp, padding = 12.dp)
            if (marker != null && marker in 1 until flex.markers.lastIndex) StudioButton(R.drawable.ic_delete, "Delete Flex marker", {
                deselect(); vm.edit { p -> p.updateRegion(region.id) { r -> r.copy(clip = r.clip?.copy(flex = r.clip.flex?.unpin(marker))) } }
            }, size = 36.dp)
        }
        TextToggle("Level", "Draw the level over the recording", levelling, onLevels, height = 36.dp, padding = 12.dp)
        Box {
            TextToggle("Edit ▾", "Edit audio", false, { menu = true }, height = 36.dp)
            DropdownMenu(menu, { menu = false }) {
                val item = @Composable { text: String, on: Boolean, f: () -> Unit -> DropdownMenuItem({ Text(text) }, { menu = false; f() }, enabled = on) }
                if (flex != null) {
                    item("Reset timing", flex.markers.size > 2) { clear(); vm.edit { it.resetTiming(region.id) } }
                    if (flex.mode == FlexMode.Pitch) {
                        item("Reset pitch", flex.notes.any { it.edited }) { vm.edit { it.changePitch(region.id, selection.ifEmpty { flex.notes.indices.toSet() }) { n -> n.original } } }
                        item("Select all notes", flex.notes.isNotEmpty()) { choose(flex.notes.indices.toSet()) }
                        item("Create MIDI track from notes", flex.notes.isNotEmpty()) { vm.flexToMidi() }
                    }
                    HorizontalDivider()
                }
                if (region.clip.levels.isNotEmpty()) { item("Reset level", true) { vm.edit { it.setLevels(region.id, emptyList()) } }; HorizontalDivider() }
                RegionItems(vm) { menu = false }
            }
        }
        TextToggle("Input", "Show the input", false, { vm.showInput = true }, height = 36.dp, padding = 12.dp)
        Text(
            when {
                levelling -> "Tap to add a point, drag it, tap it again to remove it."
                flex == null -> "Turn Flex on to move and tune parts of this recording."
                heard == null -> "Listening…"
                working -> "Working…"
                flex.mode == FlexMode.Pitch -> "Drag a note up or down to tune it, or sideways to move it."
                else -> "Tap the wave to add a marker, then drag it."
            },
            Modifier.padding(horizontal = 8.dp), color = Studio.Dim, style = MaterialTheme.typography.labelMedium, maxLines = 1,
        )
    }
    if (dialog == 1) QuantizeAudioDialog(vm, region, heard) { dialog = 0; deselect() }
    if (dialog == 2) TuneDialog(vm, region, selection) { dialog = 0 }
}

@Composable
private fun QuantizeAudioDialog(vm: DawViewModel, region: Region, heard: Heard?, onClose: () -> Unit) {
    var strength by remember { mutableFloatStateOf(1f) }
    val flex = region.clip!!.flex!!
    val byNote = flex.mode == FlexMode.Pitch && flex.notes.isNotEmpty()
    var grid by remember { mutableStateOf(if (vm.snap == Snap.Off) Snap.Sixteenth else vm.snap) }
    AlertDialog(
        onClose, title = { Text("Quantize audio") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (byNote) "Moves the start of each note towards the grid." else "Moves each hit towards the grid. Markers you added are replaced.", color = Studio.Dim)
                Choice("Grid", grid.label, Snap.entries.filter { it != Snap.Off }.map { it.label to it }) { grid = it }
                Text("Strength ${(strength * 100).toInt()}%")
                Slider(strength, { strength = it }, valueRange = 0f..1f)
            }
        },
        confirmButton = {
            TextButton({ onClose(); vm.edit { it.quantizeAudio(region.id, if (byNote) flex.notes.map { n -> n.start } else heard!!.transients.toList(), grid.beats, strength.toDouble()) } }, enabled = byNote || heard != null) { Text("Apply") }
        },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}

@Composable
private fun TuneDialog(vm: DawViewModel, region: Region, selection: Set<Int>, onClose: () -> Unit) {
    val key = vm.project.key
    var scale by remember { mutableStateOf(when (key?.scale) { null -> TuneScale.Chromatic; Scale.Major -> TuneScale.Major; Scale.Minor -> TuneScale.Minor; else -> TuneScale.Chromatic }) }
    var root by remember { mutableIntStateOf(key?.root ?: 0) }
    var strength by remember { mutableFloatStateOf(1f) }
    AlertDialog(
        onClose, title = { Text(if (selection.isEmpty()) "Tune every note" else "Tune selected notes") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Moves each note to the nearest pitch in the key.", color = Studio.Dim)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (scale != TuneScale.Chromatic) Choice("Key", pitchName(root), (0..11).map { pitchName(it) to it }) { root = it }
                    Choice("Scale", scale.label, TuneScale.entries.map { it.label to it }) { scale = it }
                }
                Text("Strength ${(strength * 100).toInt()}%")
                Slider(strength, { strength = it }, valueRange = 0f..1f)
            }
        },
        confirmButton = { TextButton({ onClose(); vm.edit { it.tune(region.id, selection, scale, root, strength) } }) { Text("Apply") } },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}

private fun pitchName(root: Int) = noteName(60 + root).trimEnd { it.isDigit() || it == '-' }

/**
 * One finger drags or taps, two zoom and scroll. [begin] decides from the first movement what a drag does, [moved] gets
 * how far it has gone, [end] is called when it is let go, and [tapped] if it never moved.
 */
internal suspend fun PointerInputScope.flexGestures(
    view: TimeViewport, panY: (Float) -> Unit, begin: (Offset, Offset) -> FlexDrag, moved: (FlexDrag, Offset, Offset) -> Unit, end: (Boolean) -> Unit, tapped: (Offset) -> Unit,
) = awaitEachGesture {
    val down = awaitFirstDown()
    var mode = FlexDrag.Pending
    var done = false
    try {
        while (true) {
            val e = awaitPointerEvent()
            val pressed = e.changes.filter { it.pressed }
            if (pressed.isEmpty()) break
            if (pressed.size > 1 && mode != FlexDrag.View) { mode = FlexDrag.View; end(false) }
            if (mode == FlexDrag.Pending) {
                val d = pressed[0].position - down.position
                if (d.getDistance() < viewConfiguration.touchSlop) continue
                mode = begin(down.position, d)
            }
            if (mode == FlexDrag.View) {
                if (pressed.size > 1) view.zoom(e.calculateZoom(), e.calculateCentroid().x)
                val pan = e.calculatePan(); view.pan(pan.x); panY(pan.y)
            } else moved(mode, down.position, pressed[0].position - down.position)
            e.changes.forEach { it.consume() }
        }
        done = true
        if (mode == FlexDrag.Pending) tapped(down.position)
    } finally { end(done && mode != FlexDrag.Pending && mode != FlexDrag.View) }
}

/** The wave as it is heard, where hits begin, and the markers that hold it. */
@Composable
private fun TimingLane(
    vm: DawViewModel, track: Track, region: Region, shown: Region, view: TimeViewport, heard: Heard?, wave: FloatArray?, marker: Int?,
    onWidth: (Float) -> Unit, onMarker: (Int?) -> Unit, onDraft: (Region?) -> Unit, change: (Region) -> Unit,
) {
    val now by rememberUpdatedState(region); val hits by rememberUpdatedState(heard)
    val color = Studio.track(track)
    val tempo = vm.project.tempo
    Canvas(
        Modifier.fillMaxSize().clipToBounds().semantics { contentDescription = "Audio timing. Tap to add a marker, drag to move it." }.pointerInput(region.id) {
            var held = -1; var result: Region? = null
            fun near(x: Float): Int? = now.clip?.flex?.markers?.let { all ->
                // The first one is where the region begins.
                all.indices.filter { it > 0 && all[it].beat > 0 && all[it].beat < now.length + 1e-6 }.minByOrNull { abs(view.x(now.start + all[it].beat) - x) }?.takeIf { abs(view.x(now.start + all[it].beat) - x) < 18.dp.toPx() }
            }
            flexGestures(view, {}, { at, _ -> near(at.x)?.let { held = it; onMarker(it); FlexDrag.Marker } ?: FlexDrag.View }, { _, _, d ->
                val r = now
                r.clip?.flex?.markers?.getOrNull(held)?.let { m ->
                    result = r.moveMarker(held, snap(r.start + m.beat + d.x / view.pxPerBeat, vm.snap.beats) - r.start)
                    onDraft(result)
                }
            }, { keep -> if (keep) result?.let(change); result = null; onDraft(null) }) { at ->
                val r = now; val f = r.clip?.flex
                val old = near(at.x); val beat = view.beat(at.x) - r.start
                if (old != null) onMarker(old)
                else if (f != null && beat > 0 && beat < r.length) {
                    // On the hit under the finger, if there is one.
                    val s = hits?.transients?.minByOrNull { abs(f.beat(it) - beat) }?.takeIf { abs(f.beat(it) - beat) * view.pxPerBeat < 14.dp.toPx() } ?: f.source(beat)
                    val pinned = f.pin(s)
                    if (pinned !== f) change(r.copy(clip = r.clip.copy(flex = pinned)))
                    onMarker(pinned.markers.indices.minBy { abs(pinned.markers[it].at - s) }.takeIf { it > 0 })
                } else onMarker(null)
            }
        },
    ) {
        onWidth(size.width)
        drawRect(Studio.Lane)
        timeGrid(view, vm.project.bars, vm.snap.beats)
        val left = view.x(shown.start); val right = view.x(shown.end)
        if (right < 0 || left > size.width) return@Canvas
        drawRoundRect(lerp(color, Color.Black, 0.55f), Offset(left + 1f, 2f), Size(max(0f, right - left - 2f), size.height - 4f), CornerRadius(6.dp.toPx()))
        val clip = shown.clip ?: return@Canvas
        if (wave != null) wave(view, tempo, wave, Piece(0, shown.start, shown.end, clip), 4f, size.height - 4f, lerp(color, Color.White, if (clip.flex == null) 0.25f else 0.55f))
        val f = clip.flex ?: return@Canvas
        val tick = 9.dp.toPx()
        heard?.transients?.forEach { t ->
            val b = f.beat(t); val x = view.x(shown.start + b)
            if (b >= 0 && b < shown.length && x in 0f..size.width) { drawLine(Color.White.copy(alpha = 0.7f), Offset(x, 2f), Offset(x, tick), 1.5.dp.toPx()); drawLine(Color.White.copy(alpha = 0.7f), Offset(x, size.height - tick), Offset(x, size.height - 2f), 1.5.dp.toPx()) }
        }
        f.markers.forEachIndexed { i, m ->
            val x = view.x(shown.start + m.beat)
            if (m.beat < -1e-6 || m.beat > shown.length + 1e-6 || x !in -tick..size.width + tick) return@forEachIndexed
            val tint = if (i == marker) Color.White else Studio.Cycle
            drawLine(tint, Offset(x, 0f), Offset(x, size.height), 2.dp.toPx())
            if (i > 0) drawPath(Path().apply { moveTo(x - tick * 0.7f, 0f); lineTo(x + tick * 0.7f, 0f); lineTo(x, tick); close() }, tint)
        }
    }
}

@Composable
private fun PitchLabels(pitches: PitchViewport) {
    val m = rememberTextMeasurer(64)
    val style = MaterialTheme.typography.labelSmall
    Canvas(Modifier.width(PitchKeys).fillMaxHeight().clipToBounds().semantics { contentDescription = "Pitches" }.pointerInput(Unit) { detectVerticalDragGestures { c, dy -> c.consume(); pitches.pan(dy) } }) {
        drawRect(Color(0xFFE9E9EC))
        for (p in pitches.pitch(size.height)..pitches.pitch(0f)) {
            val y = pitches.y(p); val black = isBlackKey(p)
            if (black) drawRect(Color(0xFF1A1A1C), Offset(0f, y), Size(size.width, pitches.row))
            else drawLine(Color(0xFF9A9AA0), Offset(0f, y + pitches.row), Offset(size.width, y + pitches.row))
            label(m, noteName(p), Offset(5.dp.toPx(), y + (pitches.row - 14.dp.toPx()) / 2), size.width, style, if (black) Color(0xFFC8C8CC) else Color(0xFF333338))
        }
    }
}

@Composable
private fun PitchLane(
    vm: DawViewModel, track: Track, region: Region, shown: Region, view: TimeViewport, pitches: PitchViewport, onHeight: (Float) -> Unit, heard: Heard?, selection: Set<Int>,
    onSelect: (Set<Int>) -> Unit, onDraft: (Region?) -> Unit, change: (Region) -> Unit,
) {
    val now by rememberUpdatedState(region); val chosen by rememberUpdatedState(selection)
    val color = Studio.track(track)
    Canvas(
        Modifier.fillMaxSize().clipToBounds().onSizeChanged { pitches.height = it.height.toFloat(); onHeight(it.height.toFloat()) }.semantics { contentDescription = "Notes of the recording. Drag up or down to tune, sideways to move." }.pointerInput(region.id) {
            var held = -1; var result: Region? = null
            fun hit(at: Offset): Int? {
                val f = now.clip?.flex ?: return null
                val reach = max(pitches.row * 0.6f, 14.dp.toPx())
                return f.notes.indices.filter { i -> f.notes[i].let { at.x > view.x(now.start + f.beat(it.start)) - 6.dp.toPx() && at.x < view.x(now.start + f.beat(it.end)) + 6.dp.toPx() } }
                    .minByOrNull { abs(pitches.y(f.notes[it].to) - at.y) }?.takeIf { abs(pitches.y(f.notes[it].to) - at.y) < reach }
            }
            flexGestures(view, pitches::pan, { at, d ->
                val i = hit(at)
                if (i == null) FlexDrag.View else { held = i; if (i !in chosen) onSelect(setOf(i)); if (abs(d.y) > abs(d.x)) FlexDrag.Pitch else FlexDrag.Time }
            }, { mode, _, d ->
                val r = now; val f = r.clip?.flex
                val n = f?.notes?.getOrNull(held)
                if (n != null) {
                    val new = if (mode == FlexDrag.Pitch) {
                        // The one under the finger goes to a key, and the rest keep their distance from it.
                        val by = round(n.to - d.y / pitches.row) - n.to
                        val all = if (held in chosen) chosen else setOf(held)
                        f.copy(notes = f.notes.mapIndexed { i, x -> if (i in all) x.copy(to = (x.to + by).coerceIn(x.centre - 24, x.centre + 24)) else x })
                    } else {
                        val at = r.start + f.beat(n.start)
                        f.moveNote(held, snap(at + d.x / view.pxPerBeat, vm.snap.beats) - at)
                    }
                    result = r.copy(clip = r.clip.copy(flex = new)); onDraft(result)
                }
            }, { keep -> if (keep) result?.takeIf { it != now }?.let(change); result = null; onDraft(null) }) { at ->
                val i = hit(at)
                onSelect(if (i == null) emptySet() else if (i in chosen) chosen - i else chosen + i)
            }
        },
    ) {
        for (p in pitches.pitch(size.height)..pitches.pitch(0f)) {
            drawRect(if (isBlackKey(p)) Studio.LaneAlt else Studio.Lane, Offset(0f, pitches.y(p)), Size(size.width, pitches.row - 1f))
        }
        timeGrid(view, vm.project.bars, vm.snap.beats)
        val f = shown.clip?.flex ?: return@Canvas
        val left = max(0f, view.x(shown.start)); val right = min(size.width, view.x(shown.end))
        if (right <= left) return@Canvas
        val tall = pitches.row * 0.8f; val light = lerp(color, Color.White, 0.6f)
        clipRect(left, 0f, right, size.height) {
            f.notes.forEachIndexed { i, n ->
                val a = view.x(shown.start + f.beat(n.start)); val b = view.x(shown.start + f.beat(n.end))
                if (b < left || a > right) return@forEachIndexed
                val y = pitches.y(n.to); val on = i in selection
                if (abs(n.to - n.centre) > 0.05f) drawRoundRect(Color(0xFF9A9AA0), Offset(a, pitches.y(n.centre) - tall / 2), Size(b - a, tall), CornerRadius(4.dp.toPx()), style = Stroke(1.dp.toPx()))
                drawRoundRect(if (on) light else color.copy(alpha = 0.75f), Offset(a, y - tall / 2), Size(max(2f, b - a - 1f), tall), CornerRadius(4.dp.toPx()))
                if (heard != null) drawPath(curve(heard, n) { s, m -> Offset(view.x(shown.start + f.beat(s)), pitches.y(m)) }, if (on) Color.Black else Color.White, style = Stroke(1.5.dp.toPx()))
            }
        }
    }
}

/** The line a note's pitch takes after its edits. */
private fun curve(h: Heard, n: PitchNote, at: (Double, Float) -> Offset) = Path().apply {
    val from = floor(n.start / PitchHop).toInt() + 1; val to = floor(n.end / PitchHop).toInt()
    var pen = false
    for (k in from..to) {
        val m = h.midi(k)
        if (m == null) { pen = false; continue }
        val slow = if (n.vibrato == 1f && n.drift == 1f) m else (max(from, k - 9)..min(to, k + 9)).mapNotNull { h.midi(it) }.average().toFloat()
        val p = at(k * PitchHop, n.to + n.drift * (slow - n.centre) + n.vibrato * (m - slow))
        if (pen) lineTo(p.x, p.y) else moveTo(p.x, p.y)
        pen = true
    }
}

@Composable
private fun NoteControls(vm: DawViewModel, region: Region, flex: Flex, selection: Set<Int>) {
    val n = selection.minOrNull()?.let { flex.notes[it] }
    val set = { key: String, f: (PitchNote) -> PitchNote -> vm.edit("$key${region.id}$selection") { it.changePitch(region.id, selection, f) } }
    Row(
        Modifier.fillMaxWidth().height(100.dp).background(Studio.Panel).horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
    ) {
        if (n == null) { Text("Tap notes to select them.", Modifier.padding(horizontal = 8.dp), color = Studio.Dim); return@Row }
        val key = round(n.to); val fine = (n.to - key) * 100
        Knob("Fine pitch", fine, ParamRange(-50f, 50f, 0f), "${noteName(key.toInt())} %+.0f ct".format(fine), { c -> set("fine") { it.copy(to = round(it.to) + (c / 100).coerceIn(-0.49f, 0.49f)) } })
        Knob("Vibrato", n.vibrato, ParamRange(0f, 2f, 1f), "%.0f%%".format(n.vibrato * 100), { v -> set("vibrato") { it.copy(vibrato = v) } })
        Knob("Drift", n.drift, ParamRange(0f, 2f, 1f), "%.0f%%".format(n.drift * 100), { v -> set("drift") { it.copy(drift = v) } })
        val db = 20 * log10(max(0.01f, n.gain))
        Knob("Gain", db, ParamRange(-24f, 12f, 0f), "%+.1f dB".format(db), { v -> set("gain") { it.copy(gain = 10f.pow(v / 20)) } })
        Knob("Formant", n.formant, ParamRange(-12f, 12f, 0f), "%+.1f".format(n.formant), { v -> set("formant") { it.copy(formant = v) } })
        TextToggle("Original", "Back to how it was performed", false, { vm.edit { it.changePitch(region.id, selection) { x -> x.original } } }, height = 36.dp, padding = 12.dp)
    }
}
