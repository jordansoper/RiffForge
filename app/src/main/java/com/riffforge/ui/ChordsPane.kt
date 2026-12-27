package com.riffforge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.riffforge.model.*
import com.riffforge.audio.ParamRange
import com.riffforge.storage.SavedProgression
import com.riffforge.ui.theme.Studio
import kotlinx.coroutines.delay
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/** Chords and how to play them, before they go into the song. */
class ChordDesk {
    var key by mutableIntStateOf(0)
    var scale by mutableStateOf(Scale.Major)
    var size by mutableStateOf(ChordSize.Triads)
    var steps by mutableStateOf(emptyList<ChordStep>())
    /** The step that is selected. New ones go after it. */
    var at by mutableStateOf<Int?>(null)
    /** Null until something is chosen: then what suits the track. */
    var motion by mutableStateOf<Motion?>(null)
    var times by mutableIntStateOf(1)
    /** Null is where the playhead is. */
    var bar by mutableStateOf<Int?>(null)
    /** Whether a chord is heard as the pattern plays it, rather than just struck. */
    var withPattern by mutableStateOf(false)

    /** Whether what is heard is the whole progression, over and over. */
    var playing by mutableStateOf(false)

    fun add(c: Chord) { val i = (at ?: steps.lastIndex) + 1; steps = steps.toMutableList().apply { add(i, ChordStep(c)) }; at = i }
    fun change(i: Int, f: (ChordStep) -> ChordStep) { steps = steps.mapIndexed { k, s -> if (k == i) f(s) else s } }
    fun remove(i: Int) { steps = steps.filterIndexed { k, _ -> k != i }; at = null }
    fun move(i: Int, by: Int) { val to = i + by; if (to in steps.indices) { steps = steps.toMutableList().apply { add(to, removeAt(i)) }; at = to } }
    fun load(all: List<ChordStep>) { steps = all; at = null }
}

/** Without what is only the same again. */
private fun List<ChordStep>.once(): List<ChordStep> = (1..size / 2).firstOrNull { n -> size % n == 0 && indices.all { this[it] == this[it % n] } }?.let(::take) ?: this

private val Struck = ChordPattern("", PatternGroup.Held, StepPattern(4, 0.25, rows = listOf(StepRow(WholeRow, mapOf(0 to Step(0.8f, 4f))))))
private val Lengths = listOf("¼ bar" to 0.25, "½ bar" to 0.5, "¾ bar" to 0.75, "1 bar" to 1.0, "1½ bars" to 1.5, "2 bars" to 2.0, "3 bars" to 3.0, "4 bars" to 4.0)
private fun lengthName(bars: Double) = Lengths.find { kotlin.math.abs(it.second - bars) < 1e-6 }?.first ?: "%.2f bars".format(bars)

