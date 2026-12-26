package com.riffforge.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private val StepRowHeight = 40.dp
private val RowLabel = 92.dp

/** What touching a step does. Values are changed by dragging up and down on it. */
private enum class StepMode(val label: String) { OnOff("Steps"), Velocity("Velocity"), Length("Length"), Repeat("Repeat"), Chance("Chance") }

private fun Step.amount(m: StepMode) = when (m) { StepMode.Length -> min(1f, gate); StepMode.Repeat -> repeats / 8f; StepMode.Chance -> chance; else -> velocity }
private fun Step.text(m: StepMode) = when (m) {
    StepMode.OnOff -> ""; StepMode.Velocity -> "${(velocity * 127).roundToInt()}"; StepMode.Repeat -> "×$repeats"; StepMode.Chance -> "${(chance * 100).roundToInt()}%"
    StepMode.Length -> if (gate > 1f) "%.1f".format(gate) else "${(gate * 100).roundToInt()}%"
}
/** [by] is how far the finger went, 1 being the whole range. */
private fun Step.moved(m: StepMode, by: Float) = when (m) {
    StepMode.OnOff -> this
    StepMode.Velocity -> copy(velocity = (velocity + by).coerceIn(0.05f, 1f))
    StepMode.Chance -> copy(chance = (((chance + by) * 20).roundToInt() / 20f).coerceIn(0.05f, 1f))
    StepMode.Repeat -> copy(repeats = (repeats + by * 8).roundToInt().coerceIn(1, 8))
    // Up to a whole step finely, then in halves.
    StepMode.Length -> copy(gate = (gate + by * if (gate + by > 1f) 6 else 1).let { if (it > 1f) (it * 2).roundToInt() / 2f else it }.coerceIn(0.1f, MaxGate))
}

@Composable
fun StepEditor(vm: DawViewModel, track: Track, region: Region, pattern: StepPattern, modifier: Modifier = Modifier) {
    val set = { key: String?, f: (StepPattern) -> StepPattern -> vm.edit(key) { p -> p.updateRegion(region.id) { r -> r.copy(pattern = r.pattern?.let(f)) } } }
    val name = { pitch: Int -> if (track.instrument.isKit) track.drumName(pitch) ?: noteName(pitch) else noteName(pitch) }
    // The step being played, if the playhead is in this region.
    val playing = { val local = vm.head.beat - region.start; if (vm.head.playing && local >= 0 && local < region.length) (local / pattern.rate).toInt() % pattern.length else -1 }
    StepGrid(vm, track.slot, region.id, pattern, name, { vm.preview(it, track) }, playing, set, modifier.fillMaxSize()) {
        Choice("Add row", "Add row", (if (track.instrument.isKit) DrumNames.keys.sorted() else (24..96).toList().reversed()).filter { k -> pattern.rows.none { it.pitch == k } }.map { name(it) to it }) { k ->
            set(null) { it.copy(rows = (it.rows + StepRow(k)).sortedByDescending { r -> r.pitch }) }
        }
        if (track.instrument.isKit) {
            val meter = vm.project.bars.signature(region.start)
            val all = vm.kitBag.filter { it.fits(meter) }.let { mine -> mine.map { "★ ${it.name}" to it } + beatsFor(meter).map { "${it.style.label}: ${it.name}" to it } + fillsFor(meter).map { "Fill: ${it.name}" to it } }
            Choice("Choose a beat", "Beats", all) { g -> vm.edit { p -> p.updateRegion(region.id) { it.copy(pattern = g.pattern.on(track.instrument).copy(crash = pattern.crash), name = g.name) } } }
            TextToggle("Crash first", "Start with a crash", pattern.crash != null, { set(null) { it.copy(crash = if (it.crash == null) 49 else null) } }, height = 36.dp)
        }
        Choice("Human feel", humanName(pattern.human), HumanFeels.map { humanName(it) to it }) { h -> set(null) { it.copy(human = h) } }
        NotesButton(vm, 36.dp)
        TextToggle("To MIDI", "Convert to MIDI region", false, { vm.edit { it.toMidiRegion(region.id) } }, height = 36.dp)
    }
}

internal val HumanFeels = listOf(0f, 0.3f, 0.6f, 1f)
internal fun humanName(h: Float) = if (h <= 0f) "Exact" else if (h < 0.45f) "Tight" else if (h < 0.8f) "Loose" else "Very loose"

