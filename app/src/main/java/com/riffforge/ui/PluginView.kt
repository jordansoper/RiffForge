package com.riffforge.ui

import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import com.riffforge.platform.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.riffforge.R
import com.riffforge.audio.AudioController
import com.riffforge.audio.Guests
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio
import kotlin.math.*

internal val EffectType.color: Color
    get() = when (this) {
        EffectType.Gate -> Color(0xFF8E9BAA); EffectType.Compressor -> Color(0xFF55A7F0); EffectType.Overdrive -> Color(0xFF5FC46B)
        EffectType.Amp -> Color(0xFFE5703F); EffectType.Eq -> Color(0xFF4CC3C0); EffectType.Chorus -> Color(0xFF8D83F2)
        EffectType.Delay -> Color(0xFFD9A92F); EffectType.Reverb -> Color(0xFFC07BE0); EffectType.Neural -> Color(0xFFF0605A)
        EffectType.Limiter -> Color(0xFFFF8A65); EffectType.Multiband -> Color(0xFF4F9BE8); EffectType.DeEsser -> Color(0xFF7FB6D9)
        EffectType.Phaser -> Color(0xFFB48CF5); EffectType.Flanger -> Color(0xFF7C9CF7); EffectType.Tremolo -> Color(0xFFE88BB4)
        EffectType.Filter -> Color(0xFF63C7A2); EffectType.Crusher -> Color(0xFFE0605F); EffectType.Image -> Color(0xFF56C2DC)
        EffectType.Gain -> Color(0xFFB4BAC4); EffectType.Tuner -> Color(0xFF7ED957); EffectType.Loudness -> Color(0xFF58C4F6)
        EffectType.Saturator -> Color(0xFFE39A4B); EffectType.Transient -> Color(0xFFF2B84B); EffectType.Octaver -> Color(0xFFB79CED)
        EffectType.PitchShift -> Color(0xFF9C8CF0); EffectType.PitchCorrect -> Color(0xFFEE82C8); EffectType.Rotary -> Color(0xFFCF9B6B)
        EffectType.RingMod -> Color(0xFFD977E8); EffectType.Exciter -> Color(0xFFF7D154); EffectType.GraphicEq -> Color(0xFF45C9A5)
        EffectType.Convolution -> Color(0xFFB08AE8); EffectType.DynamicEq -> Color(0xFF4DB8D8); EffectType.MatchEq -> Color(0xFF6ACB8F)
        EffectType.Spectral -> Color(0xFF7FD0E8); EffectType.BeatRepeat -> Color(0xFFF08C5A); EffectType.Guest1, EffectType.Guest2, EffectType.Guest3, EffectType.Guest4, EffectType.Guest5, EffectType.Guest6, EffectType.Guest7, EffectType.Guest8 -> Color(0xFF7FA7F5); EffectType.Vocoder -> Color(0xFFE56FA8); EffectType.Harmonizer -> Color(0xFFA98BF5)
    }

/** The selected track's signal chain, left to right, with the chosen plug-in open below. */
@Composable
fun PluginView(vm: DawViewModel, modifier: Modifier = Modifier) {
    val track = vm.track
    if (track == null) { EmptyHint("Add a track to give it plug-ins."); return }
    if (!track.instrument.hasAudio) { MidiOutPanel(vm, track, modifier); return }
    val slot = track.effects.find { it.type == vm.effect } ?: track.effects.find { it.type == EffectType.Neural || it.type == EffectType.Amp } ?: track.effects.firstOrNull()
    val patch = track.instrument.isPatched && (vm.patchOpen || slot == null && !(vm.arpOpen && track.arp != null))
    val arp = !patch && track.arp != null && (vm.arpOpen || slot == null)
    Column(modifier.background(Studio.Window)) {
        Row(
            Modifier.fillMaxWidth().background(Studio.Panel).horizontalScroll(rememberScrollState()).padding(6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (track.instrument.hasNotes) TextToggle("Sounds", "Change sound", false, { vm.browsing = true }, height = 40.dp)
            PresetMenu(vm, track)
            ArpChip(vm, track, arp)
            if (track.instrument.isPatched) TextToggle(track.instrument.label, "Open the ${track.instrument.label.lowercase()}", patch, { vm.patchOpen = true }, height = 40.dp, padding = 12.dp, active = SynthColor)
            track.effects.forEach { e ->
                key(e.type) {
                    ChainChip(e, !arp && !patch && e.type == slot?.type, { vm.effect = e.type; vm.arpOpen = false; vm.patchOpen = false }, { open, close -> EffectMenu(vm, track, e, open, close) }) {
                        vm.setEffects(track.id) { l -> l.map { if (it.type == e.type) it.copy(bypassed = !it.bypassed) else it } }
                    }
                }
            }
            AddEffect(vm, track)
        }
        if (patch) PatchPanel(vm, track) else if (arp) ArpPanel(vm, track) else if (track.instrument == Instrument.Plugin && track.player == null) NoPlayer(vm) else if (slot == null) EmptyHint("No plug-ins yet. Add one with +, or pick a preset.") else PluginPanel(vm, track, slot)
    }
}

@Composable
private fun PresetMenu(vm: DawViewModel, track: Track) {
    var open by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    val choose = { chain: List<EffectSlot> -> open = false; vm.effect = null; vm.arpOpen = false; vm.setTrack(null, track.id) { it.withChain(chain) } }
    Box {
        TextToggle("Presets", "Chain presets", false, { open = true }, height = 40.dp)
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem({ Text("Save this chain…") }, { open = false; naming = true }, enabled = track.effects.isNotEmpty())
            HorizontalDivider()
            vm.kept.chains.forEach { c -> OwnItem(c.name, { vm.forgetChain(c) }) { choose(c.effects) } }
            if (vm.kept.chains.isNotEmpty()) HorizontalDivider()
            ChainPresets.filter { track.instrument in it.instruments }.forEach { p ->
                DropdownMenuItem({ Text(p.name) }, { choose(p.effects) })
            }
        }
    }
    if (naming) NameDialog("Save plug-in chain", "", { naming = false }, "Save") { vm.saveChain(it, track) }
}

