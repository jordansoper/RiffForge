package com.riffforge.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.riffforge.R
import com.riffforge.audio.Guests
import com.riffforge.model.*
import com.riffforge.platform.PluginPrograms
import com.riffforge.platform.painterResource
import com.riffforge.storage.FoundPlugin
import com.riffforge.ui.theme.Studio

/** Instruments by family. The last is for the player's own sounds. */
private val Families: List<Pair<String, List<Instrument>>> get() =
    SoundGroup.entries.map { g -> g.label to SoundLibrary.filter { it.group == g }.map { it.instrument }.distinct() } + ("Sampler" to listOf(Instrument.Sampler))

/** What a track is for, each a card. */
private enum class TrackType(val label: String, @DrawableRes val icon: Int, val color: Color) {
    Midi("MIDI", R.drawable.ic_piano, Studio.Play), Pattern("Pattern", R.drawable.ic_grid, Studio.Click),
    Player("Session Player", R.drawable.ic_drums, Studio.Cycle), Audio("Audio", R.drawable.ic_mic, Studio.Accent);
    val ways get() = Way.entries.filter { it.type == this }
}

/** The choices on the cards. For audio they only name the track. */
private enum class Way(val type: TrackType, val label: String, val kind: RegionKind, val instrument: Instrument, val player: Player? = null, val track: String? = null) {
    Midi(TrackType.Midi, "Software Instrument", RegionKind.Midi, Instrument.Guitar),
    MidiOut(TrackType.Midi, "External MIDI", RegionKind.Midi, Instrument.ExternalMidi),
    Pattern(TrackType.Pattern, "Software Instrument", RegionKind.Pattern, Instrument.Drums),
    PatternOut(TrackType.Pattern, "External MIDI", RegionKind.Pattern, Instrument.ExternalMidi),
    Drummer(TrackType.Player, "Drummer", RegionKind.Player, Instrument.Drums, Player.Drummer),
    Bassist(TrackType.Player, "Bass Player", RegionKind.Player, Instrument.Bass, Player.Bassist),
    Keyboardist(TrackType.Player, "Keyboard Player", RegionKind.Player, Instrument.Piano, Player.Keyboardist),
    Line(TrackType.Audio, "Mic or Line", RegionKind.Midi, Instrument.Audio, track = "Audio"),
    Guitar(TrackType.Audio, "Guitar or Bass", RegionKind.Midi, Instrument.Audio, track = "Guitar In");
    val external get() = instrument == Instrument.ExternalMidi
}

