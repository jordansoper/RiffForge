package com.riffforge.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio

private enum class Deed(val label: String) { Copy("Copy"), Move("Move"), Delete("Delete"), Insert("Insert empty bars") }
private fun barsText(from: Int, to: Int) = if (to - from == 1) "bar ${from + 1}" else "bars ${from + 1} to $to"

/** Moves whole stretches of the song about, on all tracks. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SectionDialog(vm: DawViewModel, bar: Int, onClose: () -> Unit) {
    val p = vm.project; val bars = p.bars
    val sections = p.sections(); val here = sections.find { p.markers.isNotEmpty() && bar in it.from until it.to }
    val cycle = Section("Cycle", bars.bar(p.loopStart + 1e-6), bars.bar(bars.up(p.loopEnd))).takeIf { it.to > it.from }
    val stretches = listOfNotNull(here, cycle, Section("Only this bar", bar, bar + 1))
    var which by remember { mutableIntStateOf(0) }
    var deed by remember { mutableStateOf(Deed.Copy) }
    val s = stretches[which.coerceAtMost(stretches.lastIndex)]
    // Null is right after the stretch itself, or for a move, the end of the song.
    var place by remember { mutableStateOf<Int?>(null) }
    var count by remember { mutableIntStateOf(4) }
    var times by remember { mutableIntStateOf(1) }
    val last = p.lastBar
    val places = (sections.filter { p.markers.isNotEmpty() }.map { "Before ${it.name}, bar ${it.from + 1}" to it.from } + listOf("Before bar 1" to 0, "Before bar ${bar + 1}" to bar, "At the end, bar ${last + 1}" to last) +
        bars.bar(maxOf(0.0, vm.live.beat)).let { "At the playhead, bar ${it + 1}" to it }).distinctBy { it.second }.sortedBy { it.second }.filter { deed != Deed.Move || it.second !in s.from..s.to }
    val at = place?.takeIf { x -> places.any { it.second == x } } ?: if (deed == Deed.Copy) s.to else places.lastOrNull()?.second
    AlertDialog(
        onClose, title = { Text("Bars of the song") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(10.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { Deed.entries.forEach { d -> TextToggle(d.label, d.label, deed == d, { deed = d }, height = 40.dp, padding = 12.dp) } }
                if (deed == Deed.Insert) {
                    Text("How many, before bar ${bar + 1}?", color = Studio.Dim)
                    Stepper("$count", "Fewer bars", "More bars", { if (count > 1) count-- }) { if (count < 64) count++ }
                } else {
                    Text("What", color = Studio.Dim)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        stretches.forEachIndexed { i, x -> TextToggle("${x.name}, ${barsText(x.from, x.to)}", "${x.name}, ${barsText(x.from, x.to)}", stretches.indexOf(s) == i, { which = i }, height = 40.dp, padding = 12.dp) }
                    }
                }
                if (deed == Deed.Copy || deed == Deed.Move) {
                    Text("Where to", color = Studio.Dim)
                    if (at == null) Text("There is nowhere else for it.")
                    else Choice("Where to", if (deed == Deed.Copy && at == s.to) "Right after it" else places.find { it.second == at }?.first ?: "Bar ${at + 1}", listOf("Right after it" to s.to).filter { deed == Deed.Copy } + places.filter { deed != Deed.Copy || it.second != s.to }) { place = it }
                }
                if (deed == Deed.Copy) { Text("How many times?", color = Studio.Dim); Stepper("$times", "Fewer times", "More times", { if (times > 1) times-- }) { if (times < 16) times++ } }
                Hint(when (deed) {
                    Deed.Insert -> "What follows moves back. Regions that go across are cut there."
                    Deed.Delete -> "What follows moves up. This is on every track."
                    else -> "On every track, with its tempo, time signatures, chords and automation."
                })
            }
        },
        confirmButton = {
            TextButton({
                onClose()
                when (deed) {
                    Deed.Insert -> vm.changeBars { it.insertBars(bar, count) }
                    Deed.Delete -> vm.deleteBars(if (s === here) s.name else barsText(s.from, s.to), s.from, s.to)
                    Deed.Copy -> vm.changeBars { it.copyBars(s.from, s.to, at!!, times) }
                    Deed.Move -> vm.changeBars { it.moveBars(s.from, s.to, at!!) }
                }
            }, enabled = deed == Deed.Insert || deed == Deed.Delete || at != null) { Text("Apply", color = if (deed == Deed.Delete) Studio.Record else Color.Unspecified) }
        },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}