/** Choose chords, choose how they are played, and put them on the selected instrument. */
@Composable
fun ChordsPane(vm: DawViewModel, modifier: Modifier = Modifier) {
    val desk = vm.desk
    val players = vm.project.tracks.filter { it.instrument.playsChords }
    val target = vm.track?.takeIf { it.instrument.playsChords }
    val hearer = target ?: players.firstOrNull()
    val motion = desk.motion ?: hearer?.newMotion() ?: Motion()
    var picking by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(desk) {
        if (desk.steps.isEmpty()) vm.project.chords.lastOrNull()?.let { last -> desk.load(vm.project.chordSteps(0, (vm.project.bars.bar(last.beat) + 1).coerceAtMost(64)).once()) }
    }
    DisposableEffect(Unit) { onDispose { vm.hushed(); desk.playing = false } }
    val looping = vm.hearing && desk.playing
    val playAll = { carryOn: Boolean -> if (hearer != null) { vm.hear(hearer, vm.project.hearing(hearer, desk.steps, motion), vm.project.timeSignature.barLength * desk.steps.bars, carryOn); desk.playing = desk.steps.isNotEmpty() } }
    // Whatever is changed while the progression plays is heard at once, from the same place.
    LaunchedEffect(desk.steps, motion, hearer, vm.project.bpm) { if (vm.hearing && desk.playing) { delay(60); if (vm.hearing && desk.playing) playAll(true) } }
    val hear = { c: Chord -> if (hearer == null) vm.message = "Add an instrument to hear chords." else { desk.playing = false; vm.hear(hearer, vm.project.hearing(hearer, listOf(ChordStep(c)), if (desk.withPattern) motion else motion.copy(pattern = Struck))) } }

    val bars = vm.project.bars; val head = bars.bar(max(0.0, vm.live.beat)); val end = bars.bar(bars.up(vm.project.end))
    Column(modifier.fillMaxSize().background(Studio.Window)) {
        PlayBar(
            vm, target?.name ?: "No instrument selected", target?.let { Studio.track(it) } ?: Studio.Dim, if (target == null) "Write to the chord track" else "Put in the song on ${target.name}",
            { if (desk.steps.isEmpty()) vm.message = "Add chords first." else vm.putChords(desk.steps, desk.bar ?: head, desk.times, setOfNotNull(target?.id), motion) }.takeIf { players.isNotEmpty() },
            looping, "Play the progression", { desk.playing = false },
        ) { if (hearer == null) vm.message = "Add an instrument to hear chords." else if (desk.steps.isEmpty()) vm.message = "Add chords first." else playAll(false) }
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(12.dp), Arrangement.spacedBy(16.dp)) {
        Group("1  Choose chords") {
            Flow {
                Choice("Key", "Key of ${PitchNames[desk.key]}", PitchNames.mapIndexed { i, n -> n to i }) { desk.key = it }
                Choice("Scale", desk.scale.label, Scale.entries.map { it.label to it }) { desk.scale = it }
                Choice("Chord size", desk.size.label, ChordSize.entries.map { it.label to it }) { desk.size = it }
                TextToggle("Any chord…", "Choose any chord or make one", false, { picking = true }, height = 36.dp, padding = 10.dp)
                TextToggle("Hear with pattern", "Hear chords as the pattern plays them", desk.withPattern, { desk.withPattern = !desk.withPattern }, height = 36.dp, padding = 10.dp)
            }
            Pads("In the scale. Tap to hear, + to add", desk.scale.chords(desk.key, desk.size), desk, looping, hear)
            Pads(if (desk.steps.isEmpty()) "Good to start with" else "Often comes next", suggestNext((desk.at ?: desk.steps.lastIndex).let { desk.steps.getOrNull(it) }?.chord, desk.key, desk.scale, desk.size), desk, looping, hear)
            var more by remember { mutableStateOf(false) }
            TextToggle(if (more) "Hide colours" else "More colours…", "Chords from outside the scale", more, { more = !more }, height = 36.dp, padding = 10.dp)
            if (more) Pads("From outside the scale", desk.scale.colours(desk.key), desk, looping, hear)
        }
        Group("2  Your progression") {
            Flow {
                ProgressionMenu(vm, desk)
                if (desk.steps.isNotEmpty()) TextToggle("Clear", "Clear the progression", false, { desk.load(emptyList()) }, height = 36.dp, padding = 10.dp)
            }
            if (desk.steps.isEmpty()) Text("Add chords with + above, or load a progression.", color = Studio.Dim)
            else Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), Arrangement.spacedBy(4.dp)) {
                desk.steps.forEachIndexed { i, s ->
                    val on = desk.at == i
                    Column(
                        Modifier.width((56 + 40 * s.bars.coerceAtMost(4.0)).dp).height(56.dp).clip(RoundedCornerShape(8.dp)).background(Studio.Click.copy(alpha = if (on) 0.8f else 0.4f))
                            .border(2.dp, if (on) Color.White else Color.Transparent, RoundedCornerShape(8.dp))
                            .clickable(role = Role.Button) { if (on) desk.at = null else { desk.at = i; if (!looping) hear(s.chord) } }
                            .semantics { contentDescription = "Chord ${i + 1}, ${s.chord.name}, ${lengthName(s.bars)}"; selected = on }.padding(horizontal = 8.dp),
                        Arrangement.Center,
                    ) {
                        Text(s.chord.name, style = MaterialTheme.typography.titleMedium, color = Studio.Text, maxLines = 1)
                        Text("${s.chord.numeral(desk.key)} · ${lengthName(s.bars)}", style = MaterialTheme.typography.labelSmall, color = Studio.Text, maxLines = 1)
                    }
                }
            }
            desk.at?.takeIf { it in desk.steps.indices }?.let { i ->
                Flow {
                    Choice("Chord length", lengthName(desk.steps[i].bars), Lengths) { n -> desk.change(i) { it.copy(bars = n) } }
                    TextToggle("Change…", "Change the chord", false, { editing = i }, height = 36.dp, padding = 10.dp)
                    TextToggle("◀", "Move the chord earlier", false, { desk.move(i, -1) }, height = 36.dp)
                    TextToggle("▶", "Move the chord later", false, { desk.move(i, 1) }, height = 36.dp)
                    TextToggle("Repeat", "Add the chord again", false, { desk.add(desk.steps[i].chord) }, height = 36.dp, padding = 10.dp)
                    TextToggle("Remove", "Remove the chord", false, { desk.remove(i) }, height = 36.dp, padding = 10.dp)
                }
            }
            Flow {
                Choice("Start", desk.bar?.let { "From bar ${it + 1}" } ?: "From the playhead, bar ${head + 1}", listOf<Pair<String, Int?>>("The playhead" to null, "Bar 1" to 0, "After the song, bar ${end + 1}" to end)) { desk.bar = it }
                Choice("Times", if (desk.times == 1) "Once" else "${desk.times} times", listOf(1, 2, 3, 4, 6, 8).map { (if (it == 1) "Once" else "$it times") to it }) { desk.times = it }
            }
            Text("Put in song writes the chord track there" + (target?.let { " and replaces what ${it.name} has in those bars." } ?: ". Select an instrument to have it played."), style = MaterialTheme.typography.bodySmall, color = Studio.Dim)
        }
        Group("3  Choose a pattern") {
            PatternPanel(vm, hearer, motion, desk.steps.getOrNull(desk.at ?: 0)?.chord ?: Chord(desk.key), { -1 }, {
                if (vm.live.playing) { vm.message = "The song is playing. Stop it to hear the pattern."; false } else !(vm.hearing && desk.playing)
            }) { _, f -> desk.motion = f(desk.motion ?: motion); desk.withPattern = true }
        }
        }
    }
    if (picking) PickDialog(vm, "Add a chord", Chord(desk.key), "Add", hear, { picking = false }) { desk.add(it) }
    editing?.let { i -> desk.steps.getOrNull(i)?.let { s -> PickDialog(vm, "Change the chord", s.chord, "Set", hear, { editing = null }) { c -> desk.change(i) { it.copy(chord = c) } } } }
}

