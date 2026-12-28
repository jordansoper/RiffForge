package com.riffforge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio
import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

enum class SkillGroup { Attack, Pitch, Slides, Strum }

/** Every playing technique, as the buttons show them. Those with an [articulation] are how a note is struck, one at a time; the rest is what happens to it besides. */
enum class Skill(val label: String, val group: SkillGroup, val articulation: Articulation? = null) {
    Open("Open", SkillGroup.Attack, Articulation.Open), PalmMute("Palm mute", SkillGroup.Attack, Articulation.PalmMute), Dead("Dead", SkillGroup.Attack, Articulation.Dead),
    Harmonic("Harmonic", SkillGroup.Attack, Articulation.Harmonic), Pinch("Pinch", SkillGroup.Attack, Articulation.Pinch), Scrape("Scrape", SkillGroup.Attack, Articulation.Scrape),
    Legato("Hammer/pull", SkillGroup.Attack, Articulation.Legato), Slide("Slide", SkillGroup.Attack, Articulation.Slide), Tap("Tap", SkillGroup.Attack, Articulation.Tap),
    Bend("Bend", SkillGroup.Pitch), Vibrato("Vibrato", SkillGroup.Pitch), Whammy("Whammy", SkillGroup.Pitch), Trill("Trill", SkillGroup.Pitch),
    SlideIn("Slide in", SkillGroup.Slides), SlideOut("Slide out", SkillGroup.Slides),
    Stroke("Stroke", SkillGroup.Strum), Tremolo("Tremolo", SkillGroup.Strum), Strum("Strum", SkillGroup.Strum), Rake("Rake", SkillGroup.Strum), LetRing("Let ring", SkillGroup.Strum),
}

/** The techniques that have a button of their own, by name and in the order they were chosen, in every project. */
@Serializable
data class FavouriteSkills(val names: List<String> = listOf(Skill.Open, Skill.PalmMute, Skill.Legato, Skill.Slide, Skill.Bend, Skill.Vibrato).map { it.name }) {
    val skills get() = names.mapNotNull { n -> Skill.entries.find { it.name == n } }.distinct()
    fun toggled(s: Skill) = FavouriteSkills(skills.let { if (s in it) it - s else it + s }.map { it.name })
}

/** What a technique can be set to. The first is the usual, plain one. */
private class SkillValues<T>(val now: T, val options: List<Pair<String, T>>, val with: Expression.(T) -> Expression) {
    val on get() = now != options[0].second
    val label get() = options.find { it.second == now }?.first.orEmpty()
}

/** Null for those that are only on or off. */
private fun Skill.values(e: Expression, fingers: Boolean): SkillValues<*>? = when (this) {
    Skill.Bend -> SkillValues(e.bend, com.riffforge.model.Bend.entries.map { it.label to it }) { copy(bend = it) }
    Skill.Vibrato -> SkillValues(e.vibrato, com.riffforge.model.Vibrato.entries.map { it.label to it }) { copy(vibrato = it) }
    Skill.Whammy -> SkillValues(e.whammy, com.riffforge.model.Whammy.entries.map { it.label to it }) { copy(whammy = it) }
    Skill.SlideIn -> SkillValues(e.slideIn, com.riffforge.model.SlideIn.entries.map { it.label to it }) { copy(slideIn = it) }
    Skill.SlideOut -> SkillValues(e.slideOut, com.riffforge.model.SlideOut.entries.map { it.label to it }) { copy(slideOut = it) }
    Skill.Stroke -> SkillValues(e.stroke, com.riffforge.model.Stroke.entries.map { it.label to it }) { copy(stroke = it) }
    Skill.Tremolo -> SkillValues(e.tremolo, listOf("None" to 0, "16ths" to 4, "Sextuplets" to 6, "32nds" to 8)) { copy(tremolo = it, trill = if (it > 0) 0 else trill) }
    Skill.Strum -> SkillValues(e.strum, listOf("Together" to 0, "Fast" to 8, "Medium" to 20, "Slow" to 45)) { copy(strum = it) }
    // Two fingers can be further apart than the menu goes, and only trill for as long as they are down.
    Skill.Trill -> SkillValues(
        e.trill, listOf("None" to 0) + (if (fingers) listOf("Two fingers" to HeldTrill) else emptyList()) + ((1..5) + e.trill).filter { it > 0 }.distinct().map { (if (it == 1) "1 fret" else "$it frets") to it },
    ) { copy(trill = it, tremolo = if (it != 0) 0 else tremolo) }
    else -> null
}

