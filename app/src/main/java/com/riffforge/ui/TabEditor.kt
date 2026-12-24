package com.riffforge.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.riffforge.audio.AudioController
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

private val LabelWidth = 44.dp
private val MarkHeight = 18.dp  // "PM" and friends, above the staff as in printed tab

/** Tablature over the same notes as the piano roll: tap a string, then type frets. */
@Composable
fun TabEditor(vm: DawViewModel, modifier: Modifier = Modifier) {
    val track = vm.track
    if (track == null) { EmptyHint("Add a track to start writing."); return }
    if (!track.instrument.hasNotes) { NoNotes(vm, track, modifier); return }
    if (!track.instrument.isStringed) { EmptyHint("Tab is for guitar and bass tracks. ${track.name} uses the piano roll."); return }
    val view = rememberEditorView(vm)
    var width by remember { mutableFloatStateOf(0f) }
    FollowPlayhead(view, vm.head) { width }
    ShowRegion(vm, view) { width }
    val strings = track.strings
    LaunchedEffect(strings.size) { if (vm.tabCursor.string !in strings.indices) vm.tabCursor = vm.tabCursor.copy(string = 0) }
    val placed = remember(vm.sheet, strings) { vm.sheet.associate { it.id to fingering(it.notes, strings) } }
    val lost = vm.sheet.sumOf { r -> r.notes.size - placed.getValue(r.id).size }

    Column(modifier.background(Studio.Window)) {
        EditorToolbar(vm, track) {
            TuningMenu(vm, track)
            if (track.instrument == Instrument.Guitar) TextToggle("Power chord", "Power chord", vm.powerChord, { vm.powerChord = !vm.powerChord }, height = 36.dp)
            if (lost > 0) Text(if (lost == 1) "1 note out of range" else "$lost notes out of range", style = MaterialTheme.typography.labelMedium, color = Studio.Record)
        }
        Row(Modifier.fillMaxWidth().weight(1f)) {
            StringNames(strings)
            Column(Modifier.weight(1f)) {
                EditorRuler(vm, view)
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    Staff(vm, track, view, strings, placed) { width = it }
                    Canvas(Modifier.fillMaxSize().clipToBounds()) { playhead(view, vm.head, vm.recording) }
                }
            }
        }
        FretPad(vm)
    }
}

/** Vertical layout of the staff, shared by drawing, labels and touch. */
private class Rows(height: Float, private val count: Int, density: Density) {
    private val marks = with(density) { MarkHeight.toPx() }
    val row = min((height - marks) / count, with(density) { 46.dp.toPx() })
    val top = marks + max(0f, (height - marks - row * count) / 2)
    fun y(string: Int) = top + (count - 1 - string + 0.5f) * row
    fun string(y: Float) = (count - 1 - ((y - top) / row).toInt()).coerceIn(0, count - 1)
}

@Composable
private fun StringNames(strings: List<Int>) {
    val m = rememberTextMeasurer(32)
    val style = MaterialTheme.typography.labelMedium
    Column(Modifier.width(LabelWidth).background(Studio.Panel)) {
        Spacer(Modifier.height(EditorRulerHeight))
        Canvas(Modifier.fillMaxWidth().weight(1f).semantics { contentDescription = "Strings: ${strings.reversed().joinToString { noteName(it) }}" }) {
            val rows = Rows(size.height, strings.size, this)
            strings.forEachIndexed { s, open -> label(m, noteName(open), Offset(0f, rows.y(s) - 8.dp.toPx()), size.width, style, Studio.Text, centered = true) }
        }
    }
}

private enum class TabDrag { Pending, Move, Resize, Marquee, Pan, Erase, Transform }