/** Stays above a page: the track it is for, and playing what is on the page. Stop stops the song as well. Without [put] there is no track, and one can be added. */
@Composable
internal fun PlayBar(vm: DawViewModel, name: String, color: Color, putting: String, put: (() -> Unit)?, looping: Boolean, playing: String, stopped: () -> Unit, play: () -> Unit) =
    Row(Modifier.fillMaxWidth().background(Studio.Panel).padding(horizontal = 12.dp, vertical = 6.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        Text(name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (put == null) TextToggle("Add an instrument…", "Add an instrument", false, { vm.addingTrack = true }, height = 40.dp, padding = 12.dp)
        else TextToggle("Put in song", putting, false, put, height = 40.dp, padding = 12.dp)
        val on = looping || vm.live.playing
        TextToggle(if (on) "■  Stop" else "▶  Play", if (on) "Stop playback" else playing, on, {
            if (on) { vm.hushed(); stopped(); if (vm.live.playing) vm.togglePlay() } else play()
        }, Modifier.width(88.dp), height = 40.dp, active = Studio.Play)
    }

@Composable
internal fun Group(title: String, content: @Composable ColumnScope.() -> Unit) = Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
    Text(title, style = MaterialTheme.typography.titleMedium)
    content()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Flow(content: @Composable FlowRowScope.() -> Unit) = FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), content = content)