/** Rows of steps to tap and drag on. [set] changes the pattern; changes with the same key are undone together. [more] goes after the other settings. */
@Composable
fun StepGrid(
    vm: DawViewModel, slot: Int, id: Any, pattern: StepPattern, name: (Int) -> String, hear: (Int) -> Unit, playing: () -> Int,
    set: (String?, (StepPattern) -> StepPattern) -> Unit, modifier: Modifier = Modifier, fixed: Boolean = false, more: @Composable RowScope.() -> Unit = {},
) {
    var mode by remember { mutableStateOf(StepMode.OnOff) }
    var page by remember(id) { mutableIntStateOf(0) }
    Column(modifier.background(Studio.Window)) {
        Row(Modifier.fillMaxWidth().background(Studio.Panel).horizontalScroll(rememberScrollState()).padding(6.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            StepMode.entries.forEach { m -> TextToggle(m.label, "Edit ${m.label.lowercase()}", mode == m, { mode = m }, height = 36.dp) }
            Spacer(Modifier.width(6.dp))
            Choice("Pattern length", "${pattern.length} steps", listOf(4, 6, 8, 10, 12, 14, 16, 18, 20, 22, 24, 26, 28, 32, 48, 64, 96, 128).map { "$it steps" to it }) { n -> page = 0; set(null) { it.copy(length = n) } }
            Choice("Step rate", Snap.entries.find { abs(it.beats - pattern.rate) < 1e-6 }?.label ?: "Step", Snap.entries.filter { it != Snap.Off }.map { it.label to it.beats }) { r -> set(null) { it.copy(rate = r) } }
            Choice("Pattern swing", "Swing ${(pattern.swing * 100).roundToInt()}%", listOf(50, 54, 58, 62, 67, 72).map { "$it%" to it / 100.0 }) { s -> set(null) { it.copy(swing = s) } }
            more()
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            // Whole beats of steps that are wide enough to touch; the rest are on further pages.
            val fit = ((maxWidth - RowLabel) / 28.dp).toInt()
            val shown = min(pattern.length, listOf(64, 32, 24, 16, 12).firstOrNull { it <= fit } ?: 8)
            val pages = (pattern.length + shown - 1) / shown
            val first = page.coerceIn(0, pages - 1) * shown
            Column {
                if (pages > 1) Row(Modifier.fillMaxWidth().padding(start = RowLabel, top = 4.dp, bottom = 4.dp).horizontalScroll(rememberScrollState()), Arrangement.spacedBy(4.dp)) {
                    for (i in 0 until pages) TextToggle("${i * shown + 1}–${min(pattern.length, (i + 1) * shown)}", "Steps from ${i * shown + 1}", i * shown == first, { page = i }, height = 30.dp)
                }
                if (pattern.rows.isEmpty()) EmptyHint("Add a row to start.")
                Row(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())) {
                    Column(Modifier.width(RowLabel)) {
                        pattern.rows.forEach { row -> key(row.pitch) { RowHeader(hear, row, name(row.pitch), pattern.length, fixed) { f -> set(null) { p -> p.copy(rows = p.rows.mapNotNull { if (it.pitch == row.pitch) f(it) else it }) } } } }
                    }
                    Grid(vm, slot, pattern, first, shown, mode, set, hear, playing, Modifier.weight(1f).height(StepRowHeight * pattern.rows.size))
                }
            }
        }
    }
}