@Composable
private fun AddEffect(vm: DawViewModel, track: Track) {
    var open by remember { mutableStateOf(false) }
    val missing = if (track.effects.size >= MaxInserts) emptyList() else OwnTypes.filter { t -> track.effects.none { it.type == t } }
    val arp = track.instrument.hasNotes && track.arp == null
    var native by remember { mutableStateOf(true) }
    Box {
        StudioButton(R.drawable.ic_add, "Add plug-in", { open = true }, enabled = missing.isNotEmpty() || arp)
        DropdownMenu(open, { open = false }) {
            if (arp) { DropdownMenuItem({ Text("Arpeggiator") }, { open = false; vm.arpOpen = true; vm.patchOpen = false; vm.setArp(track) { it } }); if (missing.isNotEmpty()) HorizontalDivider() }
            if (Guests.here && track.freeHosted() != null) {
                Box(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) { Worlds(native) { native = it } }
                if (!native) { GuestItems(vm) { open = false }; return@DropdownMenu }
            }
            EffectKind.entries.forEach { kind -> val group = missing.filter { it.kind == kind }; if (group.isNotEmpty()) {
            Text(kind.label, Modifier.padding(start = 12.dp, top = 10.dp, bottom = 2.dp), style = MaterialTheme.typography.labelMedium, color = Studio.Dim)
            group.forEach { t -> DropdownMenuItem({ Text(t.label) }, { open = false; vm.effect = t; vm.arpOpen = false; vm.patchOpen = false; vm.setEffects(track.id) { it + newEffect(t) } }) }
            } }
        }
    }
}

/** The effects from other makers, in the menu that adds them. */
@Composable
private fun GuestItems(vm: DawViewModel, onClose: () -> Unit) {
    val found = rememberGuests(false); val scanning by Guests.scanning.collectAsState()
    found.take(20).forEach { f -> DropdownMenuItem({ Text(f.name) }, { onClose(); vm.addPlugin(f, false) }, trailingIcon = { Text(f.format.label, color = Studio.Dim, style = MaterialTheme.typography.labelMedium) }) }
    if (found.isEmpty()) DropdownMenuItem({ Text(if (scanning != null) "Looking…" else "None found yet") }, {}, enabled = false)
    HorizontalDivider()
    DropdownMenuItem({ Text("Search all and add more…") }, { onClose(); vm.pluginList = false })
}

