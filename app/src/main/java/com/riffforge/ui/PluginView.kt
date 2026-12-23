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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.riffforge.R
import com.riffforge.audio.AudioController
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio
import kotlin.math.*

private val EffectType.color: Color
    get() = when (this) {
        EffectType.Gate -> Color(0xFF8E9BAA); EffectType.Compressor -> Color(0xFF55A7F0); EffectType.Overdrive -> Color(0xFF5FC46B)
        EffectType.Amp -> Color(0xFFE5703F); EffectType.Eq -> Color(0xFF4CC3C0); EffectType.Chorus -> Color(0xFF8D83F2)
        EffectType.Delay -> Color(0xFFD9A92F); EffectType.Reverb -> Color(0xFFC07BE0); EffectType.Neural -> Color(0xFFF0605A)
        EffectType.Limiter -> Color(0xFFFF8A65); EffectType.Multiband -> Color(0xFF4F9BE8); EffectType.DeEsser -> Color(0xFF7FB6D9)
        EffectType.Phaser -> Color(0xFFB48CF5); EffectType.Flanger -> Color(0xFF7C9CF7); EffectType.Tremolo -> Color(0xFFE88BB4)
        EffectType.Filter -> Color(0xFF63C7A2); EffectType.Crusher -> Color(0xFFE0605F); EffectType.Image -> Color(0xFF56C2DC)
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
                    ChainChip(e, !arp && !patch && e.type == slot?.type, { vm.effect = e.type; vm.arpOpen = false; vm.patchOpen = false }) {
                        vm.setEffects(track.id) { l -> l.map { if (it.type == e.type) it.copy(bypassed = !it.bypassed) else it } }
                    }
                }
            }
            AddEffect(vm, track)
        }
        if (patch) PatchPanel(vm, track) else if (arp) ArpPanel(vm, track) else if (slot == null) EmptyHint("No plug-ins yet. Add one with +, or pick a preset.") else PluginPanel(vm, track, slot)
    }
}

@Composable
private fun PresetMenu(vm: DawViewModel, track: Track) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextToggle("Presets", "Chain presets", false, { open = true }, height = 40.dp)
        DropdownMenu(open, { open = false }) {
            ChainPresets.filter { track.instrument in it.instruments }.forEach { p ->
                DropdownMenuItem({ Text(p.name) }, { open = false; vm.effect = null; vm.arpOpen = false; vm.setEffects(track.id) { p.effects } })
            }
        }
    }
}

@Composable
private fun AddEffect(vm: DawViewModel, track: Track) {
    var open by remember { mutableStateOf(false) }
    val missing = if (track.effects.size >= MaxInserts) emptyList() else EffectType.entries.filter { t -> track.effects.none { it.type == t } }
    val arp = track.instrument.hasNotes && track.arp == null
    Box {
        StudioButton(R.drawable.ic_add, "Add plug-in", { open = true }, enabled = missing.isNotEmpty() || arp)
        DropdownMenu(open, { open = false }) {
            if (arp) { DropdownMenuItem({ Text("Arpeggiator") }, { open = false; vm.arpOpen = true; vm.patchOpen = false; vm.setArp(track) { it } }); if (missing.isNotEmpty()) HorizontalDivider() }
            missing.forEach { t -> DropdownMenuItem({ Text(t.label) }, { open = false; vm.effect = t; vm.arpOpen = false; vm.patchOpen = false; vm.setEffects(track.id) { it + newEffect(t) } }) }
        }
    }
}

@Composable
private fun ChainChip(e: EffectSlot, selected: Boolean, onSelect: () -> Unit, onToggle: () -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    Row(
        Modifier.height(40.dp).clip(shape).background(if (e.bypassed) Color(0xFF333337) else Studio.Raised)
            .border(if (selected) 2.dp else 0.dp, if (selected) e.type.color else Color.Transparent, shape)
            .clickable(onClick = onSelect).semantics { this.selected = selected },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(40.dp).clickable(onClick = onToggle).semantics { contentDescription = "${e.type.label} ${if (e.bypassed) "off" else "on"}" },
            contentAlignment = Alignment.Center,
        ) { Icon(painterResource(R.drawable.ic_power), null, Modifier.size(18.dp), tint = if (e.bypassed) Studio.Dim else e.type.color) }
        Text(e.type.label, Modifier.padding(end = 12.dp), style = MaterialTheme.typography.labelLarge, color = if (e.bypassed) Studio.Dim else Studio.Text)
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
            Text(type.label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = Color.White)
            AutoModeMenu(vm, track, 36.dp)
            StudioButton(R.drawable.ic_back, "Move earlier in the chain", { move(-1) }, enabled = index > 0, size = 36.dp)
            StudioButton(R.drawable.ic_forward, "Move later in the chain", { move(1) }, enabled = index < track.effects.lastIndex, size = 36.dp)
            StudioButton(R.drawable.ic_delete, "Remove ${type.label}", { vm.effect = null; vm.setEffects(track.id) { l -> l.filter { it.type != type } } }, size = 36.dp)
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (type.reduces) Reduction(vm, track.slot, type)
            if (type == EffectType.Eq) EqCurve(type.color, value)
            if (type == EffectType.Neural) NeuralFiles(vm, track, slot)
            if (type == EffectType.Compressor) Sidechain(vm, track, value(SidechainParam).roundToInt()) { set(SidechainParam, it.toFloat()) }
            type.params.forEachIndexed { p, spec ->
                spec.choices?.let { choices ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                        Text(spec.name, Modifier.widthIn(min = 64.dp), style = MaterialTheme.typography.labelMedium, color = Studio.Dim)
                        choices.forEachIndexed { i, c -> TextToggle(c, "${spec.name} $c", value(p).roundToInt() == i, { set(p, i.toFloat()) }, active = type.color, height = 36.dp) }
                    }
                }
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                type.params.forEachIndexed { p, spec ->
                    if (spec.choices == null && !spec.special) key(type, p) {
                        Knob(spec.name, value(p), AudioController.range(type, p), if (vm.automated(track, type to p)) "auto" else spec.format(if (vm.writing(track, type to p)) vm.shown(track, type to p) else value(p)),
                            { vm.setControl(track, type to p, it, "fx${type.ordinal}.$p.${track.id}") }, log = spec.log, color = type.color,
                            shown = { vm.shown(track, type to p) }, onTouch = { vm.touchControl(track, type to p, it) })
                    }
                }
            }
        }
    }
}

