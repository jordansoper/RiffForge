package com.riffforge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.riffforge.R
import com.riffforge.audio.AudioController
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio
import kotlin.math.roundToInt

/** Says what to do while controls are being assigned. */
@Composable
fun LearnBar(vm: DawViewModel, modifier: Modifier = Modifier) {
    val learn = vm.learn
    if (!learn.on) return
    var all by remember { mutableStateOf(false) }
    val devices by vm.midiDevices.collectAsState()
    Row(
        modifier.fillMaxWidth().background(Color(0xFF4A3A78)).padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
        Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
    ) {
        val target = learn.target; val done = learn.learned
        Column(Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }) {
            Text(
                if (target != null) vm.project.nameOf(target) else if (done != null) "${done.source.label} → ${vm.project.nameOf(done.target)}" else "MIDI learn",
                color = Color.White, style = MaterialTheme.typography.labelLarge, maxLines = 1,
            )
            Text(
                if (devices.isEmpty()) "No MIDI controller is connected." else if (target != null) "Now move a knob or press a button on your controller." else "Touch a fader, knob, button or cell on the screen.",
                color = Color(0xFFD8CCF5), style = MaterialTheme.typography.bodySmall,
            )
        }
        TextButton({ all = true }) { Text("All", color = Color.White) }
        TextButton({ learn.listen(false) }) { Text("Finish", color = Color.White) }
    }
    if (all) LinksDialog(vm) { all = false }
}

/** What has been assigned, to change or remove it. */
@Composable
private fun LinksDialog(vm: DawViewModel, onClose: () -> Unit) {
    val links = vm.learn.links
    AlertDialog(
        onClose, modifier = Modifier.wideDialog(), properties = WideDialog, title = { Text("MIDI assignments") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Check("Pick up", "A knob does nothing until it reaches what is set, so the sound never jumps.", vm.learn.setup.pickUp) { on -> vm.setMidi { it.copy(pickUp = on) } }
                if (links.isEmpty()) Text("Nothing is assigned yet.", color = Studio.Dim)
                links.forEach { l -> key(l.source, l.target) { LinkRow(vm, l) } }
            }
        },
        confirmButton = { TextButton(onClose) { Text("Close") } },
    )
}

@Composable
private fun LinkRow(vm: DawViewModel, l: MidiLink) {
    val name = vm.project.nameOf(l.target)
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Studio.Raised).padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.labelLarge)
                Text(l.source.label + if (l.target.does.everywhere) " · every project" else "", color = Studio.Dim, style = MaterialTheme.typography.bodySmall)
            }
            StudioButton(R.drawable.ic_delete, "Forget $name", { vm.learn.forget(l) }, size = 36.dp)
        }
        if (l.target.does.turns) {
            Choice("What the knob for $name sends", l.turning.label, Turning.entries.map { it.label to it }) { t -> vm.learn.update(l) { it.copy(turning = t) } }
            var way by remember(l.from, l.to) { mutableStateOf(minOf(l.from, l.to)..maxOf(l.from, l.to)) }
            val turned = l.from > l.to
            Row(Modifier.padding(end = 10.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                Text("${(way.start * 100).roundToInt()} to ${(way.endInclusive * 100).roundToInt()}%", Modifier.width(88.dp), style = MaterialTheme.typography.bodySmall)
                RangeSlider(way, { way = it }, Modifier.weight(1f).semantics { contentDescription = "Range of $name" }, onValueChangeFinished = {
                    vm.learn.update(l) { if (turned) it.copy(from = way.endInclusive, to = way.start) else it.copy(from = way.start, to = way.endInclusive) }
                })
                TextToggle("Invert", "Invert $name", turned, { vm.learn.update(l) { it.copy(from = it.to, to = it.from) } }, height = 34.dp)
            }
        }
    }
}

@Composable
internal fun Check(title: String, about: String, on: Boolean, onChange: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).toggleable(on, role = Role.Switch, onValueChange = onChange), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text(title); Text(about, color = Studio.Dim, style = MaterialTheme.typography.bodySmall) }
        Switch(on, null)
    }

/** Which devices follow the song, and whether the song follows one. */
@Composable
fun ClockDialog(vm: DawViewModel, onClose: () -> Unit) {
    val out by remember { AudioController.midi?.devices ?: kotlinx.coroutines.flow.MutableStateFlow(emptyList()) }.collectAsState()
    val setup = vm.learn.setup
    AlertDialog(
        onClose, title = { Text("MIDI clock") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Check("Follow a clock", "RiffForge starts, stops and keeps time with the device that sends it. " + if (!setup.followClock) "" else if (vm.clockIn.present) "A clock is coming in." else "No clock is coming in.", setup.followClock) { on ->
                    vm.setMidi { it.copy(followClock = on) }
                }
                Text("Send the clock to", style = MaterialTheme.typography.labelMedium, color = Studio.Dim)
                val all = out + (setup.clockTo - out.toSet())
                if (all.isEmpty()) Text("No device that takes MIDI is connected.", color = Studio.Dim)
                all.forEach { d -> Check(d, if (d in out) "Starts, stops and keeps time with RiffForge." else "Not connected.", d in setup.clockTo) { on -> vm.setMidi { it.copy(clockTo = if (on) it.clockTo + d else it.clockTo - d) } } }
                if (setup.followClock && setup.clockTo.isNotEmpty()) Text("Do not send it back to the device it comes from.", color = Studio.Cycle, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClose) { Text("Close") } },
    )
}