@Composable
private fun ChainChip(e: EffectSlot, selected: Boolean, onSelect: () -> Unit, options: @Composable (Boolean, () -> Unit) -> Unit, onToggle: () -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    var menu by remember { mutableStateOf(false) }
    val tip = rememberTip("${e.label}: right-click for options"); val power = rememberTip(if (e.bypassed) "Turn it on" else "Turn it off")
    Row(
        Modifier.height(40.dp).clip(shape).background(if (e.bypassed) Color(0xFF333337) else Studio.Raised)
            .border(if (selected) 2.dp else 0.dp, if (selected) e.type.color else Color.Transparent, shape)
            .tip(tip, hold = false).holdable("Plug-in options", onHold = { menu = true }, onClick = onSelect).semantics { this.selected = selected },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        options(menu) { menu = false }
        Box(
            Modifier.size(40.dp).tip(power).clickable(onClick = onToggle).semantics { contentDescription = "${e.label} ${if (e.bypassed) "off" else "on"}" },
            contentAlignment = Alignment.Center,
        ) { TipBubble(power); TipBubble(tip); Icon(painterResource(R.drawable.ic_power), null, Modifier.size(18.dp), tint = if (e.bypassed) Studio.Dim else e.type.color) }
        Text(e.label, Modifier.padding(end = 12.dp), style = MaterialTheme.typography.labelLarge, color = if (e.bypassed) Studio.Dim else Studio.Text)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PluginPanel(vm: DawViewModel, track: Track, slot: EffectSlot) {
    val type = slot.type
    val value = { p: Int -> slot.values[p] ?: AudioController.range(type, p).default }
    val set = { p: Int, v: Float ->
        vm.setEffects(track.id, "fx${type.ordinal}.$p.") { l -> l.map { if (it.type == type) it.copy(values = it.values + (p to v)) else it } }
    }
    val move = { by: Int ->
        vm.setEffects(track.id) { l ->
            val i = l.indexOfFirst { it.type == type }; val j = (i + by).coerceIn(l.indices)
            l.toMutableList().apply { add(j, removeAt(i)) }
        }
    }
    val index = track.effects.indexOf(slot)
    Column(
        Modifier.fillMaxSize().padding(10.dp).clip(RoundedCornerShape(12.dp))
            .background(Brush.verticalGradient(listOf(type.color.copy(alpha = 0.28f), Color(0xFF26262A)), endY = 420f)).background(Color(0x33000000)),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 8.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            // Where there is little room, the chain above says which it is.
            BoxWithConstraints(Modifier.weight(1f)) { if (maxWidth > 150.dp) Text(slot.label, style = MaterialTheme.typography.titleMedium, color = Color.White, maxLines = 1) }
            SettingsMenu(vm, track, slot) { next -> vm.setEffects(track.id) { l -> l.map { if (it.type == type) next else it } } }
            AutoModeMenu(vm, track, 36.dp)
            StudioButton(R.drawable.ic_back, "Move earlier in the chain", { move(-1) }, enabled = index > 0, size = 36.dp)
            StudioButton(R.drawable.ic_forward, "Move later in the chain", { move(1) }, enabled = index < track.effects.lastIndex, size = 36.dp)
            StudioButton(R.drawable.ic_delete, "Remove ${slot.label}", { vm.effect = null; vm.setEffects(track.id) { l -> l.filter { it.type != type } } }, size = 36.dp)
        }
        slot.hosted?.let { GuestPanel(vm, track, slot, it); return@Column }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (type.reduces) Reduction(vm, track.slot, type)
            when (type) {
                // A band that automation moves stays under it.
                EffectType.Eq -> EqCurve(vm, track.slot, type.color, { vm.shown(track, type to it) }) { moved ->
                    val free = moved.filterKeys { !vm.automated(track, type to it) }
                    if (free.isNotEmpty()) vm.setEffects(track.id, "fx${type.ordinal}.curve.${moved.keys}") { l -> l.map { if (it.type == type) it.copy(values = it.values + free) else it } }
                }
                EffectType.Neural -> NeuralFiles(vm, track, slot)
                EffectType.Convolution -> RoomFile(vm, track, slot)
                EffectType.DynamicEq -> DynamicCurve(vm, track.slot, type.color) { vm.shown(track, type to it) }
                EffectType.MatchEq -> MatchPanel(vm, track, slot)
                EffectType.Compressor -> CompressorCurve(type.color, value)
                EffectType.Tuner -> TunerScreen(vm, track.slot, type.color, value(0))
                EffectType.Loudness -> LoudnessScreen(vm, track.slot, type.color, value(0))
                EffectType.PitchCorrect -> CorrectionScreen(vm, track.slot, type.color)
                EffectType.GraphicEq -> BandFaders(type, type.color, { vm.shown(track, type to it) }, { p, on -> vm.touchControl(track, type to p, on) }) { p, v -> vm.setControl(track, type to p, v, "fx${type.ordinal}.$p.${track.id}") }
                else -> {}
            }
            if (type != EffectType.GraphicEq) type.layout.forEach { group ->
                if (group.name.isNotEmpty()) { HorizontalDivider(color = Color(0x22FFFFFF)); Text(group.name, style = MaterialTheme.typography.labelLarge, color = type.color) }
                if (SidechainParam in group.params && type.keyed) Sidechain(vm, track, type, value(SidechainParam).roundToInt()) { set(SidechainParam, it.toFloat()) }
                val used = group.params.filter { type.uses(it, value) && !type.params[it].special }
                used.forEach { p -> type.params[p].choices?.let { choices ->
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(type.params[p].name, Modifier.width(76.dp).padding(top = 10.dp), style = MaterialTheme.typography.labelMedium, color = Studio.Dim)
                        FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        choices.forEachIndexed { i, c -> TextToggle(c, "${type.params[p].name} $c", value(p).roundToInt() == i, { set(p, i.toFloat()) }, active = type.color, height = 36.dp, tip = knobTip(type, p)) }
                        }
                    }
                } }
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    used.filter { type.params[it].choices == null }.forEach { p ->
                        val spec = type.params[p]
                        key(type, p) {
                            Knob(spec.name, value(p), AudioController.range(type, p), if (vm.automated(track, type to p)) "auto" else spec.format(if (vm.writing(track, type to p)) vm.shown(track, type to p) else value(p)),
                                { vm.setControl(track, type to p, it, "fx${type.ordinal}.$p.${track.id}") }, log = spec.log, color = type.color,
                                shown = { vm.shown(track, type to p).let { v -> if (spec.whole) v.roundToInt().toFloat() else v } }, onTouch = { vm.touchControl(track, type to p, it) }, tip = knobTip(type, p))
                        }
                    }
                }
            }
        }
    }
}