/** The type of track, and only the settings that it needs. Plug-ins are added on the track's own page. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NewTrackDialog(vm: DawViewModel, onClose: () -> Unit) {
    var way by remember { mutableStateOf(Way.Midi) }
    // Each card keeps its choice while another is looked at, and each choice its instrument.
    val last = remember { mutableStateMapOf<TrackType, Way>() }
    val chosen = remember { mutableStateMapOf<Way, Instrument>() }
    val guests = remember { mutableStateMapOf<Way, FoundPlugin>() }  // the plug-in from another maker that is to play it
    val instrument = chosen[way] ?: way.instrument
    val guest = guests[way].takeIf { instrument == Instrument.Plugin }
    var midiOut by remember { mutableStateOf(MidiOut()) }
    var tuning by remember(instrument) { mutableStateOf(instrument.standardTuning) }
    var progression by remember { mutableStateOf(Progressions[0]) }
    var key by remember { mutableIntStateOf(0) }
    var output by remember { mutableStateOf<Int?>(null) }
    var count by remember { mutableIntStateOf(1) }
    val into = remember { vm.project.stack(vm.addingInto) }
    val room = MaxTracks - vm.project.tracks.size
    val needsChords = way.player != null && way.player != Player.Drummer && vm.project.chords.isEmpty()
    val choose = { w: Way -> way = w; last[w.type] = w }
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.padding(16.dp).widthIn(max = 680.dp), RoundedCornerShape(16.dp), Studio.Panel) {
            Column(Modifier.padding(16.dp), Arrangement.spacedBy(16.dp)) {
                Text(if (into == null) "New track" else "New track in ${into.name}", Modifier.fillMaxWidth(), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), Arrangement.spacedBy(16.dp)) {
                    BoxWithConstraints {
                        val across = if (maxWidth < 540.dp) 2 else 4
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            TrackType.entries.chunked(across).forEach { row ->
                                Row(Modifier.height(IntrinsicSize.Max), Arrangement.spacedBy(8.dp)) {
                                    row.forEach { t -> TypeCard(t, way, last[t] ?: t.ways[0], Modifier.weight(1f).fillMaxHeight(), choose) }
                                }
                            }
                        }
                    }
                    // As tall with nothing in it, so that the cards stay where they are.
                    FlowRow(Modifier.heightIn(min = 58.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (way.external) Labelled("MIDI destination") {
                            DestinationChoice(midiOut.device) { midiOut = midiOut.copy(device = it) }
                            ChannelChoice(midiOut.channel) { midiOut = midiOut.copy(channel = it) }
                        } else if (way.type != TrackType.Audio) Labelled("Instrument") { InstrumentChoice(instrument, guest, way.player, onClose) { i, g -> chosen[way] = i; if (g == null) guests.remove(way) else guests[way] = g } }
                        if (instrument.isStringed) Labelled("Tuning") { TuningChoice(vm, instrument.isBass, tuning) { tuning = it } }
                        if (needsChords) Labelled("Chords to play") { ProgressionChoice(progression, key, { progression = it }, { key = it }) }
                        // Without a bus there is nowhere else to go.
                        if (!way.external && vm.project.buses.isNotEmpty()) Labelled("Output") {
                            Choice("Choose output", vm.project.buses.find { it.slot == output }?.name ?: "Stereo Out", listOf<Pair<String, Int?>>("Stereo Out" to null) + vm.project.buses.map { it.name to it.slot }) { output = it }
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextToggle("−", "Fewer tracks", false, { count = (count - 1).coerceAtLeast(1) }, height = 36.dp)
                    Text(if (count == 1) "1 track" else "$count tracks", Modifier.widthIn(min = 60.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium)
                    TextToggle("+", "More tracks", false, { count = (count + 1).coerceAtMost(room.coerceAtLeast(1)) }, height = 36.dp)
                    Spacer(Modifier.weight(1f))
                    TextButton(onClose) { Text("Cancel") }
                    Button({
                        onClose()
                        vm.addTracks(count, instrument, way.track ?: guest?.name, emptyList(), tuning, output.takeIf { !way.external }, way.kind, (progression to key).takeIf { needsChords }, midiOut, into?.id, guest?.hosted)
                    }, enabled = room > 0, shape = RoundedCornerShape(8.dp)) { Text("Create") }
                }
            }
        }
    }
}

/** A type of track with its choices. Touching the card itself takes the one it had [last]. */
@Composable
private fun TypeCard(type: TrackType, way: Way, last: Way, modifier: Modifier, onChoose: (Way) -> Unit) {
    val shape = RoundedCornerShape(10.dp); val on = way.type == type
    Column(
        modifier.clip(shape).background(Studio.Lane).border(2.dp, if (on) type.color else Studio.Raised, shape)
            .clickable(role = Role.RadioButton) { onChoose(last) }.semantics { selected = on }.padding(10.dp),
        Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(40.dp).background(type.color, CircleShape), Alignment.Center) { Icon(painterResource(type.icon), null, Modifier.size(24.dp), tint = Color.Black) }
        Text(type.label, Modifier.padding(bottom = 4.dp), style = MaterialTheme.typography.titleMedium, color = Studio.Text, textAlign = TextAlign.Center, maxLines = 1)
        type.ways.forEach { w -> TextToggle(w.label, "${type.label}: ${w.label}", way == w, { onChoose(w) }, Modifier.fillMaxWidth(), active = type.color, padding = 4.dp, tip = null) }
    }
}

/** Families first, then what is in one, or those from other makers. A session player is offered only what it can play. */
@Composable
private fun InstrumentChoice(current: Instrument, guest: FoundPlugin?, player: Player?, onLeave: () -> Unit, onChoose: (Instrument, FoundPlugin?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val families = remember(player) { Families.map { (name, all) -> name to all.filter { player == null || it.player == player } }.filter { it.second.isNotEmpty() } }
    var family by remember(player) { mutableStateOf<String?>(null) }
    val members = families.singleOrNull()?.second ?: families.find { it.first == family }?.second
    val choose = { i: Instrument -> open = false; onChoose(i, null) }
    val hosts = Guests.here && (player == null || Instrument.Plugin.player == player)
    var native by remember(player) { mutableStateOf(!hosts || current != Instrument.Plugin) }
    Box {
        TextToggle("${guest?.name ?: current.label} ▾", "Choose instrument", false, { family = null; open = true }, height = 36.dp, padding = 10.dp)
        DropdownMenu(open, { open = false }) {
            if (hosts) Box(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) { Worlds(native) { native = it } }
            if (!native) {
                GuestItems(true) { open = false; onChoose(Instrument.Plugin, it) }
                // An installer's windows are under any dialog, so this one closes.
                PluginPrograms.manage?.let { manage -> DropdownMenuItem({ Text("Add or install…") }, { open = false; onLeave(); manage() }) }
                DropdownMenuItem({ Text("Choose after creating the track") }, { choose(Instrument.Plugin) })
            } else if (members == null) families.forEach { (name, all) ->
                if (all.size == 1) DropdownMenuItem({ Text(all[0].label) }, { choose(all[0]) })
                else DropdownMenuItem({ Text(name) }, { family = name }, trailingIcon = { Text("›", color = Studio.Dim) })
            } else {
                if (families.size > 1) { DropdownMenuItem({ Text("‹ All instruments", color = Studio.Dim) }, { family = null }); HorizontalDivider() }
                members.forEach { i -> DropdownMenuItem({ Text(i.label) }, { choose(i) }) }
            }
        }
    }
}

@Composable
private fun Labelled(title: String, content: @Composable RowScope.() -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Text(title, style = MaterialTheme.typography.labelMedium, color = Studio.Dim)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), content = content)
}
