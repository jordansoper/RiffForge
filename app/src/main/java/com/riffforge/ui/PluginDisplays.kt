package com.riffforge.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.riffforge.audio.AudioController
import com.riffforge.audio.ParamRange
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio
import kotlin.math.*

// What plug-ins show of their work, besides knobs.

private val Screen = Color(0xFF101214)
private val Good = Color(0xFF35C759)

@Composable
private fun Watch(vm: DawViewModel, slot: Int, type: EffectType) = DisposableEffect(slot, type) { vm.live.watched = slot to type; onDispose { if (vm.live.watched == slot to type) vm.live.watched = null } }

/** How far the level is being turned down right now. */
@Composable
internal fun Reduction(vm: DawViewModel, slot: Int, type: EffectType) {
    Watch(vm, slot, type)
    val full = if (type == EffectType.Gate) 60 else 24
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Reduction", Modifier.widthIn(min = 64.dp), style = MaterialTheme.typography.labelMedium, color = Studio.Dim)
        Canvas(Modifier.weight(1f).height(12.dp).clip(RoundedCornerShape(6.dp)).background(Screen).semantics { contentDescription = "Gain reduction" }) {
            for (part in listOf(0.125f, 0.25f, 0.5f)) drawLine(Color(0x44FFFFFF), Offset(size.width * part, 0f), Offset(size.width * part, size.height))
            drawRect(type.color, size = Size(size.width * (vm.live.reduction / full).coerceIn(0f, 1f), size.height))
        }
        Text("%.1f dB".format(-vm.live.reduction).replace("-0.0", "0.0"), Modifier.width(60.dp), style = MaterialTheme.typography.labelMedium, color = Studio.Text)
    }
}

/** What comes out for what goes in, from -60 to 0 dB. Mirrors `squeeze` in cpp/core/Fx.cpp. */
@Composable
internal fun CompressorCurve(color: Color, value: (Int) -> Float) {
    val threshold = value(0); val slope = 1 / value(1) - 1; val knee = value(8)
    val gain = value(4) + if (value(12) > 0.5f) 0.5f * threshold * slope else 0f
    Canvas(Modifier.size(132.dp).clip(RoundedCornerShape(8.dp)).background(Screen).semantics { contentDescription = "Compression curve" }) {
        val at = { db: Float -> (db + 60) / 60 * size.width }
        for (db in listOf(-45f, -30f, -15f)) { drawLine(Color(0x22FFFFFF), Offset(at(db), 0f), Offset(at(db), size.height)); drawLine(Color(0x22FFFFFF), Offset(0f, size.height - at(db)), Offset(size.width, size.height - at(db))) }
        drawLine(Color(0x44FFFFFF), Offset(0f, size.height), Offset(size.width, 0f))
        val line = Path()
        for (i in 0..60) {
            val db = i - 60f; val over = db - threshold
            val turned = if (over > knee / 2) slope * over else if (over > -knee / 2) slope * (over + knee / 2).pow(2) / (2 * knee) else 0f
            val y = size.height - at(db + turned + gain)
            if (i == 0) line.moveTo(0f, y) else line.lineTo(at(db), y)
        }
        drawPath(line, color, style = Stroke(2.dp.toPx()))
    }
}