/** Settings to start from, for this plug-in alone. */
@Composable
private fun SettingsMenu(vm: DawViewModel, track: Track, slot: EffectSlot, onChoose: (EffectSlot) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf<Boolean?>(null) }
    val mine = vm.kept.settings.filter { it.slot.sameKind(slot) }
    // What it is connected to stays as it is.
    fun mine(s: EffectSlot) = s.copy(type = slot.type, bypassed = slot.bypassed, values = s.values + slot.connections)
    val presets = EffectPresets[slot.type].orEmpty()
    val current = presets.find { slot.with(it).values == slot.values }
    Box {
        TextToggle((mine.find { mine(it.slot) == slot }?.name ?: current?.name ?: "Settings") + " ▾", "${slot.label} settings", false, { open = true }, height = 36.dp, padding = 10.dp)
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem({ Text("Save these settings…") }, { open = false; naming = true })
            DropdownMenuItem({ Text("Copy to another track…") }, { open = false; moving = false })
            DropdownMenuItem({ Text("Move to another track…") }, { open = false; moving = true })
            HorizontalDivider()
            mine.forEach { s -> OwnItem(s.name, { vm.forgetSettings(s) }) { open = false; onChoose(mine(s.slot)) } }
            if (mine.isNotEmpty()) HorizontalDivider()
            DropdownMenuItem({ Text("Default") }, { open = false; onChoose(slot.with(null)) })
            presets.forEach { p -> DropdownMenuItem({ Text(p.name) }, { open = false; onChoose(slot.with(p)) }) }
        }
    }
    moving?.let { m -> PutEffectDialog(vm, track, slot.type, m) { moving = null } }
    if (naming) NameDialog("Save ${slot.label} settings", "", { naming = false }, "Save") { vm.saveSettings(it, slot) }
}

/** Something of the player's own in a menu, which can be forgotten. */
@Composable
internal fun OwnItem(name: String, onForget: () -> Unit, onClick: () -> Unit) =
    DropdownMenuItem({ Text(name) }, onClick, trailingIcon = { StudioButton(R.drawable.ic_delete, "Forget $name", onForget, size = 32.dp) })

/** Picks the track whose dry sound drives the plug-in, such as a kick ducking the bass, or a voice that a synthesizer speaks with. */
@Composable
private fun Sidechain(vm: DawViewModel, track: Track, type: EffectType, source: Int, onChange: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val from = vm.project.tracks.find { it.slot == source - 1 }
    val label = if (type == EffectType.Vocoder) "Voice from" else "Sidechain"; val none = if (type == EffectType.Vocoder) "This track" else "Off"
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, Modifier.width(76.dp), style = MaterialTheme.typography.labelMedium, color = Studio.Dim)
        Box {
            TextToggle(from?.name ?: none, "$label ${from?.name ?: none.lowercase()}", from != null, { open = true }, active = type.color, height = 36.dp)
            DropdownMenu(open, { open = false }) {
                DropdownMenuItem({ Text(none) }, { open = false; onChange(0) })
                vm.project.tracks.filter { it.id != track.id && it.instrument.hasAudio }.forEach { t -> DropdownMenuItem({ Text(t.name) }, { open = false; onChange(t.slot + 1) }) }
            }
        }
    }
}