@Composable
private fun Staff(vm: DawViewModel, track: Track, view: TimeViewport, strings: List<Int>, placed: Map<Long, Map<Long, Fret>>, onWidth: (Float) -> Unit) {
    val m = rememberTextMeasurer(256)
    val fretStyle = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
    val markStyle = MaterialTheme.typography.labelSmall
    val color = Studio.track(track.slot)
    val at by rememberUpdatedState(placed)
    var draft by remember { mutableStateOf<Map<Long, Note>>(emptyMap()) }
    var marquee by remember { mutableStateOf<Rect?>(null) }
    val haptic = LocalHapticFeedback.current
    var held by remember { mutableStateOf<HeldNote?>(null) }
    HeldNoteMenu(vm, track, held) { held = null }

    Canvas(
        Modifier.fillMaxSize().clipToBounds().semantics { contentDescription = "Tab staff. Hold a note for its options." }.pointerInput(track.id, strings) {
            fun hit(p: Offset): Pair<Region, Note>? {
                val rows = Rows(size.height.toFloat(), strings.size, this)
                val s = rows.string(p.y)
                val head = 26.dp.toPx()
                return vm.sheet.flatMap { r -> r.notes.filter { it.start < r.length && at[r.id]?.get(it.id)?.string == s }.map { r to it } }
                    .filter { (r, n) -> val x = view.x(r.start + n.start); p.x >= x - 8.dp.toPx() && p.x < x + max(head, (n.length * view.pxPerBeat).toFloat()) }
                    .maxByOrNull { (r, n) -> r.start + n.start }
            }
            awaitEachGesture {
                val down = awaitFirstDown()
                val from = down.position
                val rows = Rows(size.height.toFloat(), strings.size, this)
                val target = hit(from)
                val before = vm.notes
                val grid = vm.snap.beats
                val eraseKey = "tabErase${down.uptimeMillis}"
                fun erase(p: Offset) { hit(p)?.let { (r, n) -> vm.selectRegion(r.id); vm.deleteNotes(setOf(n.id), eraseKey) } }
                val noteWidth = target?.let { (it.second.length * view.pxPerBeat).toFloat() } ?: 0f
                val nearEnd = target != null && noteWidth > 40.dp.toPx() && view.x(target.first.start + target.second.end) - from.x < 14.dp.toPx()
                var mode = TabDrag.Pending
                var sounding = false
                var time = down.uptimeMillis
                val slot = track.slot
                try {
                    if (vm.tool != Tool.Erase && target != null) {
                        val (r, n) = target
                        if (vm.regionId != r.id) vm.selectRegion(r.id)
                        if (n.id !in vm.notes) vm.notes = if (vm.tool == Tool.Select) vm.notes + n.id else setOf(n.id)
                        if (!vm.live.playing) { AudioController.noteOn(slot, n.pitch, n.velocity, n.articulation, n.liveTechnique()); sounding = true }
                    }
                    while (true) {
                        val e = if (mode != TabDrag.Pending || vm.tool == Tool.Erase) awaitPointerEvent() else withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis - (time - down.uptimeMillis)) { awaitPointerEvent() }
                        if (e == null) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            if (sounding) target?.let { AudioController.noteOff(slot, it.second.pitch) }; sounding = false
                            held = HeldNote(from, view.beat(from.x), target != null)
                            // The rest of the touch does nothing.
                            do { val rest = awaitPointerEvent(); rest.changes.forEach { it.consume() } } while (rest.changes.any { it.pressed })
                            return@awaitEachGesture
                        }
                        time = e.changes[0].uptimeMillis
                        val pressed = e.changes.filter { it.pressed }
                        if (pressed.isEmpty()) break
                        if (pressed.size > 1) { mode = TabDrag.Transform; draft = emptyMap(); marquee = null }
                        if (mode == TabDrag.Transform) {
                            if (pressed.size > 1) view.zoom(e.calculateZoom(), e.calculateCentroid().x)
                            view.pan(e.calculatePan().x)
                            e.changes.forEach { it.consume() }
                            continue
                        }
                        val c = pressed[0]
                        val d = c.position - from
                        c.consume()
                        if (mode == TabDrag.Pending) {
                            if (d.getDistance() < viewConfiguration.touchSlop) continue
                            mode = when {
                                vm.tool == Tool.Erase -> TabDrag.Erase
                                target != null -> if (nearEnd) TabDrag.Resize else TabDrag.Move
                                vm.tool == Tool.Select -> TabDrag.Marquee
                                else -> TabDrag.Pan
                            }
                        }
                        val beats = (d.x / view.pxPerBeat).toDouble()
                        when (mode) {
                            TabDrag.Pan -> view.pan(c.position.x - c.previousPosition.x)
                            TabDrag.Erase -> erase(c.position)
                            TabDrag.Move -> {
                                val (r, n) = target!!
                                val chosen = r.notes.filter { it.id in vm.notes }
                                val start = r.start + n.start
                                val shift = (if (grid > 0) snap(start + beats, grid) - start else beats)
                                    .coerceIn(-chosen.minOf { it.start }, max(0.0, r.length - MinNoteLength - chosen.maxOf { it.start }))
                                // Up and down changes the string, not the sound. Only one note at a time.
                                val string = rows.string(c.position.y).takeIf { chosen.size == 1 && n.pitch - strings[it] in 0..MaxFret }
                                draft = chosen.associate { it.id to it.copy(start = it.start + shift, string = string ?: at[r.id]?.get(it.id)?.string) }
                            }
                            TabDrag.Resize -> {
                                val (r, n) = target!!
                                val end = r.start + n.end
                                val by = if (grid > 0) snap(end + beats, grid) - end else beats
                                draft = r.notes.filter { it.id in vm.notes }.associate { it.id to it.copy(length = max(if (grid > 0) min(grid, it.length) else MinNoteLength, it.length + by)) }
                            }
                            TabDrag.Marquee -> {
                                val box = Rect(min(from.x, c.position.x), min(from.y, c.position.y), max(from.x, c.position.x), max(from.y, c.position.y))
                                marquee = box
                                val r = vm.region
                                vm.notes = before + r?.notes?.filter { n ->
                                    val s = at[r.id]?.get(n.id)?.string ?: return@filter false
                                    val x = view.x(r.start + n.start); val y = rows.y(s)
                                    box.overlaps(Rect(x, y - rows.row / 2, x + (n.length * view.pxPerBeat).toFloat(), y + rows.row / 2))
                                }?.map { it.id }.orEmpty()
                            }
                            else -> {}
                        }
                    }
                    val moved = draft
                    when {
                        moved.isNotEmpty() -> vm.changeNotes(ids = moved.keys) { moved[it.id] ?: it }
                        mode != TabDrag.Pending -> {}
                        vm.tool == Tool.Erase -> erase(from)
                        target != null -> {
                            val (r, n) = target
                            vm.tabCursor = TabCursor(at[r.id]?.get(n.id)?.string ?: 0, r.start + n.start)
                            if (vm.tool == Tool.Select && n.id in before) vm.notes = before - n.id
                        }
                        else -> {
                            vm.notes = emptySet()
                            vm.tabCursor = TabCursor(rows.string(from.y), max(0.0, snapDown(view.beat(from.x), vm.step)))
                        }
                    }
                } finally {
                    draft = emptyMap(); marquee = null
                    if (sounding) target?.let { AudioController.noteOff(slot, it.second.pitch) }
                }
            }
        },
    ) {
        onWidth(size.width)
        val rows = Rows(size.height, strings.size, this)
        drawRect(Studio.Lane)
        val regions = vm.sheet
        regions.forEach { r ->
            drawRect(color.copy(alpha = if (r.id == vm.regionId) 0.10f else 0.04f), Offset(view.x(r.start), 0f), Size((r.length * view.pxPerBeat).toFloat(), size.height))
        }
        timeGrid(view, vm.project.bars, vm.snap.beats)
        strings.indices.forEach { s ->
            val thick = 1f + 1.8f * (1f - s.toFloat() / strings.size).pow(1.3f)
            drawLine(Color(0xFF85858C), Offset(0f, rows.y(s)), Offset(size.width, rows.y(s)), thick.dp.toPx())
        }

        // Cursor
        vm.tabCursor.let { c ->
            if (c.string in strings.indices) {
                val x = view.x(c.beat); val w = max(24.dp.toPx(), (vm.step * view.pxPerBeat).toFloat())
                drawRoundRect(Studio.Accent.copy(alpha = 0.25f), Offset(x, rows.y(c.string) - rows.row / 2), Size(w, rows.row), CornerRadius(4.dp.toPx()))
                drawRoundRect(Studio.Accent, Offset(x, rows.y(c.string) - rows.row / 2), Size(w, rows.row), CornerRadius(4.dp.toPx()), style = Stroke(2.dp.toPx()))
            }
        }

        val head = min(rows.row * 0.82f, 26.dp.toPx())
        regions.forEach { r ->
            val dim = r.id != vm.regionId
            var markedUntil = -1f
            val lastFret = HashMap<Int, Int>()
            r.notes.sortedBy { it.start }.forEach { original ->
                if (original.start >= r.length) return@forEach
                val fret = placed[r.id]?.get(original.id) ?: return@forEach
                val before = lastFret.put(fret.string, fret.fret)
                val n = draft[original.id] ?: original
                val s = n.string?.takeIf { original.id in draft && it in strings.indices } ?: fret.string
                val x = view.x(r.start + n.start); val w = (n.length * view.pxPerBeat).toFloat()
                if (x > size.width || x + max(w, head) < 0) return@forEach
                val y = rows.y(s)
                val shown = n.pitch - strings[s]
                val text = when (n.articulation) { Articulation.Dead -> "X"; Articulation.Harmonic -> "<$shown>"
                    Articulation.Pinch -> "[$shown]"; Articulation.Tap -> "T$shown"; Articulation.Scrape -> "scr"
                    Articulation.Legato -> if (before != null && before > shown) "p$shown" else "h$shown"
                    Articulation.Slide -> if (before != null && before > shown) "\\$shown" else "/$shown"
                    else -> "$shown"
                }
                val box = Size(min(max(w - 2f, 14.dp.toPx()), if (text.length > 2) head * 1.5f else head), head)
                val fill = lerp(if (n.muted) Color(0xFF6B6B70) else color, Color.Black, if (n.articulation == Articulation.PalmMute) 0.45f else 0.15f).copy(alpha = if (dim) 0.5f else 1f)
                if (w > box.width) drawRoundRect(fill.copy(alpha = 0.45f), Offset(x, y - 4.dp.toPx()), Size(w - 2f, 8.dp.toPx()), CornerRadius(4.dp.toPx()))
                drawRoundRect(fill, Offset(x, y - head / 2), box, CornerRadius(5.dp.toPx()))
                if (n.id in vm.notes) drawRoundRect(Color.White, Offset(x, y - head / 2), box, CornerRadius(5.dp.toPx()), style = Stroke(2.dp.toPx()))
                label(m, text, Offset(x, y - 9.dp.toPx()), box.width, fretStyle, Color.White, centered = true)
                n.expression.marks.takeIf { it.isNotEmpty() }?.let { label(m, it, Offset(x + 1.dp.toPx(), y - head / 2 - 13.dp.toPx()), max(w, 60.dp.toPx()), markStyle, Studio.Text) }
                if (n.articulation == Articulation.PalmMute && x >= markedUntil) {
                    label(m, "PM", Offset(x, rows.top - MarkHeight.toPx() + 1.dp.toPx()), 24.dp.toPx(), markStyle, Studio.Dim)
                    markedUntil = x + 24.dp.toPx()
                }
            }
        }
        marquee?.let {
            drawRect(Color(0x223D9BFF), it.topLeft, it.size)
            drawRect(Studio.Accent, it.topLeft, it.size, style = Stroke(1.dp.toPx()))
        }
    }
}