@Composable
private fun Pads(title: String, chords: List<Chord>, desk: ChordDesk, playing: Boolean, hear: (Chord) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Text(title, style = MaterialTheme.typography.labelMedium, color = Studio.Dim)
    Flow {
        chords.forEach { c ->
            Row(Modifier.width(108.dp).height(52.dp).clip(RoundedCornerShape(8.dp)).background(Studio.Raised)) {
                val first = rememberTip("Hear ${c.name}"); val second = rememberTip("Add ${c.name} to the progression")
                Column(Modifier.weight(1f).fillMaxHeight().tip(first).clickable(role = Role.Button) { hear(c) }.semantics { contentDescription = "Hear ${c.name}" }.padding(start = 10.dp), Arrangement.Center) {
                    TipBubble(first)
                    Text(c.name, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                    Text(c.numeral(desk.key), style = MaterialTheme.typography.labelSmall, color = Studio.Dim, maxLines = 1)
                }
                Box(Modifier.width(38.dp).fillMaxHeight().background(Studio.Click.copy(alpha = 0.35f)).tip(second).clickable(role = Role.Button) { desk.add(c); if (!playing) hear(c) }.semantics { contentDescription = "Add ${c.name}" }, Alignment.Center) { TipBubble(second); Text("+", style = MaterialTheme.typography.titleMedium) }
            }
        }
    }
}

@Composable
private fun ProgressionMenu(vm: DawViewModel, desk: ChordDesk) {
    var open by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    Box {
        TextToggle("Progressions ▾", "Progressions", false, { open = true }, height = 36.dp, padding = 10.dp)
        DropdownMenu(open, { open = false }) {
            val item = @Composable { text: String, f: () -> Unit -> DropdownMenuItem({ Text(text) }, { open = false; f() }) }
            if (desk.steps.isNotEmpty()) item("Save as your own…") { naming = true }
            if (vm.project.chords.isNotEmpty()) item("Take from the chord track") { desk.load(vm.project.chordSteps(0, (vm.project.bars.bar(vm.project.chords.last().beat) + 1).coerceAtMost(64)).once()) }
            vm.shelf.progressions.forEach { p -> item("★ ${p.name}") { desk.load(p.steps.map { it.copy(chord = it.chord.up(desk.key - p.key)) }) } }
            HorizontalDivider()
            Progressions.forEach { p -> item(p.name) { desk.load(p.steps(desk.key)) } }
            if (vm.shelf.progressions.isNotEmpty()) HorizontalDivider()
            vm.shelf.progressions.forEach { p -> item("Delete ${p.name}") { vm.forgetProgression(p) } }
        }
    }
    if (naming) NameDialog("Save progression", "", { naming = false }, "Save") { vm.saveProgression(SavedProgression(it, desk.key, desk.steps)) }
}

// --- Any chord -----------------------------------------------------------------------------------------

@Composable
private fun PickDialog(vm: DawViewModel, title: String, start: Chord, done: String, hear: (Chord) -> Unit, onClose: () -> Unit, onDone: (Chord) -> Unit) {
    var chord by remember { mutableStateOf(start) }
    AlertDialog(
        onClose, title = { Text("$title: ${chord.name}") },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { ChordPicker(vm, chord) { chord = it; hear(it) } } },
        confirmButton = { TextButton({ onClose(); onDone(chord) }) { Text(done) } },
        dismissButton = { TextButton({ hear(chord) }) { Text("Hear") }; TextButton(onClose) { Text("Cancel") } },
    )
}

/** Any root, type and bass note, and chords of the player's own. */
@Composable
fun ChordPicker(vm: DawViewModel, chord: Chord, onChange: (Chord) -> Unit) {
    var making by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Flow { PitchNames.forEachIndexed { i, n -> TextToggle(n, "Root $n", chord.root == i, { onChange(chord.copy(root = i)) }, height = 38.dp) } }
        HorizontalDivider(color = Studio.Line)
        Flow { ChordType.entries.forEach { t -> TextToggle(t.label, "Chord type ${t.label}", chord.shape == null && chord.type == t, { onChange(chord.copy(type = t, shape = null)) }, height = 38.dp) } }
        Text("Your own", style = MaterialTheme.typography.labelMedium, color = Studio.Dim)
        Flow {
            vm.shelf.shapes.forEach { s -> TextToggle(s.name, "Your chord ${s.name}", chord.shape == s, { onChange(chord.copy(shape = s)) }, height = 38.dp, active = Studio.Click) }
            TextToggle("Make your own…", "Make your own chord", false, { making = true }, height = 38.dp, padding = 10.dp)
            chord.shape?.takeIf { it in vm.shelf.shapes }?.let { s -> TextToggle("Forget ${s.name}", "Forget your chord ${s.name}", false, { vm.forgetShape(s) }, height = 38.dp, padding = 10.dp) }
        }
        Choice("Bass note", "Bass: ${chord.bass?.let { PitchNames[it] } ?: "root"}", listOf<Pair<String, Int?>>("Root" to null) + PitchNames.mapIndexed { i, n -> n to i }) { b -> onChange(chord.copy(bass = b)) }
    }
    if (making) ShapeDialog(vm, chord, { making = false }) { s -> vm.saveShape(s); onChange(chord.copy(shape = s)) }
}

private val Intervals = listOf("Root", "♭2", "2", "♭3", "3", "4", "♭5", "5", "♯5", "6", "♭7", "7", "Octave", "♭9", "9", "♯9", "10", "11", "♯11", "12", "♭13", "13", "♭14", "14")

