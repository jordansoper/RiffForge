package com.riffforge.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio
import kotlin.math.max
import kotlin.math.pow

@Composable
fun PlaySurface(vm: DawViewModel, modifier: Modifier = Modifier) {
    val track = vm.track
    if (track == null) { EmptyHint("Add a track to play it."); return }
    when {
        !track.instrument.hasNotes -> NoNotes(vm, track, modifier)
        track.instrument == Instrument.Sampler && track.sampleZones.isEmpty() -> SamplerHint(vm, track, modifier)
        track.instrument.isKit -> DrumPads(vm, track, modifier)
        track.instrument.isStringed -> {
            var keys by rememberSaveable { mutableStateOf(false) }
            val switch = @Composable { TextToggle(if (keys) "Fretboard" else "Keyboard", "Switch to ${if (keys) "fretboard" else "keyboard"}", false, { keys = !keys }, height = 36.dp) }
            if (keys) Keyboard(vm, track, modifier, switch) else Fretboard(vm, track, modifier, switch)
        }
        else -> Keyboard(vm, track, modifier) {}
    }
}

@Composable
private fun SamplerHint(vm: DawViewModel, track: Track, modifier: Modifier) {
    var open by remember { mutableStateOf(false) }
    Column(modifier.fillMaxSize(), Arrangement.spacedBy(12.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Text("A sampler plays your own sounds.")
        TextToggle("Add samples", "Add samples", false, { open = true }, height = 44.dp, padding = 14.dp)
    }
    if (open) AddSamplesDialog(vm, track) { open = false }
}

private data class Touch(val pitches: List<Int>, val lane: Int)

/**
 * Multi-touch note input. [locate] maps a position to what sounds there. Notes fire on touch-down
 * and retrigger as a finger slides. With [monoLanes], a lane (one string) sounds one note at a time,
 * and moving along it slides the note rather than picking it again.
 */
private fun Modifier.playable(
    vm: DawViewModel, track: Track, sounding: MutableMap<PointerId, Touch>, monoLanes: Boolean = false,
    velocity: (Offset, IntSize) -> Float, locate: (Offset, IntSize) -> Touch?,
) = pointerInput(track.id, track.instrument, locate) {
    val off = { id: PointerId -> sounding.remove(id)?.pitches?.forEach { p -> if (sounding.values.none { p in it.pitches }) vm.noteOff(track, p) }; Unit }
    awaitEachGesture {
        try {
            do {
                val e = awaitPointerEvent()
                e.changes.forEach { c ->
                    c.consume()
                    val now = if (c.pressed) locate(c.position, size) else null
                    val was = sounding[c.id]
                    if (now == was) return@forEach
                    off(c.id)
                    if (now != null) {
                        if (monoLanes) sounding.filterValues { it.lane == now.lane }.keys.toList().forEach(off)
                        val slid = monoLanes && was?.lane == now.lane && vm.articulation == Articulation.Open
                        // Only the fretted note's string is certain; the rest of a chord is fingered later.
                        now.pitches.forEachIndexed { i, p ->
                            vm.noteOn(track, p, velocity(c.position, size), if (slid) Articulation.Slide else vm.articulation, (now.lane + i).takeIf { monoLanes }, i == 0)
                        }
                        sounding[c.id] = now
                    }
                }
            } while (e.changes.any { it.pressed })
        } finally { sounding.keys.toList().forEach(off) }  // also covers leaving the screen mid-note
    }
}

@Composable
private fun SurfaceBar(content: @Composable RowScope.() -> Unit) = Row(
    Modifier.fillMaxWidth().background(Studio.Panel).horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 4.dp),
    horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically, content = content,
)

// --- Piano keyboard ----------------------------------------------------------------------------

private val WhiteSteps = intArrayOf(0, 2, 4, 5, 7, 9, 11)