/** The note being played, and how far it is from being in tune. */
@Composable
internal fun TunerScreen(vm: DawViewModel, slot: Int, color: Color, a4: Float) {
    Watch(vm, slot, EffectType.Tuner)
    val hz = vm.live.readings[0]
    val pitch = if (hz > 0) 69 + 12 * log2(hz / a4) else null
    val note = pitch?.roundToInt()?.takeIf { it in 0..127 }; val cents = if (note != null) (pitch - note) * 100 else 0f
    val tuned = note != null && abs(cents) < 3
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Screen).padding(12.dp).semantics(mergeDescendants = true) { contentDescription = "Tuner" },
        Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally,
    ) {
        Text(note?.let(::noteName) ?: "–", style = MaterialTheme.typography.displayMedium, color = if (tuned) Good else Studio.Text)
        Canvas(Modifier.widthIn(max = 420.dp).fillMaxWidth().height(36.dp)) {
            val x = { c: Float -> size.width * (0.5f + c / 110) }
            for (c in -50..50 step 10) drawLine(Color(if (c == 0) 0xAAFFFFFF else 0x44FFFFFF), Offset(x(c.toFloat()), size.height * if (c == 0) 0f else 0.5f), Offset(x(c.toFloat()), size.height), 1.dp.toPx())
            if (note != null) drawLine(if (tuned) Good else color, Offset(x(cents), 0f), Offset(x(cents), size.height), 4.dp.toPx())
        }
        Text(
            if (note == null) "Play one note" else if (tuned) "In tune" else "%.0f cents %s".format(abs(cents), if (cents < 0) "flat" else "sharp"),
            style = MaterialTheme.typography.labelLarge, color = if (tuned) Good else Studio.Dim,
        )
        Text(if (note == null) " " else "%.1f Hz".format(hz), style = MaterialTheme.typography.labelMedium, color = Studio.Dim)
    }
}

/** The note heard, and the one it is pulled to. */
@Composable
internal fun CorrectionScreen(vm: DawViewModel, slot: Int, color: Color) {
    Watch(vm, slot, EffectType.PitchCorrect)
    val (heard, goal) = vm.live.readings
    val on = heard > 0 && goal > 0
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Screen).padding(12.dp).semantics(mergeDescendants = true) { contentDescription = "Pitch correction" },
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        Text(if (on) noteName(goal.roundToInt().coerceIn(0, 127)) else "–", Modifier.width(72.dp), style = MaterialTheme.typography.headlineMedium, color = Studio.Text)
        Canvas(Modifier.weight(1f).height(28.dp)) {
            val x = { semitones: Float -> size.width * (0.5f + semitones.coerceIn(-2f, 2f) / 4.2f) }
            for (s in -2..2) drawLine(Color(if (s == 0) 0xAAFFFFFF else 0x44FFFFFF), Offset(x(s.toFloat()), 0f), Offset(x(s.toFloat()), size.height), 1.dp.toPx())
            if (on) drawRect(color, Offset(min(x(0f), x(heard - goal)), size.height * 0.3f), Size(abs(x(heard - goal) - x(0f)).coerceAtLeast(3.dp.toPx()), size.height * 0.4f))
        }
        Text(if (on) "%+.0f ct".format((heard - goal) * 100) else "One note at a time", style = MaterialTheme.typography.labelMedium, color = Studio.Dim)
    }
}

@Composable
internal fun LoudnessScreen(vm: DawViewModel, slot: Int, color: Color, target: Float) {
    Watch(vm, slot, EffectType.Loudness)
    val r = vm.live.readings.let { if (it.all { v -> v == 0f }) List(4) { -100f } else it }
    val text = { v: Float -> if (v <= -70 || v == 0f) "–" else "%.1f".format(v) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Screen).padding(12.dp), Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
            listOf("Whole song" to r[2], "3 seconds" to r[1], "Moment" to r[0], "True peak" to r[3]).forEachIndexed { i, (name, v) ->
                Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}, horizontalAlignment = Alignment.CenterHorizontally) {
                    // A peak of 0 dB is a reading, and one worth a warning.
                    Text(if (i == 3) if (v <= -70) "–" else "%.1f".format(v) else text(v), style = MaterialTheme.typography.titleLarge, color = if (i == 3 && v > -1) Studio.Record else if (i == 0) color else Studio.Text, maxLines = 1)
                    Text(if (i == 3) "dBTP" else "LUFS", style = MaterialTheme.typography.labelSmall, color = Studio.Dim)
                    Text(name, style = MaterialTheme.typography.labelSmall, color = Studio.Dim, textAlign = TextAlign.Center)
                }
            }
        }
        Canvas(Modifier.fillMaxWidth().height(14.dp).clip(RoundedCornerShape(7.dp)).background(Color(0xFF1D2024)).semantics { contentDescription = "Loudness" }) {
            val x = { v: Float -> ((v + 40) / 40).coerceIn(0f, 1f) * size.width }
            drawRect(if (r[1] > target + 1) Studio.Cycle else color, size = Size(if (r[1] == 0f) 0f else x(r[1]), size.height))
            drawLine(Color.White, Offset(x(target), 0f), Offset(x(target), size.height), 2.dp.toPx())
        }
        val off = r[2] - target
        Text(
            if (r[2] <= -70 || r[2] == 0f) "Play the song from start to end to measure all of it." else if (abs(off) < 0.5f) "On target." else "%.1f LU %s than the target.".format(abs(off), if (off > 0) "louder" else "quieter"),
            style = MaterialTheme.typography.labelMedium, color = Studio.Dim,
        )
    }
}

