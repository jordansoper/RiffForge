package com.riffforge.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio

private val FeelGrids = listOf("1/8" to 0.5, "1/8 triplet" to 1.0 / 3, "1/16" to 0.25, "1/16 triplet" to 1.0 / 6, "1/32" to 0.125)

/** Keeps the feel of a region to give to others. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TakeFeelDialog(vm: DawViewModel, r: Region, suggested: String, onClose: () -> Unit) {
    var name by remember { mutableStateOf(suggested) }
    var grid by remember { mutableDoubleStateOf(0.25) }
    AlertDialog(
        onClose, modifier = Modifier.wideDialog(), properties = WideDialog, title = { Text("Take its groove") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(name, { name = it.take(40) }, label = { Text("Name") }, singleLine = true)
                Text("The shortest notes in it", color = Studio.Dim)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { FeelGrids.forEach { (n, g) -> TextToggle(n, "In steps of $n", grid == g, { grid = g }, height = 40.dp, padding = 12.dp) } }
                Hint("Keeps how early or late and how hard each step is played, for up to $MostFeelBars bars.")
            }
        },
        confirmButton = { TextButton({ onClose(); vm.takeFeel(r, name.trim(), grid) }, enabled = name.isNotBlank()) { Text("Keep") } },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}

/** Gives the chosen regions a feel that was kept, or a plain swing. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GiveFeelDialog(vm: DawViewModel, onClose: () -> Unit) {
    var feel by remember { mutableStateOf(vm.feels.lastOrNull() ?: PlainFeels[6]) }
    var timing by remember { mutableFloatStateOf(1f) }
    var force by remember { mutableFloatStateOf(0.5f) }
    val notes = vm.chosenRegions.any { !it.second.isAudio }; val audio = vm.chosenRegions.any { it.second.clip != null }
    AlertDialog(
        onClose, title = { Text("Give it a groove") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(10.dp)) {
                if (vm.feels.isEmpty()) Hint("To take one from a region, choose “Take its groove…” in its menu.")
                else FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { vm.feels.forEach { f -> TextToggle(f.name, f.name, feel == f, { feel = f }, height = 40.dp, padding = 12.dp) } }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { PlainFeels.forEach { f -> TextToggle(f.name, f.name, feel == f, { feel = f }, height = 36.dp, padding = 10.dp) } }
                FeelView(feel)
                Column { Text("Timing: ${(timing * 100).toInt()}%"); Slider(timing, { timing = it }, Modifier.height(36.dp).semantics { contentDescription = "Timing" }) }
                if (notes) Column { Text("Velocity: ${(force * 100).toInt()}%"); Slider(force, { force = it }, Modifier.height(36.dp).semantics { contentDescription = "Velocity" }) }
                if (audio) Hint("Recordings are moved with Flex, hit by hit, and keep their loudness.")
                if (feel in vm.feels) TextButton({ val f = feel; feel = PlainFeels[6]; vm.forgetFeel(f) }) { Text("Forget “${feel.name}”", color = Studio.Record) }
            }
        },
        confirmButton = { TextButton({ onClose(); vm.giveFeel(feel, timing.toDouble(), force) }) { Text("Apply") } },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}

/** Each step where it is played, as high as it is loud, over where it would be. */
@Composable
private fun FeelView(f: Feel) = Canvas(Modifier.fillMaxWidth().height(56.dp).background(Studio.Lane).semantics { contentDescription = "${f.name}, ${f.steps.size} steps" }) {
    // A short one is shown over and over for a bar.
    val all = if (f.steps.size * f.grid < 4) (0 until (4 / f.grid).toInt()).map { f.steps[it % f.steps.size] } else f.steps
    val w = size.width / (all.size + 0.5f)
    all.forEachIndexed { i, s ->
        val x = (i + 0.5f) * w
        drawLine(Color(0x30FFFFFF), Offset(x, 0f), Offset(x, size.height), 1f)
        if (s != null) (x + (s.late / f.grid).toFloat() * w).let { at -> drawLine(Studio.Accent, Offset(at, size.height), Offset(at, size.height * (1 - s.velocity)), 2.5.dp.toPx().coerceAtMost(w * 0.7f)) }
    }
}