@Composable
private fun Keyboard(vm: DawViewModel, track: Track, modifier: Modifier, extra: @Composable () -> Unit) {
    var octave by rememberSaveable(track.instrument) {
        mutableIntStateOf(track.instrument.let { if (it.isBass) 1 else if (it.isStringed) 2 else it.middle / 12 - 2 })
    }
    val m = rememberTextMeasurer(32)
    val style = MaterialTheme.typography.labelSmall
    val sounding = remember(track.id) { mutableStateMapOf<PointerId, Touch>() }
    Column(modifier.background(Studio.Window)) {
        SurfaceBar {
            extra()
            TextToggle("Oct −", "Octave down", false, { octave = max(0, octave - 1) }, height = 36.dp)
            Text("C$octave", Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.labelLarge)
            TextToggle("Oct +", "Octave up", false, { octave = minOf(7, octave + 1) }, height = 36.dp)
            ArpButton(vm, track)
            WheelButtons(vm, track)
            if (track.instrument.isStringed) ArticulationButtons(vm, track)
        }
        TechniqueBar(vm, track)
        BesideWheels(vm, track) { BoxWithConstraints(Modifier.fillMaxSize()) {
            // Keys stay wide enough for fingertips: more screen means more octaves, not fatter keys.
            val whites = (maxWidth / 46.dp).toInt().coerceIn(8, 29)
            val whitePitch = { i: Int -> (octave + 1) * 12 + (i / 7) * 12 + WhiteSteps[i % 7] }
            val locate = remember(octave, whites) {
                { at: Offset, size: IntSize ->
                    val w = size.width.toFloat() / whites
                    val i = (at.x / w).toInt().coerceIn(0, whites - 1)
                    var pitch = whitePitch(i)
                    if (at.y < size.height * 0.6f) {  // the upper part belongs to black keys where they exist
                        val f = at.x / w - i
                        if (f > 0.68f && i < whites - 1 && isBlackKey(pitch + 1)) pitch++
                        else if (f < 0.32f && i > 0 && isBlackKey(pitch - 1)) pitch--
                    }
                    if (at.y < 0 || at.y > size.height || pitch > 127) null else Touch(listOf(pitch), pitch)
                }
            }
            Canvas(
                Modifier.fillMaxSize().semantics { contentDescription = "Piano keyboard" }
                    .playable(vm, track, sounding, velocity = { p, s -> 0.45f + 0.55f * (p.y / s.height).coerceIn(0f, 1f) }, locate = locate),
            ) {
                val lit = Studio.track(track.slot)
                val down = sounding.values.flatMap { it.pitches }.toSet()
                val w = size.width / whites
                val r = CornerRadius(5.dp.toPx())
                for (i in 0 until whites) {
                    val p = whitePitch(i); val on = p in down
                    drawRoundRect(
                        if (on) Brush.verticalGradient(listOf(lit, lit)) else Brush.verticalGradient(listOf(Color(0xFFD9D9DD), Color(0xFFF7F7F9))),
                        Offset(i * w + 1f, -8f), Size(w - 2f, size.height + 4f), r,
                    )
                    if (p % 12 == 0) label(m, noteName(p), Offset(i * w, size.height - 22.dp.toPx()), w, style, Color(0xFF55555A), centered = true)
                }
                for (i in 0 until whites - 1) {
                    val p = whitePitch(i) + 1
                    if (!isBlackKey(p)) continue
                    val at = Offset((i + 0.68f) * w, -8f); val key = Size(w * 0.64f, size.height * 0.6f + 8f)
                    drawRoundRect(if (p in down) lit else Color(0xFF161618), at, key, r)
                    if (p !in down) drawRoundRect(Color(0xFF38383C), at + Offset(w * 0.08f, 0f), Size(key.width - w * 0.16f, key.height - 10.dp.toPx()), r)
                }
            }
        } }
    }
}

// --- Fretboard -------------------------------------------------------------------------------------

