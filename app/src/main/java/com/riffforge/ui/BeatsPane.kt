package com.riffforge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.riffforge.audio.ParamRange
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio
import kotlin.math.max
import kotlin.math.roundToInt

/** A beat, a fill and how they are played, before they go into the song. */
class BeatDesk {
    /** Null is the song's own, where the beat starts. */
    var meter by mutableStateOf<TimeSignature?>(null)
    /** Null shows every style. */
    var style by mutableStateOf<GrooveStyle?>(null)
    /** Null is the first for the meter. */
    var beat by mutableStateOf<DrumLoop?>(null)
    var fill by mutableStateOf<DrumLoop?>(null)
    /** Which fills are shown: null is those of the beat's style, 0 is all, and else those of this many quarter notes. */
    var length by mutableStateOf<Double?>(null)
    var bars by mutableIntStateOf(8)
    /** A fill at the end of this many bars. 0 is none. */
    var every by mutableIntStateOf(4)
    var crash by mutableStateOf(true)
    var keeper by mutableStateOf(Timekeeper.Own)
    var feel by mutableStateOf(GrooveFeel.Normal)
    var level by mutableFloatStateOf(1f)
    /** Null is what each beat has. */
    var human by mutableStateOf<Float?>(null)
    var bar by mutableStateOf<Int?>(null)
    /** Which other kits play along. */
    var also by mutableStateOf<Set<Long>>(emptySet())
    /** What is heard: a beat, a fill or all of it. */
    var playing by mutableStateOf<String?>(null)
}

private fun DrumLoop.mix(d: BeatDesk): DrumLoop = copy(pattern = (if (fill) pattern else pattern.on(d.keeper).copy(rate = pattern.rate * d.feel.rate)).louder(d.level).let { p -> p.copy(human = d.human ?: p.human) })

