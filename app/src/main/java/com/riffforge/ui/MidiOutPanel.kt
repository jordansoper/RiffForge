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
import com.riffforge.audio.AudioController
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio
import kotlinx.coroutines.flow.MutableStateFlow

/** What is plugged in now. */
@Composable
fun midiDestinations(): List<String> = remember { AudioController.midi?.devices ?: MutableStateFlow(emptyList()) }.collectAsState().value

@Composable
fun DestinationChoice(device: String?, onChoose: (String?) -> Unit) {
    val found = midiDestinations()
    // One that is unplugged stays chosen, and plays again when it is back.
    Choice("MIDI destination", device ?: "None", listOf<Pair<String, String?>>("None" to null) + (found + listOfNotNull(device)).distinct().map { (if (it in found) it else "$it (not connected)") to it }, onChoose)
}

@Composable
fun ChannelChoice(channel: Int, onChoose: (Int) -> Unit) = Choice("MIDI channel", "Channel ${channel + 1}", List(16) { "Channel ${it + 1}${if (it == 9) " (often drums)" else ""}" to it }, onChoose)

/** An external MIDI track's settings, in place of plug-ins, which have nothing to work on. */
@Composable
fun MidiOutPanel(vm: DawViewModel, track: Track, modifier: Modifier = Modifier) {
    val out = track.midiOut
    val found = midiDestinations()
    val connected by remember { AudioController.midi?.connected ?: MutableStateFlow(emptySet()) }.collectAsState()
    val set = { key: String?, f: (MidiOut) -> MidiOut -> vm.setTrack(key, track.id) { it.copy(midiOut = f(it.midiOut)) } }
    Column(modifier.fillMaxSize().background(Studio.Window).verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Setting("Destination") { DestinationChoice(out.device) { d -> set(null) { it.copy(device = d) } } }
        Text(
            when {
                out.device == null && found.isEmpty() -> "Connect a synth or MIDI interface by USB, or start an app that plays MIDI, then choose it here."
                out.device == null -> "Choose what this track plays."
                out.device in connected -> "Connected"
                out.device in found -> "Could not be opened. Another app may be using it."
                else -> "Not connected. It plays again when it is back."
            }, color = if (out.device in connected) Studio.Play else Studio.Dim, style = MaterialTheme.typography.bodyMedium,
        )
        Setting("Channel") { ChannelChoice(out.channel) { c -> set(null) { it.copy(channel = c) } } }
        Setting("Program") {
            Choice("Program", out.program?.let { "${it + 1}  ${GeneralMidi[it]}" } ?: "Don't send", listOf<Pair<String, Int?>>("Don't send" to null) + GeneralMidi.mapIndexed { i, n -> "${i + 1}  $n" to i }) { p -> set(null) { it.copy(program = p) } }
        }
        if (out.program != null) Setting("Bank") {
            val numbers = listOf<Pair<String, Int?>>("Don't send" to null) + List(128) { "$it" to it }
            Choice("Bank MSB", "MSB ${out.bankMsb ?: "–"}", numbers) { b -> set(null) { it.copy(bankMsb = b) } }
            Choice("Bank LSB", "LSB ${out.bankLsb ?: "–"}", numbers) { b -> set(null) { it.copy(bankLsb = b) } }
        }
        Setting("Play early") {
            TextToggle("−", "Less early", false, { set("early") { it.copy(earlyMs = (it.earlyMs - 1).coerceAtLeast(0)) } }, height = 36.dp)
            Text("${out.earlyMs} ms", Modifier.widthIn(min = 48.dp))
            TextToggle("+", "More early", false, { set("early") { it.copy(earlyMs = (it.earlyMs + 1).coerceAtMost(MaxEarlyMs)) } }, height = 36.dp)
        }
        Setting("Arpeggiator") { ArpButton(vm, track) }
        track.arping?.let { ArpControls(vm, track, it) }
        TextToggle("All notes off", "All notes off", false, { AudioController.midi?.panic() }, height = 40.dp, padding = 14.dp)
        Text(
            "Program names are General MIDI; your device may use others. Volume and pan go out as controllers 7 and 10. The device makes the sound, so it is not in Export audio: to include it, record its output on an audio track.",
            color = Studio.Dim, style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun Setting(name: String, content: @Composable RowScope.() -> Unit) = Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(name, Modifier.width(96.dp), color = Studio.Dim, style = MaterialTheme.typography.labelLarge)
    content()
}
