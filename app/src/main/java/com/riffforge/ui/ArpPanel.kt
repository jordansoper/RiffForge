package com.riffforge.ui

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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import com.riffforge.platform.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.riffforge.R
import com.riffforge.audio.ParamRange
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio
import kotlin.math.roundToInt

internal val ArpColor = Color(0xFFF2B84B)
private val GateRange = ParamRange(5f, 100f, 80f)
private val SwingRange = ParamRange(50f, 75f, 50f)

@Composable
internal fun ArpChip(vm: DawViewModel, t: Track, selected: Boolean) {
    val arp = t.arp ?: return
    val shape = RoundedCornerShape(8.dp)
    Row(
        Modifier.height(40.dp).clip(shape).background(if (arp.on) Studio.Raised else Color(0xFF333337))
            .border(if (selected) 2.dp else 0.dp, if (selected) ArpColor else Color.Transparent, shape)
            .clickable { vm.arpOpen = true; vm.patchOpen = false }.semantics { this.selected = selected },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val tip = rememberTip(if (arp.on) "Turn it off" else "Turn it on")
        Box(Modifier.size(40.dp).tip(tip).clickable { vm.setArp(t) { it.copy(on = !it.on) } }.semantics { contentDescription = "Arpeggiator ${if (arp.on) "on" else "off"}" }, Alignment.Center) {
            TipBubble(tip); Icon(painterResource(R.drawable.ic_power), null, Modifier.size(18.dp), tint = if (arp.on) ArpColor else Studio.Dim)
        }
        Text("Arpeggiator", Modifier.padding(end = 12.dp), style = MaterialTheme.typography.labelLarge, color = if (arp.on) Studio.Text else Studio.Dim)
    }
}

/** Beside the keys: on and off, adding one the first time. */
@Composable
internal fun ArpButton(vm: DawViewModel, t: Track) {
    val on = t.arp?.on == true
    TextToggle("Arp", "Arpeggiator", on, { vm.setArp(t) { a -> if (t.arp == null) a else a.copy(on = !a.on) } }, height = 36.dp, active = ArpColor)
    if (on && t.instrument.hasAudio) TextToggle("Latch", "Latch", t.arp.latch, { vm.setArp(t) { it.copy(latch = !it.latch) } }, height = 36.dp, active = ArpColor)
}

@Composable
internal fun ArpPanel(vm: DawViewModel, t: Track) {
    val arp = t.arp ?: return
    Column(
        Modifier.fillMaxSize().padding(10.dp).clip(RoundedCornerShape(12.dp))
            .background(Brush.verticalGradient(listOf(ArpColor.copy(alpha = 0.28f), Color(0xFF26262A)), endY = 420f)).background(Color(0x33000000)),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 8.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Arpeggiator", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = Color.White)
            StudioButton(R.drawable.ic_delete, "Remove Arpeggiator", { vm.arpOpen = false; vm.setTrack(null, t.id) { it.copy(arp = null) } }, size = 36.dp)
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(10.dp)) { ArpControls(vm, t, arp) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ArpControls(vm: DawViewModel, t: Track, arp: Arpeggiator) = Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
        Name("Rate")
        ArpRate.entries.forEach { r -> TextToggle(r.label, "Rate ${r.label}", arp.rate == r, { vm.setArp(t) { it.copy(rate = r) } }, active = ArpColor, height = 36.dp) }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
        Name("Order")
        ArpOrder.entries.forEach { o -> TextToggle(o.label, "Order ${o.label}", arp.order == o, { vm.setArp(t) { it.copy(order = o) } }, active = ArpColor, height = 36.dp) }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
        Name("Octaves")
        (1..4).forEach { n -> TextToggle("$n", "Octaves $n", arp.octaves == n, { vm.setArp(t) { it.copy(octaves = n) } }, active = ArpColor, height = 36.dp) }
        if (t.instrument.hasAudio) TextToggle("Latch", "Latch", arp.latch, { vm.setArp(t) { it.copy(latch = !it.latch) } }, Modifier.padding(start = 12.dp), active = ArpColor, height = 36.dp)
    }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Knob("Note length", arp.gate.toFloat(), GateRange, "${arp.gate} %", { v -> vm.setArp(t, "arpGate") { it.copy(gate = v.roundToInt()) } }, color = ArpColor)
        Knob("Swing", arp.swing.toFloat(), SwingRange, "${arp.swing} %", { v -> vm.setArp(t, "arpSwing") { it.copy(swing = v.roundToInt()) } }, color = ArpColor)
    }
    TextToggle("Write notes into regions", "Write notes into regions", false, { vm.writeArpeggio(t.id) }, height = 40.dp, padding = 14.dp)
    Text(
        "Regions keep the chords you play, and this is added as they sound." + if (t.instrument.hasAudio) " Latch keeps chords played by hand going until the next one." else " Keys played by hand go to the device as they are.",
        color = Studio.Dim, style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun Name(text: String) = Text(text, Modifier.widthIn(min = 64.dp), style = MaterialTheme.typography.labelMedium, color = Studio.Dim)
