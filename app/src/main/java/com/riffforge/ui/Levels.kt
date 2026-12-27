package com.riffforge.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.riffforge.audio.AudioController
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/** Where on the way from silence to the top a level is drawn. The usual ones get most of the room. */
private fun levelHeight(db: Float) = ((db.coerceIn(Silent, Loudest) - Silent) / (Loudest - Silent)).pow(2)
private fun levelOf(height: Float) = (sqrt(height.coerceIn(0f, 1f)) * (Loudest - Silent) + Silent).let { if (abs(it) < 0.8f) 0f else it }
private fun dbText(db: Float) = if (db <= Silent) "-∞ dB" else "%+.1f dB".format(db)

/** The line over a recording that makes it louder or softer. */
@Composable
internal fun LevelLane(vm: DawViewModel, region: Region, shown: Region, view: TimeViewport, onDraft: (Region?) -> Unit, change: (Region) -> Unit) {
    val now by rememberUpdatedState(region)
    val m = rememberTextMeasurer(32); val style = MaterialTheme.typography.labelSmall
    var grabbed by remember { mutableStateOf<LevelPoint?>(null) }
    Canvas(
        Modifier.fillMaxSize().clipToBounds().semantics { contentDescription = "Level of the recording. Tap to add a point, drag to move it, tap it to remove it." }.pointerInput(region.id) {
            val pad = 10.dp.toPx()
            fun y(db: Float) = pad + (1 - levelHeight(db)) * (size.height - 2 * pad)
            fun db(y: Float) = levelOf(1 - (y - pad) / (size.height - 2 * pad))
            fun hit(at: Offset): LevelPoint? {
                val p = now.piece() ?: return null
                fun far(l: LevelPoint) = (Offset(view.x(p.beat(vm.project.tempo, l.at)), y(l.db)) - at).getDistance()
                return p.clip.levels.minByOrNull(::far)?.takeIf { far(it) < 22.dp.toPx() }
            }
            fun Region.with(points: List<LevelPoint>) = copy(clip = clip!!.copy(levels = points))
            var held: LevelPoint? = null; var result: Region? = null
            flexGestures(view, {}, { at, _ -> held = hit(at); if (held != null) FlexDrag.Marker else FlexDrag.View }, { _, at, d ->
                val r = now; val p = r.piece(); val old = held
                if (p != null && old != null) {
                    val point = LevelPoint(p.source(vm.project.tempo, (view.beat(at.x + d.x)).coerceIn(r.start, r.end)).coerceAtLeast(0.0), db(at.y + d.y))
                    grabbed = point; result = r.with((p.clip.levels - old).withPoint(point)); onDraft(result)
                }
            }, { keep -> if (keep) result?.let(change); result = null; grabbed = null; onDraft(null) }) { at ->
                val r = now; val p = r.piece(); val old = hit(at); val beat = view.beat(at.x)
                if (p != null) {
                    if (old != null) change(r.with(p.clip.levels - old))
                    else if (beat >= r.start && beat <= r.end) change(r.with(p.clip.levels.withPoint(LevelPoint(p.source(vm.project.tempo, beat), db(at.y)))))
                }
            }
        },
    ) {
        val p = shown.piece() ?: return@Canvas; val tempo = vm.project.tempo; val points = p.clip.levels
        val pad = 10.dp.toPx()
        fun y(db: Float) = pad + (1 - levelHeight(db)) * (size.height - 2 * pad)
        val left = max(0f, view.x(shown.start)); val right = min(size.width, view.x(shown.end))
        if (right <= left) return@Canvas
        drawRect(Color(0x66161618), Offset(left, 0f), Size(right - left, size.height))
        drawLine(Color(0x55FFFFFF), Offset(left, y(0f)), Offset(right, y(0f)), 1f)
        label(m, "0 dB", Offset(left + 4.dp.toPx(), y(0f) - 15.dp.toPx()), 40.dp.toPx(), style, Studio.Dim)
        val line = Path(); val step = 4.dp.toPx(); val over = points.map { it to view.x(p.beat(tempo, it.at)) }.filter { it.second in left - 1..right + 1 }
        (generateSequence(left) { it + step }.takeWhile { it < right }.toList() + right + over.map { it.second }).sorted().forEachIndexed { i, x ->
            val v = y(points.dbAt(p.source(tempo, view.beat(x)))); if (i == 0) line.moveTo(x, v) else line.lineTo(x, v)
        }
        drawPath(line, Studio.Cycle, style = Stroke(2.dp.toPx()))
        over.forEach { (l, x) -> drawCircle(Color(0xFF161618), 7.dp.toPx(), Offset(x, y(l.db))); drawCircle(Color.White, 5.dp.toPx(), Offset(x, y(l.db))) }
        grabbed?.let { l ->
            val at = Offset((view.x(p.beat(tempo, l.at)) + 12.dp.toPx()).coerceAtMost(size.width - 64.dp.toPx()), (y(l.db) - 8.dp.toPx()).coerceIn(0f, size.height - 16.dp.toPx()))
            drawRect(Color(0xCC000000), at - Offset(4f, 0f), Size(64.dp.toPx(), 16.dp.toPx())); label(m, dbText(l.db), at, 60.dp.toPx(), style, Color.White)
        }
    }
}