@Composable
private fun Fretboard(vm: DawViewModel, track: Track, modifier: Modifier, extra: @Composable () -> Unit) {
    val bass = track.instrument.isBass
    val chord = vm.powerChord && !bass
    val strings = track.strings
    val m = rememberTextMeasurer(64)
    val style = MaterialTheme.typography.labelSmall
    val sounding = remember(track.id) { mutableStateMapOf<PointerId, Touch>() }
    Column(modifier.background(Studio.Window)) {
        SurfaceBar {
            extra()
            TuningMenu(vm, track)
            ArticulationButtons(vm, track)
            ArpButton(vm, track)
            WheelButtons(vm, track)
            if (!bass) TextToggle("Power chord", "Power chord", chord, { vm.powerChord = !vm.powerChord }, height = 36.dp)
        }
        TechniqueBar(vm, track)
        BesideWheels(vm, track) { BoxWithConstraints(Modifier.fillMaxSize()) {
            val frets = (maxWidth / 54.dp).toInt().coerceIn(6, 17)  // includes the open-string column
            val locate = remember(strings, frets, chord) {
                { at: Offset, size: IntSize ->
                    if (at.y < 0 || at.y > size.height) null else {
                        val row = (at.y / size.height * strings.size).toInt().coerceIn(strings.indices)
                        val string = strings.size - 1 - row  // low string at the bottom, as in tab
                        val pitch = strings[string] + (at.x / size.width * frets).toInt().coerceIn(0, frets - 1)
                        Touch(if (chord) listOf(pitch, pitch + 7, pitch + 12) else listOf(pitch), string)
                    }
                }
            }
            Canvas(
                Modifier.fillMaxSize().clipToBounds().semantics { contentDescription = "Fretboard" }
                    .playable(vm, track, sounding, monoLanes = true, velocity = { _, _ -> 0.9f }, locate = locate),
            ) {
                val fw = size.width / frets; val sh = size.height / strings.size
                drawRect(Brush.verticalGradient(listOf(Color(0xFF3A2A20), Color(0xFF2A1D16))))
                drawRect(Color(0xFF1D1715), size = Size(fw, size.height))
                for (f in 1 until frets) {
                    drawLine(if (f == 1) Color(0xFFE8E2D0) else Color(0xFF9C9CA2), Offset(f * fw, 0f), Offset(f * fw, size.height), (if (f == 1) 5.dp else 2.dp).toPx())
                    val dots = when (f % 12) { 3, 5, 7, 9 -> 1; 0 -> 2; else -> 0 }
                    for (k in 1..dots) drawCircle(Color(0x40FFFFFF), 6.dp.toPx(), Offset((f + 0.5f) * fw, size.height * k / (dots + 1)))
                }
                val down = sounding.values.toList()
                strings.forEachIndexed { s, open ->
                    val y = (strings.size - 1 - s + 0.5f) * sh
                    drawLine(Color(0xFFC9C6BC), Offset(0f, y), Offset(size.width, y), (1f + 2.6f * (1f - s.toFloat() / strings.size).pow(1.3f)).dp.toPx())
                    for (f in 0 until frets) {
                        val on = down.any { it.lane == s && it.pitches[0] == open + f }
                        if (on) drawCircle(Studio.track(track.slot), 17.dp.toPx(), Offset((f + 0.5f) * fw, y))
                        if (on || f == 0) label(m, noteName(open + f), Offset(f * fw, y - (if (on) 6 else 18).dp.toPx()), fw, style, Color.White, centered = true)
                    }
                }
                for (f in 1 until frets) label(m, "$f", Offset(f * fw, size.height - 15.dp.toPx()), fw, style, Color(0x99FFFFFF), centered = true)
            }
        } }
    }
}

// --- Drum pads ---------------------------------------------------------------------------------------

private val KitPads = listOf(49, 57, 52, 51, 42, 46, 48, 45, 36, 38, 41, 37)
private val MachinePads = listOf(49, 51, 56, 37, 42, 46, 50, 45, 36, 38, 39, 41)

@Composable
private fun DrumPads(vm: DawViewModel, track: Track, modifier: Modifier) {
    val m = rememberTextMeasurer(32)
    val style = MaterialTheme.typography.labelLarge
    val sounding = remember(track.id) { mutableStateMapOf<PointerId, Touch>() }
    val pads = if (track.instrument == Instrument.DrumMachine) MachinePads else KitPads
    BoxWithConstraints(modifier.background(Studio.Window).padding(6.dp)) {
        val cols = if (maxWidth > maxHeight * 1.6f) 6 else if (maxWidth > maxHeight * 0.7f) 4 else 3
        val rows = pads.size / cols
        val locate = remember(cols, pads) {
            { at: Offset, size: IntSize ->
                if (at.x < 0 || at.y < 0 || at.x >= size.width || at.y >= size.height) null
                else ((at.y / size.height * rows).toInt() * cols + (at.x / size.width * cols).toInt()).let { Touch(listOf(pads[it.coerceIn(pads.indices)]), it) }
            }
        }
        Canvas(
            Modifier.fillMaxSize().semantics { contentDescription = "Drum pads" }.playable(vm, track, sounding, velocity = { p, s ->
                val f = p.y / (s.height.toFloat() / rows); 0.55f + 0.45f * (f - f.toInt())
            }, locate = locate),
        ) {
            val w = size.width / cols; val h = size.height / rows; val gap = 4.dp.toPx(); val r = CornerRadius(10.dp.toPx())
            pads.forEachIndexed { i, p ->
                val at = Offset(i % cols * w + gap, i / cols * h + gap); val box = Size(w - 2 * gap, h - 2 * gap)
                val on = sounding.values.any { it.lane == i }
                drawRoundRect(if (on) Studio.track(track.slot) else Studio.Raised, at, box, r)
                drawRoundRect(Studio.track(track.slot).copy(alpha = 0.6f), at, box, r, style = Stroke(1.5.dp.toPx()))
                label(m, DrumNames[p].orEmpty(), at + Offset(0f, box.height / 2 - 9.dp.toPx()), box.width, style, if (on) Color.Black else Studio.Text, centered = true)
            }
        }
    }
}