/** Ten bands and a level, as faders. */
@Composable
internal fun BandFaders(type: EffectType, color: Color, shown: (Int) -> Float, onTouch: (Int, Boolean) -> Unit, onChange: (Int, Float) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Screen).padding(horizontal = 4.dp, vertical = 8.dp)) {
        type.params.forEachIndexed { p, spec -> BandFader(spec.name, spec::format, AudioController.range(type, p), if (p == type.params.lastIndex) Studio.Text else color, { shown(p) }, { onTouch(p, it) }, { onChange(p, it) }, Modifier.weight(1f)) }
    }
}

@Composable
private fun BandFader(name: String, format: (Float) -> String, range: ParamRange, color: Color, shown: () -> Float, onTouch: (Boolean) -> Unit, onChange: (Float) -> Unit, modifier: Modifier) {
    val now by rememberUpdatedState(shown); val touch by rememberUpdatedState(onTouch); val change by rememberUpdatedState(onChange)
    val put = { v: Float -> touch(true); change(v); touch(false) }
    Column(
        modifier.semantics(mergeDescendants = true) {
            contentDescription = "$name, ${format(now())}"; progressBarRangeInfo = ProgressBarRangeInfo(now(), range.min..range.max)
            setProgress { put(it.coerceIn(range.min, range.max)); true }
        }, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Canvas(
            Modifier.fillMaxWidth().height(170.dp).pointerInput(range) {
                var v = 0f
                detectVerticalDragGestures(onDragStart = { touch(true); v = now() }, onDragEnd = { touch(false) }, onDragCancel = { touch(false) }) { c, dy ->
                    c.consume(); v = (v - dy / (size.height - 16.dp.toPx()) * (range.max - range.min)).coerceIn(range.min, range.max)
                    change(if (abs(v) < 0.3f) 0f else v)
                }
            }.pointerInput(range) { detectTapGestures(onDoubleTap = { put(range.default) }) },
        ) {
            val pad = 8.dp.toPx(); val x = size.width / 2
            val y = { v: Float -> pad + (range.max - v) / (range.max - range.min) * (size.height - 2 * pad) }
            for (v in listOf(range.max, (range.max + range.min) / 2, range.min)) drawLine(Color(0x33FFFFFF), Offset(0f, y(v)), Offset(size.width, y(v)))
            drawLine(Color(0xFF2C2F34), Offset(x, pad), Offset(x, size.height - pad), 4.dp.toPx())
            drawLine(color, Offset(x, y((range.max + range.min) / 2)), Offset(x, y(now())), 4.dp.toPx())
            drawCircle(color, 7.dp.toPx(), Offset(x, y(now())))
        }
        Text(name, style = MaterialTheme.typography.labelSmall, color = Studio.Dim, maxLines = 1, softWrap = false)
        Text("%+.0f".format(now()).replace("-0", "0").replace("+0", "0"), style = MaterialTheme.typography.labelSmall, color = Studio.Text, maxLines = 1, softWrap = false)
    }
}