@Composable
fun ShapeDialog(vm: DawViewModel, from: Chord, onClose: () -> Unit, onDone: (ChordShape) -> Unit) {
    var notes by remember { mutableStateOf(from.intervals.toSet()) }
    var name by remember { mutableStateOf(from.shape?.name.orEmpty()) }
    AlertDialog(
        onClose, modifier = Modifier.wideDialog(), properties = WideDialog, title = { Text("Make a chord") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Choose its notes, counted from the root. It can then be used on any root, in any project.", color = Studio.Dim)
                Flow {
                    Intervals.forEachIndexed { i, n ->
                        TextToggle("$n · ${PitchNames[(from.root + i) % 12]}", "Note $n", i in notes, { notes = if (i in notes) notes - i else notes + i; vm.track?.takeIf { it.instrument.playsChords }?.let { vm.preview(60 + from.root + i - if (from.root > 6) 12 else 0, it) } }, height = 38.dp, active = Studio.Click)
                    }
                }
                OutlinedTextField(name, { name = it.take(20) }, singleLine = true, label = { Text("Name") }, placeholder = { Text("such as sus♯4") })
            }
        },
        confirmButton = { TextButton({ onClose(); onDone(ChordShape(name.trim(), notes.sorted())) }, enabled = name.isNotBlank() && notes.size in 1..8) { Text("Save") } },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}

// --- Patterns ------------------------------------------------------------------------------------------