// --- Cutting ----------------------------------------------------------------------------------------------

/** A recording from [from] to [to] seconds, with [parts] of it lit and lines at [cuts]. */
@Composable
private fun CutPreview(wave: FloatArray?, clip: AudioClip, from: Double, to: Double, parts: List<ClosedFloatingPointRange<Double>>?, cuts: List<Double>, below: Float?, color: Color) = Canvas(
    Modifier.fillMaxWidth().height(96.dp).background(Studio.Lane).clipToBounds().semantics { contentDescription = "What will be left" },
) {
    fun x(s: Double) = ((s - from) / max(1e-6, to - from) * size.width).toFloat()
    parts?.forEach { drawRect(color.copy(alpha = 0.35f), Offset(x(it.start), 0f), Size(max(1f, x(it.endInclusive) - x(it.start)), size.height)) }
    // In dB, or a quiet tail could not be told from silence.
    fun tall(level: Float) = ((20 * log10(max(1e-5f, level)) + 72) / 72).coerceIn(0.01f, 1f) * size.height / 2
    if (wave != null) {
        var px = 0f
        while (px < size.width) {
            val a = from + (to - from) * px / size.width; val b = from + (to - from) * (px + 2f) / size.width
            var peak = 0f; for (i in max(1, (a * 100).toInt() + 1)..min(wave.lastIndex, (b * 100).toInt() + 1)) peak = max(peak, wave[i])
            val h = tall(peak * clip.gainAt(a)); val lit = parts == null || parts.any { a in it }
            drawLine(if (lit) Color.White.copy(alpha = 0.85f) else Color(0xFF7A7A80), Offset(px, size.height / 2 - h), Offset(px, size.height / 2 + h), 1.6f)
            px += 2f
        }
    }
    cuts.forEach { drawLine(Studio.Cycle, Offset(x(it), 0f), Offset(x(it), size.height), 1.dp.toPx()) }
    below?.let { val h = tall(10f.pow(it / 20)); for (s in listOf(-1, 1)) drawLine(Studio.Record, Offset(0f, size.height / 2 + s * h), Offset(size.width, size.height / 2 + s * h), 1f) }
}

@Composable
private fun Amount(name: String, text: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) = Column {
    Text("$name: $text")
    Slider(value, onChange, Modifier.height(36.dp).semantics { contentDescription = name }, valueRange = range)
}
private fun timeText(s: Double) = if (s < 1) "${(s * 1000 + 0.5).toInt()} ms" else "%.1f s".format(s)