/** How far the level is being turned down right now. */
@Composable
private fun Reduction(vm: DawViewModel, slot: Int, type: EffectType) {
    DisposableEffect(slot, type) { vm.live.watched = slot to type; onDispose { vm.live.watched = null } }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Reduction", Modifier.widthIn(min = 64.dp), style = MaterialTheme.typography.labelMedium, color = Studio.Dim)
        Canvas(Modifier.weight(1f).height(12.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFF101214)).semantics { contentDescription = "Gain reduction" }) {
            for (db in listOf(3, 6, 12)) drawLine(Color(0x44FFFFFF), Offset(size.width * db / 24, 0f), Offset(size.width * db / 24, size.height))
            drawRect(type.color, size = androidx.compose.ui.geometry.Size(size.width * (vm.live.reduction / 24).coerceIn(0f, 1f), size.height))
        }
        Text("%.1f dB".format(-vm.live.reduction).replace("-0.0", "0.0"), Modifier.width(60.dp), style = MaterialTheme.typography.labelMedium)
    }
}

/** Picks the track whose dry sound drives the compressor, such as a kick ducking the bass. */
@Composable
private fun Sidechain(vm: DawViewModel, track: Track, source: Int, onChange: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val from = vm.project.tracks.find { it.slot == source - 1 }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Sidechain", Modifier.widthIn(min = 64.dp), style = MaterialTheme.typography.labelMedium, color = Studio.Dim)
        Box {
            TextToggle(from?.name ?: "Off", "Sidechain ${from?.name ?: "off"}", from != null, { open = true }, active = EffectType.Compressor.color, height = 36.dp)
            DropdownMenu(open, { open = false }) {
                DropdownMenuItem({ Text("Off") }, { open = false; onChange(0) })
                vm.project.tracks.filter { it.id != track.id && it.instrument.hasAudio }.forEach { t -> DropdownMenuItem({ Text(t.name) }, { open = false; onChange(t.slot + 1) }) }
            }
        }
    }
}

/** Combined response of the EQ. Frequencies and widths mirror FxRack::update in cpp/core/Fx.cpp. */
@Composable
private fun EqCurve(color: Color, value: (Int) -> Float) {
    val v = List(8, value)
    Canvas(Modifier.fillMaxWidth().height(120.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF101214)).semantics { contentDescription = "EQ curve" }) {
        val x = { hz: Double -> (ln(hz / 20) / ln(1000.0) * size.width).toFloat() }
        val y = { db: Double -> (size.height / 2 - db / 24 * size.height / 2).toFloat() }
        listOf(50.0, 100.0, 200.0, 500.0, 1000.0, 2000.0, 5000.0, 10000.0).forEach { drawLine(Color(0x22FFFFFF), Offset(x(it), 0f), Offset(x(it), size.height)) }
        listOf(-12.0, 0.0, 12.0).forEach { drawLine(Color(if (it == 0.0) 0x55FFFFFF else 0x22FFFFFF), Offset(0f, y(it)), Offset(size.width, y(it))) }
        val line = Path(); val steps = 160
        for (i in 0..steps) {
            val hz = 20 * 1000.0.pow(i.toDouble() / steps)
            val db = cutDb(v[0] / hz) + cutDb(hz / v[7]) + shelfDb(hz / 110, v[1]) + peakDb(hz / v[2], v[3]) + peakDb(hz / v[4], v[5]) + shelfDb(7000 / hz, v[6])
            val at = Offset(size.width * i / steps, y(db).coerceIn(-10f, size.height + 10f))
            if (i == 0) line.moveTo(at.x, at.y) else line.lineTo(at.x, at.y)
        }
        val fill = Path().apply { addPath(line); lineTo(size.width, y(0.0)); lineTo(0f, y(0.0)); close() }
        drawPath(fill, color.copy(alpha = 0.25f))
        drawPath(line, color, style = Stroke(2.dp.toPx()))
    }
}

// Analogue prototypes of the engine's biquads, as gain in dB at a frequency ratio.
private fun cutDb(ratio: Double) = -10 * log10(1 + ratio.pow(4))
private fun peakDb(r: Double, db: Float): Double {
    val a = 10.0.pow(db / 40.0); val re = 1 - r * r
    return 10 * log10((re * re + (a * r).pow(2)) / (re * re + (r / a).pow(2)))
}
private fun shelfDb(r: Double, db: Float): Double {  // low shelf; pass the inverse ratio for a high shelf
    val a = 10.0.pow(db / 40.0); val k = sqrt(2 * a) * r
    val num = (a - r * r).pow(2) + k * k; val den = (1 - a * r * r).pow(2) + k * k
    return 10 * log10(a * a * num / den)
}