private val DawViewModel.shownExpression get() = shownNote?.expression ?: expression
private val DawViewModel.shownArticulation get() = shownNote?.articulation ?: articulation
private fun DawViewModel.uses(s: Skill): Boolean = when {
    s.articulation != null -> s.articulation == shownArticulation
    s == Skill.Rake -> shownExpression.rake
    s == Skill.LetRing -> shownExpression.letRing
    else -> s.values(shownExpression, true)!!.on
}

/** How notes are played: the favourites, then a menu for each kind of technique. Applies to the selection, or to whatever is entered next. */
@Composable
fun TechniqueButtons(vm: DawViewModel, track: Track) {
    val color = Studio.track(track)
    val favourites = vm.favourites.skills
    favourites.forEach { s -> key(s) { SkillButton(vm, s, color) } }
    if (favourites.isNotEmpty()) Box(Modifier.padding(horizontal = 3.dp).size(1.dp, 24.dp).background(Studio.Raised))
    SkillGroup.entries.forEach { g -> GroupMenu(vm, g, color) }
}

/** Back to a plain note. Belongs at the end, as it comes and goes. */
@Composable
fun ClearTechniques(vm: DawViewModel) {
    if (vm.shownArticulation != Articulation.Open || vm.shownExpression != Expression()) TextToggle("Clear", "Clear techniques", false, vm::clearTechniques, height = 36.dp)
}

@Composable
private fun SkillButton(vm: DawViewModel, s: Skill, color: Color) {
    val e = vm.shownExpression
    val values = s.values(e, vm.shownNote == null)
    if (values == null) { SkillToggle(vm, s, color); return }
    var open by remember { mutableStateOf(false) }
    Box {
        TextToggle(if (values.on) "${s.label}: ${values.label}" else s.label, "${s.label}: ${values.label}", values.on, { open = true }, active = color, height = 36.dp)
        DropdownMenu(open, { open = false }, containerColor = Studio.Panel) { SkillRows(vm, s, color) { open = false } }
    }
}

/** One that is on or off, or a way to strike the note. */
@Composable
private fun SkillToggle(vm: DawViewModel, s: Skill, color: Color, onDone: () -> Unit = {}) = TextToggle(s.label, s.articulation?.label ?: s.label, vm.uses(s), {
    when {
        s.articulation != null -> vm.chooseArticulation(s.articulation)
        s == Skill.Rake -> vm.shownExpression.rake.let { was -> vm.changeExpression { it.copy(rake = !was) } }
        else -> vm.shownExpression.letRing.let { was -> vm.changeExpression { it.copy(letRing = !was) } }
    }
    onDone()
}, active = color, height = 36.dp)

@Composable
private fun GroupMenu(vm: DawViewModel, group: SkillGroup, color: Color) {
    var open by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    val skills = Skill.entries.filter { it.group == group }
    // What a favourite already shows is not said twice.
    val unseen = skills.filter { it != Skill.Open && it !in vm.favourites.skills && vm.uses(it) }
    val name = group.name + when (unseen.size) { 0 -> ""; 1 -> ": ${unseen[0].label}"; else -> ": ${unseen.size} on" }
    Box {
        TextToggle("$name ▾", "$group techniques", unseen.isNotEmpty(), { choosing = false; open = true }, active = color, height = 36.dp)
        DropdownMenu(open, { open = false }, containerColor = Studio.Panel) {
            if (choosing) MenuRow("Favourites") {
                skills.forEach { s -> (s in vm.favourites.skills).let { on -> TextToggle((if (on) "★ " else "☆ ") + s.label, "Favourite: ${s.label}", on, { vm.toggleFavourite(s) }, active = Studio.Cycle, height = 36.dp) } }
            } else if (group == SkillGroup.Attack) {
                val (join, pick) = skills.partition { it.articulation!!.isSlur }
                MenuRow("Pick") { pick.forEach { SkillToggle(vm, it, color) { open = false } } }
                MenuRow("Connect") { join.forEach { SkillToggle(vm, it, color) { open = false } } }
                if (vm.shownArticulation == Articulation.PalmMute) {
                    Values("Mute", SkillValues(vm.shownExpression.muteDepth, listOf("Medium" to 0.5f, "Light" to 0.1f, "Tight" to 0.8f, "Choked" to 1f)) { copy(muteDepth = it) }, vm, color)
                }
            } else {
                val (rows, toggles) = skills.partition { it.values(vm.shownExpression, true) != null }
                rows.forEach { SkillRows(vm, it, color) }
                if (toggles.isNotEmpty()) MenuRow("") { toggles.forEach { SkillToggle(vm, it, color) } }
            }
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            MenuRow("") { TextToggle(if (choosing) "Done" else "Edit favourites", "Edit favourites", choosing, { choosing = !choosing }, active = Studio.Cycle, height = 36.dp) }
        }
    }
}