@Composable
fun StripDialog(vm: DawViewModel, onClose: () -> Unit) {
    var set by remember { mutableStateOf(Stripping()) }
    val waves by AudioController.waveforms.collectAsState(); val tempo = vm.project.tempo
    val all = vm.chosenRegions.filter { it.second.clip != null }
    val (track, first) = all.firstOrNull() ?: run { SideEffect(onClose); return }
    fun span(r: Region) = r.piece()!!.let { p -> p.source(tempo, r.start) to p.source(tempo, r.end) }
    val found = remember(set, waves, all) { all.associate { (_, r) -> r.id to waves[r.clip!!.file]?.let { w -> span(r).let { (a, b) -> set.keep(w, r.clip, a, b) } } } }
    val count = found.values.sumOf { it?.size ?: 0 }; val ready = found.values.all { it != null }
    Ask("Strip silence", "Strip", onClose, ready && count > 0 && found.values.all { it!!.size <= MostParts }, {
        vm.cutRecordings { r -> found[r.id]?.let { keepParts(r.id, it) } ?: this }
    }) {
        val (a, b) = span(first)
        CutPreview(waves[first.clip!!.file], first.clip, a, b, found[first.id].orEmpty(), emptyList(), set.below, Studio.track(track))
        Text(if (!ready) "The recording is still being loaded." else if (count == 0) "All of it is softer than this." else if (found.values.any { it!!.size > MostParts }) "That would be more than $MostParts regions." else if (count == 1) "One region is left." else "$count regions are left.", color = Studio.Dim)
        Amount("Silence is below", "%.0f dB".format(set.below), set.below, -72f..-6f) { set = set.copy(below = it) }
        Amount("For at least", timeText(set.quiet), sqrt(set.quiet / 3).toFloat(), 0.13f..1f) { set = set.copy(quiet = it.toDouble() * it * 3) }
        Amount("Keep before", timeText(set.before), sqrt(set.before / 0.5).toFloat(), 0f..1f) { set = set.copy(before = it.toDouble() * it * 0.5) }
        Amount("Keep after", timeText(set.after), sqrt(set.after).toFloat(), 0f..1f) { set = set.copy(after = it.toDouble() * it) }
    }
}

@Composable
fun HitsDialog(vm: DawViewModel, onClose: () -> Unit) {
    var range by remember { mutableFloatStateOf(24f) }
    var apart by remember { mutableDoubleStateOf(0.06) }
    val waves by AudioController.waveforms.collectAsState(); val tempo = vm.project.tempo
    val all = vm.chosenRegions.filter { it.second.clip != null }
    val (track, first) = all.firstOrNull() ?: run { SideEffect(onClose); return }
    val files = all.map { it.second.clip!!.file }.distinct()
    val heard by produceState<Map<String, Heard?>?>(null, files) { value = files.associateWith { AudioController.listen(it) } }
    fun span(r: Region) = r.piece()!!.let { p -> p.source(tempo, r.start) to p.source(tempo, r.end) }
    val found = remember(range, apart, heard, all) { heard?.let { h -> all.associate { (_, r) -> r.id to span(r).let { (a, b) -> h[r.clip!!.file]?.hits(a, b, range, apart).orEmpty() } } } }
    val count = found?.values?.sumOf { it.size } ?: 0; val many = found?.values?.any { it.size >= MostParts } == true
    Ask("Split at hits", "Split", onClose, count > 0 && !many, { vm.cutRecordings { r -> splitAt(r.id, found!![r.id].orEmpty()) } }) {
        val (a, b) = span(first)
        CutPreview(waves[first.clip!!.file], first.clip, a, b, null, found?.get(first.id).orEmpty(), null, Studio.track(track))
        Text(if (heard == null) "Listening…" else if (many) "That would be more than $MostParts regions." else if (count == 0) "No hits were found that begin after the start." else "${count + all.size} regions.", color = Studio.Dim)
        Amount("Leave out hits softer than the loudest by", "%.0f dB".format(range), range, 3f..60f) { range = it }
        Amount("At least apart", timeText(apart), sqrt(apart).toFloat(), 0.15f..1f) { apart = it.toDouble() * it }
    }
}