/** One thing to drag on the curve: [hz] is the parameter it moves sideways, [db] up and down. */
private class Handle(val name: String, val hz: Int, val db: Int? = null)
private val Handles = listOf(Handle("L", 8, 1), Handle("1", 2, 3), Handle("2", 4, 5), Handle("H", 9, 6), Handle("", 0), Handle("", 7))

/**
 * Combined response of the EQ over what the channel sounds like, with a handle for each band. Frequencies and widths mirror
 * FxRack::update in cpp/core/Fx.cpp. [onMove] is given each parameter to change.
 */
@Composable
internal fun EqCurve(vm: DawViewModel, slot: Int, color: Color, value: (Int) -> Float, onMove: (Map<Int, Float>) -> Unit) {
    val now by rememberUpdatedState(value); val move by rememberUpdatedState(onMove)
    DisposableEffect(slot) { vm.live.looking = slot; onDispose { if (vm.live.looking == slot) vm.live.looking = null } }
    Canvas(
        Modifier.fillMaxWidth().height(180.dp).clip(RoundedCornerShape(8.dp)).background(Screen)
            .semantics { contentDescription = "EQ curve. Drag a point to change its band." }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val at = { h: Handle -> Offset(x(now(h.hz).toDouble(), size.width.toFloat()), y(if (h.db != null) now(h.db).toDouble() else 0.0, size.height.toFloat())) }
                    val h = Handles.minBy { (at(it) - down.position).getDistance() }
                    // Elsewhere the page scrolls.
                    if ((at(h) - down.position).getDistance() > 28.dp.toPx()) return@awaitEachGesture
                    down.consume()
                    val from = at(h) - down.position
                    drag(down.id) { c ->
                        c.consume()
                        val p = c.position + from; val w = size.width; val ht = size.height
                        val hz = AudioController.range(EffectType.Eq, h.hz)
                        move(buildMap {
                            put(h.hz, (20 * 1000.0.pow((p.x / w).toDouble())).toFloat().coerceIn(hz.min, hz.max))
                            if (h.db != null) { val r = AudioController.range(EffectType.Eq, h.db); put(h.db, ((0.5f - p.y / ht) * 2 * Span).coerceIn(r.min, r.max).let { if (abs(it) < 0.4f) 0f else it }) }
                        })
                    }
                }
            },
    ) {
        val w = size.width; val h = size.height
        drawGrid()
        drawSpectrum(vm)

        val v = List(15, now)
        val line = Path(); val steps = 200
        for (i in 0..steps) {
            val hz = 20 * 1000.0.pow(i.toDouble() / steps)
            var db = v[14] + shelfDb(hz / v[8], v[1]) + bellDb(hz / v[2], v[3], v[10]) + bellDb(hz / v[4], v[5], v[11]) + shelfDb(v[9] / hz, v[6])
            if (v[0] > 20.5f) db += cutDb(v[0] / hz, v[12])
            if (v[7] < 19900) db += cutDb(hz / v[7], v[13])
            val at = Offset(w * i / steps, y(db, h).coerceIn(-10f, h + 10f))
            if (i == 0) line.moveTo(at.x, at.y) else line.lineTo(at.x, at.y)
        }
        drawPath(Path().apply { addPath(line); lineTo(w, y(0.0, h)); lineTo(0f, y(0.0, h)); close() }, color.copy(alpha = 0.22f))
        drawPath(line, color, style = Stroke(2.dp.toPx()))
        Handles.forEach { q ->
            val at = Offset(x(v[q.hz].toDouble(), w).coerceIn(5.dp.toPx(), w - 5.dp.toPx()), y(if (q.db != null) v[q.db].toDouble() else 0.0, h).coerceIn(5.dp.toPx(), h - 5.dp.toPx()))
            if (q.db != null) { drawCircle(Color.White, 7.dp.toPx(), at); drawCircle(color, 5.dp.toPx(), at) }
            else drawCircle(Color.White, 6.dp.toPx(), at, style = Stroke(2.dp.toPx()))
        }
    }
}

