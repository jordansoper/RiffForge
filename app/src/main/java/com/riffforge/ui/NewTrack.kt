package com.riffforge.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import com.riffforge.platform.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.riffforge.R
import com.riffforge.audio.Guests
import com.riffforge.model.*
import com.riffforge.storage.FoundPlugin
import com.riffforge.ui.theme.Studio

/** Instruments by family. The last is for the player's own sounds. */
private val Families: List<Pair<String, List<Instrument>>> get() =
    SoundGroup.entries.map { g -> g.label to SoundLibrary.filter { it.group == g }.map { it.instrument }.distinct() } + ("Sampler" to listOf(Instrument.Sampler))

/** What to plug in, for an audio track. It only names the track and suits the presets offered. */
private enum class Source(val label: String, val track: String) { Line("Mic or line", "Audio"), Guitar("Guitar or bass", "Guitar In") }

/** Type first, then the instrument, then any plug-ins: nothing is on the channel unless it is chosen here. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NewTrackDialog(vm: DawViewModel, onClose: () -> Unit) {
    var audio by remember { mutableStateOf(false) }
    var external by remember { mutableStateOf(false) }
    var midiOut by remember { mutableStateOf(MidiOut()) }
    var midi by remember { mutableStateOf(Instrument.Guitar) }
    var source by remember { mutableStateOf(Source.Line) }
    var chain by remember { mutableStateOf(emptyList<EffectSlot>()) }
    var family by remember { mutableIntStateOf(0) }
    var tuning by remember { mutableStateOf(Instrument.Guitar.standardTuning) }
    var kind by remember { mutableStateOf(RegionKind.Midi) }
    var progression by remember { mutableStateOf(Progressions[0]) }
    var key by remember { mutableIntStateOf(0) }
    var output by remember { mutableStateOf<Int?>(null) }
    var count by remember { mutableIntStateOf(1) }
    var player by remember { mutableStateOf<FoundPlugin?>(null) }  // the plug-in from another maker that is to play it
    var nativePlayers by remember { mutableStateOf(true) }
    var nativeEffects by remember { mutableStateOf(true) }
    val into = remember { vm.project.stack(vm.addingInto) }
    val room = MaxTracks - vm.project.tracks.size
    val instrument = if (audio) Instrument.Audio else if (external) Instrument.ExternalMidi else midi
    // Knobs set for one instrument seldom suit another, so a new choice starts from an empty strip.
    val choose = { change: () -> Unit -> player = null; change(); chain = emptyList(); tuning = midi.standardTuning; if (kind !in (if (external) Instrument.ExternalMidi else midi).kinds) kind = RegionKind.Midi }
    AlertDialog(
        onClose, title = { Text(if (into == null) "New track" else "New track in ${into.name}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TypeCard(R.drawable.ic_piano, "Software instrument", "Play or draw MIDI notes", !audio && !external, Modifier.weight(1f)) { choose { audio = false; external = false } }
                    TypeCard(R.drawable.ic_mic, "Audio", "Record or import sound", audio, Modifier.weight(1f)) { choose { audio = true; external = false } }
                    TypeCard(R.drawable.ic_midi, "External MIDI", "Play a synth or another app", external, Modifier.weight(1f)) { choose { audio = false; external = true } }
                }
                if (audio) Section("Input") {
                    Source.entries.forEach { s -> TextToggle(s.label, s.label, source == s, { choose { source = s } }, height = 40.dp, padding = 12.dp) }
                } else if (external) Section("MIDI destination") {
                    DestinationChoice(midiOut.device) { midiOut = midiOut.copy(device = it) }
                    ChannelChoice(midiOut.channel) { midiOut = midiOut.copy(channel = it) }
                } else {
                    if (Guests.here) Section("Instrument") {
                        Worlds(nativePlayers) { n -> if (n != nativePlayers) { nativePlayers = n; choose { midi = if (n) Families[family].second[0] else Instrument.Plugin } } }
                    }
                    if (!nativePlayers) GuestChoice(rememberGuests(true), true, { it == player }, onClose) { f -> choose { midi = Instrument.Plugin; player = f } }
                    else Section(if (Guests.here) "Family" else "Instrument") {
                        Families.forEachIndexed { i, (name, members) -> TextToggle(name, "Family $name", family == i, { family = i; choose { midi = members[0] } }, height = 36.dp, padding = 10.dp, active = Studio.Text) }
                    }
                    if (nativePlayers) Section(Families[family].first) { Families[family].second.forEach { i -> TextToggle(i.label, i.label, midi == i, { choose { midi = i } }, height = 40.dp, padding = 12.dp) } }
                }

                if (instrument.isStringed) Section("Tuning") { TuningChoice(vm, instrument.isBass, tuning) { tuning = it } }
                val chords = !audio && (kind == RegionKind.Player && instrument.player != Player.Drummer || kind == RegionKind.Chords) && vm.project.chords.isEmpty()
                if (!audio) Section("Start with") {
                    instrument.kinds.forEach { k ->
                        TextToggle(if (k == RegionKind.Player) instrument.player!!.label else if (k == RegionKind.Midi) "Empty MIDI track" else if (k == RegionKind.Chords) "Chords" else "Step pattern", "Start with ${k.label}", kind == k, { kind = k }, height = 40.dp, padding = 12.dp)
                    }
                }
                if (chords) Section("Chords to play") { ProgressionChoice(progression, key, { progression = it }, { key = it }) }
                HorizontalDivider(color = Studio.Line)
                if (!external) Section(if (chain.isEmpty()) "Plug-ins: empty channel strip" else "Plug-ins: " + chain.joinToString(" → ") { it.label }) {
                    if (Guests.here) { Worlds(nativeEffects) { nativeEffects = it }; Spacer(Modifier.fillMaxWidth()) }
                    val most = if (player == null) MaxInserts else MaxInserts - 1
                    if (!nativeEffects) GuestChoice(rememberGuests(false), false, { f -> chain.any { f.hosted.same(it.hosted) } }, onClose) { f ->
                        val on = chain.any { f.hosted.same(it.hosted) }
                        if (on) chain = chain.filter { !f.hosted.same(it.hosted) }
                        else if (chain.size < most) chain = chain + EffectSlot(HostedTypes.first { t -> chain.none { it.type == t } }, hosted = f.hosted)
                    } else OwnTypes.sortedBy { it.kind }.forEach { t ->
                        val on = chain.any { it.type == t }
                        TextToggle(t.label, "Plug-in ${t.label}", on, {
                            if (on) chain = chain.filter { it.type != t } else if (chain.size < most) chain = chain + newEffect(t)
                        }, height = 36.dp, padding = 10.dp)
                    }
                    val presets = ChainPresets.filter { instrument in it.instruments && (!audio || source == Source.Guitar) }
                    val all = vm.kept.chains.map { "★ ${it.name}" to it.effects } + presets.map { it.name to it.effects }
                    if (all.isNotEmpty()) Choice("Load a preset", "Load a preset", all) { chain = it }
                    if (chain.isNotEmpty()) TextToggle("Clear", "Clear plug-ins", false, { chain = emptyList() }, height = 36.dp, padding = 10.dp)
                }
                Section(if (external) "Number of tracks" else "Output and number of tracks") {
                    if (!external) Choice("Output", vm.project.buses.find { it.slot == output }?.name ?: "Stereo Out", listOf<Pair<String, Int?>>("Stereo Out" to null) + vm.project.buses.map { it.name to it.slot }) { output = it }
                    TextToggle("−", "Fewer tracks", false, { count = (count - 1).coerceAtLeast(1) }, height = 36.dp)
                    Text("$count", Modifier.widthIn(min = 24.dp).align(Alignment.CenterVertically), textAlign = TextAlign.Center)
                    TextToggle("+", "More tracks", false, { count = (count + 1).coerceAtMost(room) }, height = 36.dp)
                }
            }
        },
        confirmButton = {
            TextButton({ onClose(); vm.addTracks(count, instrument, if (audio) source.track else player?.name, chain, tuning, output.takeIf { !external }, if (audio) RegionKind.Midi else kind, (progression to key).takeIf { !audio && (kind == RegionKind.Player && instrument.player != Player.Drummer || kind == RegionKind.Chords) && vm.project.chords.isEmpty() }, midiOut, into?.id, player?.hosted) }, enabled = room > 0) { Text("Create") }
        },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}

@Composable
private fun TypeCard(@DrawableRes icon: Int, title: String, about: String, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Column(
        modifier.clip(shape).background(Studio.Raised).border(2.dp, if (on) Studio.Accent else Color.Transparent, shape)
            .clickable(role = Role.RadioButton, onClick = onClick).semantics { selected = on }.padding(12.dp).heightIn(min = 84.dp),
        Arrangement.spacedBy(4.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        Icon(painterResource(icon), null, Modifier.size(26.dp), tint = if (on) Studio.Accent else Studio.Text)
        Text(title, style = MaterialTheme.typography.labelLarge, color = Studio.Text, textAlign = TextAlign.Center)
        Text(about, style = MaterialTheme.typography.bodySmall, color = Studio.Dim, textAlign = TextAlign.Center)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Section(title: String, content: @Composable FlowRowScope.() -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Text(title, style = MaterialTheme.typography.labelMedium, color = Studio.Dim)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
}