/** Which pattern plays the chords and how, and the steps of it to change. [may] says whether it can be heard on its own now. [set]'s key is as for [DawViewModel.edit]. */
@Composable
private fun PatternPanel(vm: DawViewModel, track: Track?, motion: Motion, chord: Chord, playing: () -> Int, may: () -> Boolean, set: (String?, (Motion) -> Motion) -> Unit) {
    val now = motion.pattern
    val mine = vm.shelf.patterns
    var group by remember { mutableStateOf<PatternGroup?>(if (mine.any { it.name == now.name && it.plays(now) }) null else now.group) }
    var editing by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    val color = track?.let { Studio.track(it) } ?: Studio.Accent
    // For as many bars as the pattern has.
    val hear = { m: Motion ->
        if (track != null && may()) { vm.desk.playing = false; vm.hear(track, vm.project.hearing(track, listOf(ChordStep(chord, ceil(m.pattern.grid.length * m.pattern.grid.rate / vm.project.timeSignature.barLength - 1e-6).coerceIn(1.0, 4.0))), m)) }
    }
    Flow {
        PatternGroup.entries.forEach { g -> TextToggle(g.label, "Patterns: ${g.label}", group == g, { group = g }, height = 36.dp, padding = 10.dp, active = Studio.Text) }
        TextToggle("Your own", "Patterns: your own", group == null, { group = null }, height = 36.dp, padding = 10.dp, active = Studio.Text)
    }
    Flow {
        val shown = if (group == null) mine else ChordPatterns.filter { it.group == group }
        shown.forEach { p -> TextToggle(p.name, "Pattern ${p.name}", p.name == now.name && p.plays(now), { set(null) { it.with(p) }; hear(motion.with(p)) }, height = 40.dp, padding = 12.dp, active = color) }
        if (group == null) TextToggle("New pattern", "New pattern", false, { set(null) { it.with(ChordPattern("New pattern", PatternGroup.Held, StepPattern()).whole) }; editing = true }, height = 40.dp, padding = 12.dp)
    }
    val known = (ChordPatterns + mine).any { it.name == now.name && it.plays(now) }
    Flow {
        TextToggle(if (editing) "Close the steps" else "Edit the steps…", "Edit the pattern's steps", editing, { editing = !editing }, height = 36.dp, padding = 10.dp)
        if (!known) { Text("${now.name}, edited", Modifier.align(Alignment.CenterVertically), color = Studio.Dim); TextToggle("Save as your own…", "Save the pattern as your own", false, { naming = true }, height = 36.dp, padding = 10.dp) }
        else mine.find { it.name == now.name && it.plays(now) }?.let { p -> TextToggle("Forget ${p.name}", "Forget your pattern ${p.name}", false, { vm.forgetPattern(p) }, height = 36.dp, padding = 10.dp) }
        TextToggle("Hear it", "Hear the pattern", false, { hear(motion) }, height = 36.dp, padding = 10.dp)
    }
    if (editing) StepGrid(
        vm, track?.let { Studio.track(it) } ?: Studio.track(0), now.name, now.whole.grid, ::chordRowName, { row -> hear(motion.copy(pattern = Struck.copy(grid = Struck.grid.copy(rows = listOf(StepRow(row, mapOf(0 to Step(0.8f, 4f)))))))) }, playing,
        { key, f -> set(key) { m -> m.copy(pattern = m.pattern.whole.let { it.copy(grid = f(it.grid)) }) } }, Modifier.fillMaxWidth().height(480.dp), fixed = true,
    )
    Flow {
        Choice("Voicing", "Voicing: ${motion.voicing.label}", Voicing.entries.filter { it != Voicing.Strings || track?.instrument?.isStringed == true }.map { "${it.label}. ${it.about}" to it }) { v -> set(null) { it.copy(voicing = v) }; hear(motion.copy(voicing = v)) }
        Choice("Octave", "Octave ${if (motion.octave > 0) "+" else ""}${motion.octave}", (2 downTo -2).map { (if (it > 0) "+$it" else "$it") to it }) { o -> set(null) { it.copy(octave = o) }; hear(motion.copy(octave = o)) }
        Choice("Strum", "Strum: ${motion.strumming.label}", Strumming.entries.map { it.label to it }) { s -> set(null) { it.copy(strumming = s) }; hear(motion.copy(strumming = s)) }
        Choice("Swing", "Swing ${(now.grid.swing * 100).roundToInt()}%", listOf(50, 54, 58, 62, 67, 72).map { "$it%" to it / 100.0 }) { s -> set(null) { m -> m.copy(pattern = m.pattern.copy(grid = m.pattern.grid.copy(swing = s))) }; hear(motion.copy(pattern = now.copy(grid = now.grid.copy(swing = s)))) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Knob("Strength", motion.level, ParamRange(0.2f, 1.4f, 1f), "${(motion.level * 100).roundToInt()} %", { v -> set("motion-level") { it.copy(level = v) } }, color = color)
        if (motion.strumming != Strumming.Together) Knob("Spread", motion.spread, ParamRange(0.005f, 0.12f, 0.03f), "${(motion.spread * 60000 / vm.project.tempo.bpm(max(0.0, vm.live.beat))).roundToInt()} ms", { v -> set("motion-spread") { it.copy(spread = v) } }, color = color)
    }
    if (naming) NameDialog("Save pattern", if (now.name == "New pattern") "" else "${now.name} 2", { naming = false }, "Save") { n -> now.copy(name = n).let { p -> vm.savePattern(p); set(null) { it.copy(pattern = p) }; group = null } }
}

/** A chord region: how the chord track is played there. */
@Composable
fun MotionEditor(vm: DawViewModel, track: Track, region: Region, motion: Motion, modifier: Modifier = Modifier) {
    DisposableEffect(Unit) { onDispose { vm.hushed() } }
    Column(modifier.fillMaxSize().background(Studio.Window).verticalScroll(rememberScrollState()).padding(12.dp), Arrangement.spacedBy(10.dp)) {
        Text("Chords: ${motion.pattern.name}", style = MaterialTheme.typography.titleMedium, maxLines = 1)
        Flow {
            NotesButton(vm)
            TextToggle("Choose chords", "Open the chords page", false, { vm.pane = Pane.Chords }, height = 40.dp, padding = 12.dp)
            ConvertMenu(vm, region)
        }
        val grid = motion.pattern.grid
        val playing = {
            val beat = vm.head.beat; val bars = vm.project.bars
            if (!vm.head.playing || beat < region.start || beat >= region.end) -1 else {
                // As Project.play counts: from the bar the region is in, starting again every so many bars.
                val beats = grid.length * grid.rate; var bar = bars.bar(region.start)
                while (true) { val next = bar + max(1, (beats / bars.barLength(bars.barStart(bar))).roundToInt()); if (bars.barStart(next) > beat) break; bar = next }
                (((beat - bars.barStart(bar)) % beats) / grid.rate).toInt()
            }
        }
        PatternPanel(vm, track, motion, vm.project.chordAt(region.start), playing, { !vm.live.playing }) { key, f -> vm.edit(key?.let { "$it${region.id}" }) { p -> p.updateRegion(region.id) { r -> r.copy(motion = r.motion?.let(f)) } } }
        Text(if (vm.project.chords.isEmpty()) "Playing on C until the chord track has chords." else "Follows the chord track.", style = MaterialTheme.typography.bodySmall, color = Studio.Dim)
    }
}