private fun DrawScope.drawGrid() {
    val w = size.width; val h = size.height
    listOf(50.0, 100.0, 200.0, 500.0, 1000.0, 2000.0, 5000.0, 10000.0).forEach { drawLine(Color(0x22FFFFFF), Offset(x(it, w), 0f), Offset(x(it, w), h)) }
    listOf(-12.0, 0.0, 12.0).forEach { drawLine(Color(if (it == 0.0) 0x55FFFFFF else 0x22FFFFFF), Offset(0f, y(it, h)), Offset(w, y(it, h))) }
}

/** What the channel sounds like now, tilted by 3 dB an octave, as music falls off towards the top. */
private fun DrawScope.drawSpectrum(vm: DawViewModel) {
    vm.live.spectrumTick
    val spectrum = vm.live.spectrum; val w = size.width; val h = size.height
    if (spectrum.none { it > -90 }) return
    val shape = Path().apply { moveTo(0f, h) }
    spectrum.forEachIndexed { i, db ->
        val part = (i + 0.5f) / spectrum.size
        shape.lineTo(part * w, h * (1 - ((db + 3 * (part - 0.566f) * 9.97f + 84) / 84).coerceIn(0f, 1f)))
    }
    shape.lineTo(w, h); shape.close()
    drawPath(shape, Color(0x33C8D4E0))
}

private fun DrawScope.drawCurve(color: Color, db: (Double) -> Double) {
    val line = Path(); val steps = 200
    for (i in 0..steps) {
        val at = Offset(size.width * i / steps, y(db(20 * 1000.0.pow(i.toDouble() / steps)), size.height).coerceIn(-10f, size.height + 10f))
        if (i == 0) line.moveTo(at.x, at.y) else line.lineTo(at.x, at.y)
    }
    drawPath(Path().apply { addPath(line); lineTo(size.width, y(0.0, size.height)); lineTo(0f, y(0.0, size.height)); close() }, color.copy(alpha = 0.22f))
    drawPath(line, color, style = Stroke(2.dp.toPx()))
}

/** Shows the spectrum of a channel for as long as it is on the screen. */
@Composable
private fun Look(vm: DawViewModel, slot: Int) = DisposableEffect(slot) { vm.live.looking = slot; onDispose { if (vm.live.looking == slot) vm.live.looking = null } }

private fun Modifier.screen(says: String) = fillMaxWidth().height(150.dp).clip(RoundedCornerShape(8.dp)).background(Screen).semantics { contentDescription = says }

/** How far each band may go. */
@Composable
internal fun DynamicCurve(vm: DawViewModel, slot: Int, color: Color, value: (Int) -> Float) {
    Look(vm, slot)
    Canvas(Modifier.screen("Dynamic EQ curve")) {
        drawGrid(); drawSpectrum(vm)
        val v = List(12, value)
        drawCurve(color) { hz -> (0..2).sumOf { bellDb(hz / v[4 * it], v[4 * it + 3], v[4 * it + 1]) } }
        for (b in 0..2) { val at = Offset(x(v[4 * b].toDouble(), size.width), y(v[4 * b + 3].toDouble(), size.height)); drawCircle(Color.White, 7.dp.toPx(), at); drawCircle(color, 5.dp.toPx(), at) }
    }
}