/** Number keys for frets 0 to 24. Each writes at the cursor and steps forward by the snap length. */
@Composable
private fun FretPad(vm: DawViewModel) = BoxWithConstraints(Modifier.fillMaxWidth().background(Studio.Panel).padding(4.dp)) {
    val columns = if (maxWidth >= 560.dp) 14 else 9
    val keys = (0..MaxFret).map { f -> Triple("$f", "Fret $f") { vm.typeFret(f) } } +
        Triple("Del", "Delete note") { vm.tabDelete() } +
        Triple("Rest", "Rest") { vm.tabCursor = vm.tabCursor.copy(beat = vm.tabCursor.beat + vm.step) }
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        keys.chunked(columns).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                row.forEach { (text, description, action) -> TextToggle(text, description, false, action, Modifier.weight(1f), height = 36.dp, padding = 0.dp) }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
fun TuningMenu(vm: DawViewModel, track: Track) {
    var chosen by remember { mutableStateOf<Tuning?>(null) }
    TuningChoice(vm, track.instrument.isBass, track.currentTuning) { t ->
        if (t.strings == track.strings || track.material.all { it.notes.isEmpty() || it.generated }) vm.edit { it.retune(track.id, t, false) } else chosen = t
    }
    chosen?.let { t ->
        AlertDialog(
            { chosen = null }, title = { Text("Change to ${t.name}") },
            text = { Text("Keep the frets to move the part to the new tuning, or keep the notes and let the frets change.") },
            confirmButton = { TextButton({ chosen = null; vm.edit { it.retune(track.id, t, true) } }) { Text("Keep frets") } },
            dismissButton = { TextButton({ chosen = null; vm.edit { it.retune(track.id, t, false) } }) { Text("Keep notes") } },
        )
    }
}