/** A named line of buttons in a menu, which wraps where there is no room. */
@Composable
internal fun MenuRow(name: String, content: @Composable () -> Unit) = Row(Modifier.padding(horizontal = 10.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
    if (name.isNotEmpty()) Text(name, Modifier.width(76.dp), color = Studio.Dim, style = MaterialTheme.typography.labelMedium, maxLines = 1)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) { content() }
}

@Composable
private fun <T> Values(name: String, values: SkillValues<T>, vm: DawViewModel, color: Color, onDone: () -> Unit = {}) = MenuRow(name) {
    values.options.forEachIndexed { i, (text, v) ->
        // The plain one is chosen too, but nothing is on.
        TextToggle(text, "$name: $text", v == values.now, { vm.changeExpression { values.with(it, v) }; onDone() }, active = if (i == 0) Studio.Dim else color, height = 36.dp)
    }
}

/** What a technique can be set to, and what else there is to set once it is on. */
@Composable
private fun SkillRows(vm: DawViewModel, s: Skill, color: Color, onDone: () -> Unit = {}) {
    val e = vm.shownExpression
    Values(s.label, s.values(e, vm.shownNote == null) ?: return, vm, color, onDone)
    if (s == Skill.Bend && vm.uses(s)) Values("By", SkillValues(e.bendBy, BendSizes.map { "${bendLabel(it)} step" to it }) { copy(bendBy = it) }, vm, color, onDone)
    if (s == Skill.Trill && vm.uses(s)) {
        var open by remember { mutableStateOf(false) }
        MenuRow("Speed") { TextToggle(speed(e.trillSpeed), "Trill speed", false, { open = true }, height = 36.dp) }
        if (open) TrillSpeedDialog(vm, e.trillSpeed, { open = false }) { v -> vm.changeExpression { it.copy(trillSpeed = v) } }
    }
}

// --- What is played on ---------------------------------------------------------------------------------------------

/** Whether the row of pages has room for what belongs to the whole instrument, which is then not on the bar below. */
internal val LocalToolsAbove = compositionLocalOf { false }

/** What is seldom changed about an instrument with strings: the surface, the tuning and the wheels. */
@Composable
internal fun SetupMenu(vm: DawViewModel, track: Track, name: String = track.name) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextToggle("$name ▾", "Instrument setup", open, { open = true }, Modifier.widthIn(max = 200.dp), height = 36.dp)
        DropdownMenu(open, { open = false }, containerColor = Studio.Panel) {
            MenuRow("Play on") {
                TextToggle("Fretboard", "Switch to fretboard", !vm.playKeys, { open = false; vm.playKeys = false }, height = 36.dp)
                TextToggle("Keyboard", "Switch to keyboard", vm.playKeys, { open = false; vm.playKeys = true }, height = 36.dp)
            }
            MenuRow("Tuning") { TuningMenu(vm, track) }
            MenuRow("Wheels") { WheelButtons(vm, track) }
        }
    }
}

/** What is switched while playing. */
@Composable
internal fun PlayModes(vm: DawViewModel, track: Track) {
    if (!track.instrument.isBass && !vm.playKeys) TextToggle("Power chord", "Power chord", vm.powerChord, { vm.powerChord = !vm.powerChord }, height = 36.dp)
    ArpButton(vm, track)
}

private fun speed(v: Float) = (if (v % 1f == 0f) "${v.toInt()}" else "%.1f".format(v)) + " a second"

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TrillSpeedDialog(vm: DawViewModel, now: Float, onClose: () -> Unit, onDone: (Float) -> Unit) {
    var v by remember { mutableFloatStateOf(now) }
    Ask("Trill speed", "Set", onClose, onDone = { onDone(v) }) {
        Text(speed(v).replace("a second", "notes a second"), style = MaterialTheme.typography.titleLarge)
        Slider(v, { v = (it * 2).roundToInt() / 2f }, Modifier.semantics { contentDescription = "Notes a second" }, valueRange = TrillSpeeds)
        Text("In time with ${vm.project.bpm} bpm", color = Studio.Dim, style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("1/8" to 2, "1/8 triplet" to 3, "1/16" to 4, "1/16 triplet" to 6, "1/32" to 8).forEach { (name, perBeat) ->
                val at = vm.project.bpm / 60f * perBeat
                if (at in TrillSpeeds) TextToggle(name, "Trill in $name", v == at, { v = at }, height = 40.dp, padding = 12.dp)
            }
        }
    }
}