/** Choose a beat and a fill for the time signature, and put them on a drum track. */
@Composable
fun BeatsPane(vm: DawViewModel, track: Track, modifier: Modifier = Modifier) {
    val d = vm.drums
    val bars = vm.project.bars; val head = bars.bar(max(0.0, vm.live.beat)); val end = bars.bar(bars.up(vm.project.end))
    val bar = d.bar ?: head
    val here = bars.signature(bars.barStart(bar))
    val meter = d.meter ?: here
    val beats = beatsFor(meter); val fills = fillsFor(meter)
    val beat = d.beat?.takeIf { it.fits(meter) } ?: beats.first()
    val fill = d.fill?.takeIf { it.fits(meter) } ?: fills.filter { it.beats >= meter.barLength / 2 - 1e-6 }.let { l -> l.find { it.style == beat.style } ?: l.firstOrNull() } ?: fills.firstOrNull()
    val every = d.every.coerceAtMost(d.bars)
    val part = DrumRun(beat.mix(d), fill?.mix(d), d.bars, every, d.crash, meter)
    DisposableEffect(Unit) { onDispose { vm.hushed() } }

    val play = { what: String, p: DrumRun ->
        if (vm.live.playing) vm.message = "Stop the song to hear beats on their own." else { vm.hear(track, p.copy(beat = p.beat.copy(pattern = p.beat.pattern.on(track.instrument)), fill = p.fill?.let { it.copy(pattern = it.pattern.on(track.instrument)) }).hearing()); d.playing = what }
    }
    val hearBeat = { g: DrumLoop -> play("beat", part.copy(beat = g.mix(d), bars = 2, every = 0, crash = false)) }
    val hearFill = { g: DrumLoop -> play("fill", part.copy(fill = g.mix(d), bars = 2, every = 2, crash = false)) }

    Column(modifier.fillMaxSize().background(Studio.Window).verticalScroll(rememberScrollState()).padding(12.dp), Arrangement.spacedBy(16.dp)) {
        Group("1  Choose a beat") {
            Flow {
                Choice("Meter", if (d.meter == null) "$here, as the song" else "$meter", listOf<Pair<String, TimeSignature?>>("$here, as the song" to null) + TimeSignature.Presets.map { "$it" to it }) { d.meter = it }
                val styles = GrooveStyle.entries.filter { s -> beats.any { it.style == s } }
                TextToggle("All", "Every style", d.style !in styles, { d.style = null }, height = 36.dp, padding = 10.dp, active = Studio.Text)
                styles.forEach { s -> TextToggle(s.label, "Style ${s.label}", d.style == s, { d.style = s }, height = 36.dp, padding = 10.dp, active = Studio.Text) }
            }
            val shown = d.style?.let { s -> beats.filter { it.style == s }.ifEmpty { null } } ?: beats
            Library(vm, track, vm.kitBag.filter { !it.fill && it.fits(meter) }, shown, beat, "Beat", { d.beat = it; it?.let(hearBeat) }) {
                DrumLoop("New beat", d.style ?: GrooveStyle.Rock, StepPattern((meter.barLength * 4).roundToInt().coerceIn(1, MaxSteps), rows = track.blank()), meter)
            }
            Flow {
                Choice("Timekeeper", "Time on: ${d.keeper.label.lowercase()}", Timekeeper.entries.map { it.label to it }) { d.keeper = it; hearBeat(beat) }
                Choice("Feel", d.feel.label, GrooveFeel.entries.map { it.label to it }) { d.feel = it; hearBeat(beat) }
                Choice("Human feel", d.human?.let(::humanName) ?: "Its own feel", listOf<Pair<String, Float?>>("Its own" to null) + HumanFeels.map { humanName(it) to it }) { d.human = it }
            }
            Knob("Strength", d.level, ParamRange(0.4f, 1.4f, 1f), "${(d.level * 100).roundToInt()} %", { d.level = it }, color = Studio.track(track.slot))
        }
        if (fill != null) Group("2  Choose a fill") {
            val own = fills.filter { it.style == beat.style }.let { l -> if (l.size >= 3) l else (l + fills.filter { it.style == GrooveStyle.Rock }).distinct() }.ifEmpty { fills }
            val lengths = fills.map { it.beats }.distinct().sorted()
            val length = d.length?.takeIf { it == 0.0 || it in lengths }
            Flow {
                TextToggle("Suggested", "Suggested fills", length == null, { d.length = null }, height = 36.dp, padding = 10.dp, active = Studio.Text)
                TextToggle("All", "All fills", length == 0.0, { d.length = 0.0 }, height = 36.dp, padding = 10.dp, active = Studio.Text)
                lengths.forEach { l -> lengthName(l, meter).let { n -> TextToggle(n, "Fills of $n", length == l, { d.length = l }, height = 36.dp, padding = 10.dp, active = Studio.Text) } }
            }
            Library(vm, track, vm.kitBag.filter { it.fill && it.fits(meter) }, if (length == null) own else if (length == 0.0) fills else fills.filter { it.beats == length }, fill, "Fill", { d.fill = it; it?.let(hearFill) }) {
                DrumLoop("New fill", beat.style, StepPattern((meter.barLength * 4).roundToInt().coerceIn(1, MaxSteps), rows = track.blank()), meter, fill = true)
            }
            Flow {
                val choices = listOf(0, 1, 2, 4, 8, 16).filter { it < d.bars } + d.bars
                fun name(n: Int) = if (n == 0) "No fills" else if (n == d.bars) "Fill at the end" else if (n == 1) "Fill every bar" else "Fill every $n bars"
                Choice("How often to fill", name(every), choices.map { name(it) to it }) { d.every = it }
                TextToggle("Crash after fills", "Crash at the start and after fills", d.crash, { d.crash = !d.crash }, height = 36.dp, padding = 10.dp)
            }
        }
        Group("3  Put it in the song") {
            val kits = vm.project.tracks.filter { it.instrument.isKit && it.id != track.id }
            val on = d.also.filter { id -> kits.any { it.id == id } } + track.id
            Flow {
                Choice("Start", if (d.bar == null) "From the playhead, bar ${head + 1}" else "From bar ${bar + 1}", listOf<Pair<String, Int?>>("The playhead" to null, "Bar 1" to 0, "After the song, bar ${end + 1}" to end)) { d.bar = it }
                Choice("Length", if (d.bars == 1) "1 bar" else "${d.bars} bars", listOf(1, 2, 4, 8, 12, 16, 24, 32).map { (if (it == 1) "1 bar" else "$it bars") to it }) { n -> if (d.every >= d.bars || d.every > n) d.every = n; d.bars = n }
                kits.forEach { t -> TextToggle("Also ${t.name}", "Also on ${t.name}", t.id in d.also, { d.also = if (t.id in d.also) d.also - t.id else d.also + t.id }, height = 36.dp, padding = 10.dp, active = Studio.track(t.slot)) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button({ vm.putDrums(on, part, bar) }) { Text("Put in the song") }
                val playing = vm.hearing && d.playing == "all"
                TextToggle(if (playing) "Stop" else "Hear it all", if (playing) "Stop the beat" else "Hear the beat and fills", playing, { if (playing) vm.hushed() else play("all", part) }, height = 40.dp, padding = 12.dp, active = Studio.Play)
            }
            if (fill != null && fill.fits(here)) TextToggle("Only the fill, ending bar ${bar + 1}", "Put only the fill in the song", false, { vm.putFill(on, fill.mix(d), bar) }, height = 36.dp, padding = 10.dp)
            Text(
                "Replaces what ${track.name} has there. Each beat and fill becomes a pattern region, so its steps can be changed in the Editor." + if (meter != here) " The song changes to $meter from bar ${bar + 1}, and back after it if there is more to come." else "",
                style = MaterialTheme.typography.bodySmall, color = Studio.Dim,
            )
        }
    }
}

private fun lengthName(beats: Double, m: TimeSignature): String = if (m.denominator >= 8) "${(beats * 2).roundToInt()} eighths" else if (beats == 1.0) "1 beat" else "${beats.roundToInt()} beats"

private fun Track.blank() = newPattern().rows

/** Buttons for grooves, and the steps of the chosen one. [what] is Beat or Fill. */
@Composable
private fun Library(vm: DawViewModel, track: Track, mine: List<DrumLoop>, all: List<DrumLoop>, now: DrumLoop, what: String, choose: (DrumLoop?) -> Unit, blank: () -> DrumLoop) {
    var editing by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    val word = what.lowercase()
    val d = vm.drums
    Flow {
        mine.forEach { g -> TextToggle("★ ${g.name}", "$what ${g.name}, your own", g == now, { choose(g) }, height = 40.dp, padding = 12.dp, active = Studio.track(track.slot)) }
        all.forEach { g -> TextToggle(g.name, "$what ${g.name}", g == now, { choose(g) }, height = 40.dp, padding = 12.dp, active = Studio.track(track.slot)) }
        TextToggle("New $word", "New $word", false, { choose(blank()); editing = true }, height = 40.dp, padding = 12.dp)
    }
    val playing = vm.hearing && d.playing == word
    Flow {
        TextToggle(if (playing) "Stop" else "Hear it", if (playing) "Stop the $word" else "Hear the $word", playing, { if (playing) vm.hushed() else choose(now) }, height = 36.dp, padding = 10.dp, active = Studio.Play)
        TextToggle(if (editing) "Close the steps" else "Edit the steps…", "Edit the $word's steps", editing, { editing = !editing }, height = 36.dp, padding = 10.dp)
        if (now in mine) TextToggle("Forget ${now.name}", "Forget your $word ${now.name}", false, { vm.forgetGroove(now); choose(null) }, height = 36.dp, padding = 10.dp)
        else if (now !in (if (now.fill) Fills else Beats)) {
            Text("${now.name}, edited", Modifier.align(Alignment.CenterVertically), color = Studio.Dim)
            TextToggle("Save as your own…", "Save the $word as your own", false, { naming = true }, height = 36.dp, padding = 10.dp)
        }
    }
    if (editing) {
        val name = { p: Int -> track.drumName(p) ?: noteName(p) }
        val set = { f: (StepPattern) -> StepPattern -> now.copy(pattern = f(now.pattern)).let { if (now.fill) d.fill = it else d.beat = it } }
        StepGrid(vm, track.slot, now.name, now.pattern, name, { vm.preview(it, track) }, { -1 }, { _, f -> set(f) }, Modifier.fillMaxWidth().height((now.pattern.rows.size * 40 + 100).dp)) {
            Choice("Add a drum", "Add a drum", track.instrument.pieces.filter { k -> now.pattern.rows.none { it.pitch == k } }.map { name(it) to it }) { k -> set { it.copy(rows = (it.rows + StepRow(k)).sortedByDescending { r -> r.pitch }) } }
        }
    }
    if (naming) NameDialog("Save $word", if (now.name.startsWith("New ")) "" else "${now.name} 2", { naming = false }, "Save") { n -> now.copy(name = n).let { g -> vm.saveGroove(g); if (g.fill) d.fill = g else d.beat = g } }
}
