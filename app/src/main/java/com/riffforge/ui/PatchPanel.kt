package com.riffforge.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.riffforge.R
import com.riffforge.audio.AudioController
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio
import kotlin.math.pow
import kotlin.math.roundToInt

internal val SynthColor = Color(0xFF6FC3E8)

/** Everything a synthesizer or sampler track can be set to, in sections. */
@Composable
internal fun PatchPanel(vm: DawViewModel, t: Track) {
    Column(
        Modifier.fillMaxSize().padding(10.dp).clip(RoundedCornerShape(12.dp))
            .background(Brush.verticalGradient(listOf(SynthColor.copy(alpha = 0.28f), Color(0xFF26262A)), endY = 420f)).background(Color(0x33000000)),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 8.dp, top = 6.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            Text(t.instrument.label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (t.instrument == Instrument.Synth) PatchMenu(vm, t)
            AutoModeMenu(vm, t, 36.dp)
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val columns = if (maxWidth >= 680.dp) 2 else 1
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(10.dp), Arrangement.spacedBy(10.dp)) {
                if (t.instrument == Instrument.Sampler) SamplerZones(vm, t)
                SynthSections.filter { t.synthParams(it).isNotEmpty() }.chunked(columns).forEach { row ->
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
                        row.forEach { s -> key(s.name) { Section(vm, t, s, Modifier.weight(1f)) } }
                        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Section(vm: DawViewModel, t: Track, s: SynthSection, modifier: Modifier) {
    val params = t.synthParams(s)
    val value = { p: SynthParam -> t.synth[p] ?: AudioController.range(p).default }
    Column(modifier.clip(RoundedCornerShape(10.dp)).background(Color(0x40000000)).padding(10.dp), Arrangement.spacedBy(8.dp)) {
        Text(s.name, style = MaterialTheme.typography.labelLarge, color = SynthColor)
        if (SynthParam.Table in params) WaveShape(value(SynthParam.Table).roundToInt(), vm.shown(t, SynthParam.Position.target))
        if (SynthParam.Attack in params) Envelope(value(SynthParam.Attack), value(SynthParam.Decay), value(SynthParam.Sustain), value(SynthParam.Release))
        if (SynthParam.FilterAttack in params) Envelope(value(SynthParam.FilterAttack), value(SynthParam.FilterDecay), value(SynthParam.FilterSustain), value(SynthParam.FilterRelease))
        params.filter { it.spec.choices != null }.forEach { p ->
            Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
                Text(p.spec.name, Modifier.widthIn(min = 52.dp), style = MaterialTheme.typography.labelMedium, color = Studio.Dim)
                p.spec.choices!!.forEachIndexed { i, c ->
                    TextToggle(c, "${s.name} ${p.spec.name} $c", value(p).roundToInt() == i, { vm.edit { it.withControl(t.id, p.target, i.toFloat()) } }, active = SynthColor, height = 34.dp, tip = knobTip(p.spec.name, s.name))
                }
            }
        }
        FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), Arrangement.spacedBy(10.dp)) {
            params.filter { it.spec.choices == null }.forEach { p ->
                key(t.id, p) {
                    val target = p.target
                    Knob(p.spec.name, value(p), AudioController.range(p), if (vm.automated(t, target)) "auto" else p.spec.format(if (vm.writing(t, target)) vm.shown(t, target) else value(p)),
                        { vm.setControl(t, target, it, "synth${p.ordinal}.${t.id}") }, log = p.spec.log, color = SynthColor, size = 46.dp,
                        shown = { vm.shown(t, target) }, onTouch = { vm.touchControl(t, target, it) }, tip = knobTip(p.spec.name, s.name))
                }
            }
        }
    }
}

/** What a track's sound can be set to as it is now. */
internal fun Track.synthParams(s: SynthSection) = instrument.synthParams(s) { synth[it] ?: AudioController.range(it).default }

/** One cycle of the wavetable, where it is set to be. */
@Composable
private fun WaveShape(table: Int, position: Float) {
    val wave = remember(table, position) { FloatArray(256).also { AudioController.wavetable(table, position / 100, it) } }
    Canvas(Modifier.fillMaxWidth().height(72.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFF101214)).semantics { contentDescription = "Shape of the wave" }) {
        drawLine(Color(0x33FFFFFF), Offset(0f, size.height / 2), Offset(size.width, size.height / 2))
        val top = maxOf(1f, wave.maxOf { kotlin.math.abs(it) })
        val path = Path().apply { wave.forEachIndexed { i, v -> val x = size.width * i / (wave.size - 1); val y = size.height * (0.5f - 0.44f * v / top); if (i == 0) moveTo(x, y) else lineTo(x, y) } }
        drawPath(path, SynthColor, style = Stroke(2.dp.toPx()))
    }
}

/** Its shape, with longer times drawn longer, though not in proportion. */
@Composable
private fun Envelope(attack: Float, decay: Float, sustain: Float, release: Float) =
    Canvas(Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFF101214)).semantics { contentDescription = "Envelope shape" }) {
        val wide = { ms: Float -> (ms / 20000f).coerceIn(0f, 1f).pow(0.3f) * size.width * 0.3f }
        val y = { v: Float -> size.height - 4.dp.toPx() - v * (size.height - 8.dp.toPx()) }
        val level = sustain / 100
        val a = wide(attack); val d = a + wide(decay); val r = maxOf(d, size.width * 0.7f)
        val path = Path().apply {
            moveTo(0f, y(0f)); lineTo(a, y(1f)); quadraticTo(a + (d - a) * 0.25f, y(level), d, y(level)); lineTo(r, y(level))
            quadraticTo(r + wide(release) * 0.25f, y(0f), r + wide(release), y(0f))
        }
        drawLine(Color(0x33FFFFFF), Offset(r, 0f), Offset(r, size.height))
        drawPath(path, SynthColor, style = Stroke(2.dp.toPx()))
    }

@Composable
private fun PatchMenu(vm: DawViewModel, t: Track) {
    var open by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    val name = SynthPatches.find { it.values == t.synth }?.name ?: vm.patches.find { it.values == t.synth }?.name ?: if (t.synth.isEmpty()) "Plain saw" else "Edited"
    Box {
        TextToggle(name, "Patch: $name", false, { open = true }, height = 36.dp)
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem({ Text("Save patch…") }, { open = false; naming = true })
            HorizontalDivider()
            vm.patches.forEach { p ->
                DropdownMenuItem({ Text(p.name) }, { open = false; vm.usePatch(t, p.values) }, trailingIcon = { StudioButton(R.drawable.ic_delete, "Forget ${p.name}", { vm.forgetPatch(p) }, size = 32.dp) })
            }
            if (vm.patches.isNotEmpty()) HorizontalDivider()
            DropdownMenuItem({ Text("Plain saw") }, { open = false; vm.usePatch(t, emptyMap()) })
            SynthPatches.forEach { p -> DropdownMenuItem({ Text(p.name) }, { open = false; vm.usePatch(t, p.values) }) }
        }
    }
    if (naming) NameDialog("Save patch", "", { naming = false }, "Save") { vm.savePatch(it, t) }
}
