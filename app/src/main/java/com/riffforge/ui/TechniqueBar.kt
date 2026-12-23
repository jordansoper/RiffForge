package com.riffforge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio

/** How notes are struck: applies to the selection, and to whatever is entered next. */
@Composable
fun ArticulationButtons(vm: DawViewModel, track: Track) {
    val color = Studio.track(track.slot)
    val chosen = vm.shownNote?.articulation ?: vm.articulation
    Articulation.entries.forEach { a -> TextToggle(a.tag, a.label, a == chosen, { vm.chooseArticulation(a) }, active = color, height = 36.dp) }
    val used = (vm.shownNote?.expression ?: vm.expression) != Expression()
    TextToggle(if (used) "More •" else "More", "More techniques", vm.showTechniques, { vm.showTechniques = !vm.showTechniques }, height = 36.dp)
}

/** Everything that can happen to a note after it is struck. */
@Composable
fun TechniqueBar(vm: DawViewModel, track: Track) {
    if (!vm.showTechniques || !track.instrument.isStringed) return
    val color = Studio.track(track.slot)
    val e = vm.shownNote?.expression ?: vm.expression
    val articulation = vm.shownNote?.articulation ?: vm.articulation
    val set = { f: (Expression) -> Expression -> vm.changeExpression(f) }

    @Composable
    fun <T> choice(name: String, value: T, off: T, options: List<Pair<String, T>>, choose: (T) -> Unit) {
        var open by remember { mutableStateOf(false) }
        val label = options.find { it.second == value }?.first.orEmpty()
        Box {
            TextToggle(if (value == off) name else "$name: $label", "$name: $label", value != off, { open = true }, active = color, height = 36.dp)
            DropdownMenu(open, { open = false }) { options.forEach { (text, v) -> DropdownMenuItem({ Text(text) }, { open = false; choose(v) }) } }
        }
    }

    Row(
        Modifier.fillMaxWidth().background(Studio.Panel).horizontalScroll(rememberScrollState()).padding(start = 6.dp, end = 6.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        choice("Bend", e.bend, Bend.None, Bend.entries.map { it.label to it }) { v -> set { it.copy(bend = v) } }
        if (e.bend != Bend.None) choice("By", e.bendBy, null, BendSizes.map { "${bendLabel(it)} step" to it }) { v -> if (v != null) set { it.copy(bendBy = v) } }
        choice("Vibrato", e.vibrato, Vibrato.None, Vibrato.entries.map { it.label to it }) { v -> set { it.copy(vibrato = v) } }
        choice("Slide in", e.slideIn, SlideIn.None, SlideIn.entries.map { it.label to it }) { v -> set { it.copy(slideIn = v) } }
        choice("Slide out", e.slideOut, SlideOut.None, SlideOut.entries.map { it.label to it }) { v -> set { it.copy(slideOut = v) } }
        choice("Whammy", e.whammy, Whammy.None, Whammy.entries.map { it.label to it }) { v -> set { it.copy(whammy = v) } }
        choice("Stroke", e.stroke, Stroke.Auto, Stroke.entries.map { it.label to it }) { v -> set { it.copy(stroke = v) } }
        if (articulation == Articulation.PalmMute) {
            choice("Mute", e.muteDepth, 0.5f, listOf("Light" to 0.1f, "Medium" to 0.5f, "Tight" to 0.8f, "Choked" to 1f)) { v -> set { it.copy(muteDepth = v) } }
        }
        choice("Tremolo", e.tremolo, 0, listOf("None" to 0, "16ths" to 4, "Sextuplets" to 6, "32nds" to 8)) { v -> set { it.copy(tremolo = v, trill = if (v > 0) 0 else it.trill) } }
        choice("Trill", e.trill, 0, listOf("None" to 0, "1 fret" to 1, "2 frets" to 2, "3 frets" to 3, "4 frets" to 4, "5 frets" to 5)) { v ->
            set { it.copy(trill = v, tremolo = if (v > 0) 0 else it.tremolo) }
        }
        choice("Strum", e.strum, 0, listOf("Together" to 0, "Fast" to 8, "Medium" to 20, "Slow" to 45)) { v -> set { it.copy(strum = v) } }
        TextToggle("Rake", "Rake", e.rake, { set { it.copy(rake = !e.rake) } }, active = color, height = 36.dp)
        TextToggle("Let ring", "Let ring", e.letRing, { set { it.copy(letRing = !e.letRing) } }, active = color, height = 36.dp)
        if (e != Expression()) TextToggle("Clear", "Clear techniques", false, { set { Expression() } }, height = 36.dp)
    }
}