@Composable
private fun RowHeader(hear: (Int) -> Unit, row: StepRow, name: String, length: Int, fixed: Boolean, set: ((StepRow) -> StepRow?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.height(StepRowHeight).padding(bottom = 1.dp).background(Studio.Panel), verticalAlignment = Alignment.CenterVertically) {
        Text(
            name, Modifier.weight(1f).fillMaxHeight().clickable(onClickLabel = "Hear it") { hear(row.pitch) }.wrapContentHeight().padding(start = 8.dp),
            style = MaterialTheme.typography.labelMedium, color = if (row.muted) Studio.Dim else Studio.Text, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        Box {
            TextToggle("⋮", "$name row options", row.muted, { open = true }, height = 32.dp, active = Studio.Mute)
            DropdownMenu(open, { open = false }) {
                val item = @Composable { text: String, f: (StepRow) -> StepRow? -> DropdownMenuItem({ Text(text) }, { open = false; set(f) }) }
                item(if (row.muted) "Unmute" else "Mute") { it.copy(muted = !it.muted) }
                listOf(1 to "Fill every step", 2 to "Fill every 2nd step", 4 to "Fill every 4th step").forEach { (n, text) -> item(text) { r -> r.copy(steps = (0 until length step n).associateWith { r.steps[it] ?: Step() }) } }
                item("Shift left") { r -> r.copy(steps = r.steps.filterKeys { it < length }.mapKeys { (it.key + length - 1) % length }) }
                item("Shift right") { r -> r.copy(steps = r.steps.filterKeys { it < length }.mapKeys { (it.key + 1) % length }) }
                item("Clear") { it.copy(steps = emptyMap()) }
                if (!fixed) item("Remove row") { null }
            }
        }
    }
}

@Composable
private fun Grid(
    vm: DawViewModel, slot: Int, pattern: StepPattern, first: Int, shown: Int, mode: StepMode,
    set: (String?, (StepPattern) -> StepPattern) -> Unit, hear: (Int) -> Unit, playing: () -> Int, modifier: Modifier,
) {
    val m = rememberTextMeasurer(128)
    val style = MaterialTheme.typography.labelSmall
    val color = Studio.track(slot)
    val now by rememberUpdatedState(pattern); val change by rememberUpdatedState(set); val strike by rememberUpdatedState(hear)
    Canvas(
        modifier.clipToBounds().semantics { contentDescription = "Steps ${first + 1} to ${first + shown}" }.pointerInput(first, shown, mode) {
            awaitEachGesture {
                val down = awaitFirstDown()
                val step = size.width.toFloat() / shown
                val at = { p: Offset -> (first + (p.x / step).toInt().coerceIn(0, shown - 1)).coerceAtMost(now.length - 1) to (p.y / StepRowHeight.toPx()).toInt() }
                val (i, r) = at(down.position)
                val row = now.rows.getOrNull(r) ?: return@awaitEachGesture
                val old = row.steps[i]
                val key = "steps${System.nanoTime()}"  // one drag, one undo
                val put = { k: Int, s: Step? -> change(key) { p -> p.copy(rows = p.rows.map { if (it.pitch != row.pitch) it else it.copy(steps = if (s == null) it.steps - k else it.steps + (k to s)) }) } }
                var moved = false
                while (true) {
                    val c = awaitPointerEvent().changes.find { it.id == down.id } ?: break
                    if (!c.pressed) {
                        if (!moved && !c.isConsumed) { put(i, if (old == null) Step() else if (mode == StepMode.OnOff) null else old); if (old == null && !vm.live.playing) strike(row.pitch) }
                        break
                    }
                    val d = c.position - down.position
                    if (!moved) {
                        if (c.isConsumed) break  // the list is scrolling
                        if (d.getDistance() < viewConfiguration.touchSlop) continue
                        // Along the row paints or wipes. Up and down sets a value, or scrolls where there is none to set.
                        if (abs(d.y) > abs(d.x) && (mode == StepMode.OnOff || old == null)) break
                        moved = true
                    }
                    c.consume()
                    if (mode != StepMode.OnOff && old != null) put(i, old.moved(mode, -d.y / 160.dp.toPx()))
                    else { val k = at(c.position).first; for (x in min(i, k)..max(i, k)) if (old != null) put(x, null) else if (now.rows.find { it.pitch == row.pitch }?.steps?.containsKey(x) == false) put(x, Step()) }
                }
            }
        },
    ) {
        val w = size.width / shown; val h = StepRowHeight.toPx(); val gap = 1.5.dp.toPx(); val radius = CornerRadius(4.dp.toPx())
        val beat = (1 / pattern.rate).roundToInt().coerceAtLeast(1)
        val current = playing()
        pattern.rows.forEachIndexed { r, row ->
            for (x in 0 until min(shown, pattern.length - first)) {
                val i = first + x; val s = row.steps[i]
                val from = Offset(x * w + gap, r * h + gap); val box = Size(w - 2 * gap, h - 2 * gap - 1)
                drawRoundRect(if (i / beat % 2 == 0) Color(0xFF34343A) else Color(0xFF29292D), from, box, radius)
                if (s != null) {
                    val tint = if (row.muted) Color(0xFF6B6B70) else color
                    if (s.gate > 1f) drawRoundRect(tint.copy(alpha = 0.4f), from + Offset(0f, box.height * 0.3f), Size(w * s.gate - 2 * gap, box.height * 0.4f), radius)
                    drawRoundRect(tint.copy(alpha = 0.35f), from, box, radius)
                    val full = box.height * s.amount(mode)
                    drawRoundRect(tint.copy(alpha = 0.45f + 0.55f * s.chance), from + Offset(0f, box.height - full), Size(box.width, full), radius)
                    if (mode != StepMode.OnOff) label(m, s.text(mode), from + Offset(0f, box.height / 2 - 7.dp.toPx()), box.width, style, Color.White, centered = true)
                }
                if (i == current) drawRoundRect(Color(0x40FFFFFF), from, box, radius)
            }
        }
    }
}