/** Listens to the sound as it is and to one it should be like, and works out the difference. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MatchPanel(vm: DawViewModel, track: Track, slot: EffectSlot) {
    val color = slot.type.color
    var mine by remember(track.id) { mutableStateOf<List<Double>?>(null) }
    var goal by remember(track.id) { mutableStateOf<List<Double>?>(null) }
    // What is being listened to: a channel, and whether it is the goal.
    var ear by remember(track.id) { mutableStateOf<Pair<Track, Boolean>?>(null) }
    var menu by remember { mutableStateOf(false) }
    val amount = slot.values[MatchBands] ?: 100f
    val db = List(MatchBands) { slot.values[it] ?: 0f }
    val to = ear?.first?.slot ?: track.slot
    Look(vm, to)
    DisposableEffect(track.id) { onDispose { vm.live.heard = null } }
    val start = { t: Track, isGoal: Boolean -> ear = t to isGoal; vm.live.heard = null; vm.live.looking = t.slot; vm.live.heard = SpectrumMean() }
    val stop = {
        val (t, isGoal) = ear!!; val got = vm.live.heard
        ear = null; vm.live.heard = null
        if (got != null && got.count > 0) {
            // It is heard after the plug-in, so what the plug-in does is taken off again.
            val on = t.id == track.id && !slot.bypassed; val now = db.map { it * amount / 100 }
            val mean = got.mean().mapIndexed { i, v -> if (on) v - matchCurve(SpectrumMean.hz(i), now) else v }
            if (isGoal) goal = mean else mine = mean
            val a = mine; val b = goal
            if (a != null && b != null) vm.setEffects(track.id) { l -> l.map { e -> if (e.type != EffectType.MatchEq) e else e.copy(values = e.values + matchGains(a, b).withIndex().associate { it.index to it.value }) } }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Canvas(Modifier.screen("Match EQ curve")) { drawGrid(); drawSpectrum(vm); drawCurve(color) { hz -> matchCurve(hz, db.map { it * amount / 100 }) } }
        val heard = if (ear != null) { vm.live.spectrumTick; vm.live.heard?.count ?: 0 } else 0
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val busy = ear
            if (busy != null) TextToggle("Stop listening", "Stop listening to ${busy.first.name}", true, stop, active = color, height = 36.dp)
            else {
                TextToggle(if (mine == null) "1. Hear this sound" else "1. This sound ✓", "Listen to this sound", mine != null, { start(track, false) }, active = color, height = 36.dp)
                Box {
                    TextToggle(if (goal == null) "2. Hear the one to match ▾" else "2. The one to match ✓ ▾", "Listen to the sound to match", goal != null, { menu = true }, active = color, height = 36.dp)
                    DropdownMenu(menu, { menu = false }) {
                        vm.project.channels.filter { it.id != track.id && it.instrument.hasAudio }.forEach { t -> DropdownMenuItem({ Text(t.name) }, { menu = false; start(t, true) }) }
                    }
                }
                if (db.any { it != 0f }) TextToggle("Clear", "Clear the match", false, { mine = null; goal = null; vm.setEffects(track.id) { l -> l.map { e -> if (e.type != EffectType.MatchEq) e else e.copy(values = e.values.filterKeys { it >= MatchBands }) } } }, height = 36.dp)
            }
        }
        Hint(when {
            ear != null && heard == 0 -> "Play ${ear!!.first.name} now."
            ear != null -> "Listening to ${ear!!.first.name}. Ten seconds or more tell enough."
            mine == null || goal == null -> "Put a song or recording you like on a track of its own. Then listen to both, in any order, while each plays."
            else -> "Matched. Amount says how far to go."
        })
    }
}

private const val Span = 24f  // dB from the middle to the edge
private fun x(hz: Double, width: Float) = (ln(hz / 20) / ln(1000.0) * width).toFloat()
private fun y(db: Double, height: Float) = (height / 2 - db / Span * height / 2).toFloat()

// Analogue prototypes of the engine's biquads, as gain in dB at a frequency ratio.
/** [slope]: 12, 24 or 48 dB an octave. */
private fun cutDb(ratio: Double, slope: Float) = -10 * log10(1 + ratio.pow(4 * (1 shl slope.roundToInt())))
private fun shelfDb(r: Double, db: Float): Double {  // low shelf; pass the inverse ratio for a high shelf
    val a = 10.0.pow(db / 40.0); val k = sqrt(2 * a) * r
    val num = (a - r * r).pow(2) + k * k; val den = (1 - a * r * r).pow(2) + k * k
    return 10 * log10(a * a * num / den)
}
