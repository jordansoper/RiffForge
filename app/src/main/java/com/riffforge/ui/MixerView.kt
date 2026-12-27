package com.riffforge.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import com.riffforge.platform.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.riffforge.R
import com.riffforge.audio.ParamRange
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

private val PanRange = ParamRange(-1f, 1f, 0f)

@Composable
fun MixerView(vm: DawViewModel, onOpenPlugins: () -> Unit, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier.background(Studio.Window)) {
        // In a short pane the inserts list gives up its room to the faders.
        val inserts = maxHeight > 330.dp
        LazyRow(Modifier.fillMaxSize()) {  // of many strips only those in sight cost anything
            items(vm.project.lines(), { "line ${it.id}" }) { l ->
                if (l.track == null) FolderStrip(vm, l.stack!!, inserts) else Strip(vm, l.track, inserts, onOpenPlugins, l.stack)
            }
            items(vm.project.freeBuses, { "bus ${it.id}" }) { b -> Strip(vm, b, inserts, onOpenPlugins) }
            items(vm.project.groups.filter { it.vca }, { "group ${it.id}" }) { g -> GroupStrip(vm, g, inserts) }
            item("bus") { if (vm.project.buses.size < MaxBuses) Column(StripModifier.background(Studio.Panel).padding(4.dp), Arrangement.Center, Alignment.CenterHorizontally) {
                StudioButton(R.drawable.ic_add, "Add bus", { vm.edit { it.addBus() } })
                Text("Bus", style = MaterialTheme.typography.labelSmall, color = Studio.Dim)
            } }
            item("master") { Column(StripModifier.background(if (vm.trackId == MasterId) Color(0xFF4A4A50) else Color(0xFF323236)).clickable { vm.selectTrack(MasterId) }.padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Stereo Out", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(vertical = 8.dp))
                Inserts(vm, vm.project.master, onOpenPlugins, if (inserts) 96.dp else 26.dp)
                Fader(vm.project.masterGain, "Master volume", vm.live, intArrayOf(MasterSlot, MasterSlot + 1), Modifier.weight(1f), vm.automated(vm.project.master, null to VolumeParam),
                    shown = { vm.shown(vm.project.master, null to VolumeParam) }, onTouch = { vm.touchControl(vm.project.master, null to VolumeParam, it) }) { g -> vm.setControl(vm.project.master, null to VolumeParam, g, "master") }
                AutoModeMenu(vm, vm.project.master, 26.dp, Modifier.fillMaxWidth())
                Text("Master", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(vertical = 6.dp))
            } }
        }
    }
}

private val StripModifier = Modifier.width(92.dp).fillMaxHeight().padding(end = 1.dp)

@Composable
private fun Strip(vm: DawViewModel, t: Track, inserts: Boolean, onOpenPlugins: () -> Unit, stack: Stack? = null) {
    val selected = t.id == vm.trackId
    var menu by remember { mutableStateOf(false) }
    val tip = rememberTip("${t.name}: right-click for options")
    Column(
        StripModifier.background(if (selected) Color(0xFF424247) else Studio.Panel).tip(tip, hold = false).holdable("Channel options", onHold = { vm.selectTrack(t.id); menu = true }) { vm.selectTrack(t.id) }.padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (stack != null) StackMenu(vm, stack, menu) { menu = false } else TrackMenu(vm, t, menu) { menu = false }
        if (inserts) {
            if (t.instrument.hasAudio) Inserts(vm, t, onOpenPlugins, 112.dp)
            else Box(Modifier.height(112.dp)) { InsertSlot("MIDI ch ${t.midiOut.channel + 1}", t.midiOut.device != null) { vm.selectTrack(t.id); onOpenPlugins() } }
        }
        if (t.instrument.isTrack && t.instrument.hasAudio && vm.project.buses.isNotEmpty()) Routing(vm, t)
        if (inserts) vm.project.groupsOf(t.id).let { own ->
            if (own.isNotEmpty()) Box {
                var groups by remember { mutableStateOf(false) }
                InsertSlot(own.joinToString { it.name }, own.any { it.on }, groupColor(own[0]).copy(alpha = 0.45f), "${t.name} groups") { groups = true }
                GroupMenu(vm, t, groups) { groups = false }
            }
        }
        val pan = ((if (vm.writing(t, null to PanParam)) vm.shown(t, null to PanParam) else t.pan) * 100).roundToInt()
        Knob("Pan", t.pan, PanRange, if (vm.automated(t, null to PanParam)) "auto" else if (pan == 0) "C" else if (pan < 0) "L${-pan}" else "R$pan", { v ->
            vm.setControl(t, null to PanParam, if (abs(v) < 0.03f) 0f else v, "pan${t.id}")
        }, size = 36.dp, color = Studio.Play, shown = { vm.shown(t, null to PanParam) }, onTouch = { vm.touchControl(t, null to PanParam, it) })
        Fader(t.gain, "${t.name} volume", vm.live, intArrayOf(t.slot), Modifier.weight(1f), vm.automated(t, null to VolumeParam),
            shown = { vm.shown(t, null to VolumeParam) }, onTouch = { vm.touchControl(t, null to VolumeParam, it) }) { g -> vm.setControl(t, null to VolumeParam, g, "gain${t.id}") }
        AutoModeMenu(vm, t, 26.dp, Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (stack != null) StackMuteSolo(vm, stack) else MuteSolo(vm, t)
            if (stack == null && t.instrument == Instrument.Bus) StudioButton(R.drawable.ic_delete, "Delete ${t.name}", { vm.deleteTrack(t.id) }, size = 28.dp)
        }
        if (stack != null) StackName(vm, stack) else Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(5.dp)).background(Studio.track(t)).padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TipBubble(tip)
            Icon(painterResource(if (t.frozen != null) R.drawable.ic_freeze else t.instrument.icon), null, Modifier.size(14.dp), tint = Color.Black)
            Text(t.name, Modifier.padding(start = 4.dp), color = Color.Black, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun Inserts(vm: DawViewModel, t: Track, onOpenPlugins: () -> Unit, height: androidx.compose.ui.unit.Dp) =
    Column(Modifier.fillMaxWidth().height(height).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        t.arp?.let { InsertSlot("Arpeggiator", it.on) { vm.selectTrack(t.id); vm.arpOpen = true; vm.patchOpen = false; onOpenPlugins() } }
        t.effects.forEach { e -> key(e.type) {
            var menu by remember { mutableStateOf(false) }
            Box {
                InsertSlot(e.label, !e.bypassed, onHold = { menu = true }) { vm.selectTrack(t.id); vm.effect = e.type; vm.arpOpen = false; vm.patchOpen = false; onOpenPlugins() }
                EffectMenu(vm, t, e, menu) { menu = false }
            }
        } }
        if (t.effects.size < MaxInserts) InsertSlot("+ Insert", false) { vm.selectTrack(t.id); onOpenPlugins() }
    }

/** A folder stack's fader works on its tracks' own, so there is nothing to insert or pan. */
@Composable
private fun FolderStrip(vm: DawViewModel, s: Stack, inserts: Boolean) {
  var menu by remember { mutableStateOf(false) }
  Column(
    StripModifier.background(Color(0xFF2A2A2E)).holdable("Stack options", onHold = { menu = true }) {}.padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp),
) {
    StackMenu(vm, s, menu) { menu = false }
    if (inserts) Box(Modifier.height(112.dp), Alignment.Center) { Text(s.kind.label, style = MaterialTheme.typography.labelSmall, color = Studio.Dim) }
    Fader(s.gain, "${s.name} volume", vm.live, vm.project.members(s).map { it.slot }.toIntArray(), Modifier.weight(1f), false, joined = true, onTouch = { if (it) vm.learn.choose(MidiTarget(MidiDoes.StackGain, s.id)) }) { vm.setStackGain(s, it) }
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) { StackMuteSolo(vm, s) }
    StackName(vm, s)
}
}

/** The fader of a group works on its channels' own. */
@Composable
private fun GroupStrip(vm: DawViewModel, g: ChannelGroup, inserts: Boolean) {
    var editing by remember { mutableStateOf(false) }
    Column(
        StripModifier.background(Color(0xFF2B2833)).padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (inserts) Box(Modifier.height(112.dp), Alignment.Center) { Text("VCA", style = MaterialTheme.typography.labelSmall, color = Studio.Dim) }
        Fader(g.gain, "${g.name} volume", vm.live, g.members.mapNotNull { vm.project.track(it)?.slot }.toIntArray(), Modifier.weight(1f), false, joined = true,
            onTouch = { if (it) vm.learn.choose(MidiTarget(MidiDoes.GroupGain, g.id)) }) { vm.setGroupGain(g, it) }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextToggle("M", "Mute ${g.name}", g.muted, { vm.press(MidiTarget(MidiDoes.GroupMute, g.id)) }, active = Studio.Mute, height = 28.dp)
            TextToggle("S", "Solo ${g.name}", g.soloed, { vm.press(MidiTarget(MidiDoes.GroupSolo, g.id)) }, active = Studio.Solo, height = 28.dp)
        }
        val tip = rememberTip("Change the group")
        Box(Modifier.fillMaxWidth().tip(tip).clip(RoundedCornerShape(5.dp)).background(groupColor(g)).clickable { editing = true }.semantics { contentDescription = "Change ${g.name}" }.padding(4.dp)) {
            TipBubble(tip); Text(g.name, color = Color.Black, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    if (editing) GroupDialog(vm, g, null) { editing = false }
}

@Composable
private fun StackName(vm: DawViewModel, s: Stack) = Row(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(5.dp)).background(stackColor(vm.project, s).copy(alpha = 0.5f)), verticalAlignment = Alignment.CenterVertically,
) {
    Disclosure(vm, s, 26.dp)
    Text(s.name, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** Where the track goes, and how much of it is sent to each bus as well. */
@Composable
private fun Routing(vm: DawViewModel, t: Track) {
    var open by remember { mutableStateOf(false) }
    val buses = vm.project.buses
    val out = buses.find { it.slot == t.output }
    Box {
        InsertSlot(if (out != null) "→ ${out.name}" else if (t.sends.isNotEmpty()) "Sends ${t.sends.size}" else "Sends", out != null || t.sends.isNotEmpty()) { open = true }
        DropdownMenu(open, { open = false }) {
            Column(Modifier.padding(horizontal = 12.dp).width(220.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Send ${t.name} to", style = MaterialTheme.typography.labelMedium, color = Studio.Dim)
                buses.forEach { b ->
                    val level = t.sends[b.slot] ?: 0f
                    val before = b.slot in t.preSends
                    Text("${b.name}: ${if (level > 0) "${gainText(level)} dB" else "off"}", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) { MiniFader(level, Studio.track(b), "Send ${t.name} to ${b.name}", { g ->
                        vm.setTrack("send${b.slot}.", t.id) { it.copy(sends = if (g < 0.001f) it.sends - b.slot else it.sends + (b.slot to g)) }
                    }, Modifier.weight(1f))
                    TextToggle("Pre", "Send ${t.name} to ${b.name} before the fader", before, { vm.setTrack(null, t.id) { it.sendBefore(b.slot, !before) } }, height = 28.dp) }
                }
                if (t.preSends.isNotEmpty()) Hint("Pre: before the fader, so the track's volume and pan make no difference there. Mute still does.")
                Text("Main output", style = MaterialTheme.typography.labelMedium, color = Studio.Dim)
                (listOf<Track?>(null) + buses).forEach { b ->
                    TextToggle(b?.name ?: "Stereo Out", "Output ${b?.name ?: "Stereo Out"}", t.output == b?.slot, { vm.setTrack(null, t.id) { it.copy(output = b?.slot) } }, Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun InsertSlot(text: String, lit: Boolean, color: Color = Color(0xFF2F6FB5), description: String? = null, onHold: (() -> Unit)? = null, onClick: () -> Unit) {
  val tip = rememberTip(description ?: when { text == "+ Insert" -> "Add an effect"; text.startsWith("→") || text.startsWith("Sends") -> "Where the sound goes"; text.startsWith("MIDI ch") -> "Where the notes go"; onHold != null -> "$text: right-click for options"; else -> "Open $text" })
  Box(
    Modifier.fillMaxWidth().height(26.dp).tip(tip, hold = onHold == null).clip(RoundedCornerShape(5.dp)).background(if (lit) color else Color(0xFF48484D)).then(if (onHold == null) Modifier.clickable(onClick = onClick) else Modifier.holdable("Plug-in options", onHold = onHold, onClick = onClick)).semantics { if (description != null) contentDescription = description },
    contentAlignment = Alignment.Center,
) { TipBubble(tip); Text(text, style = MaterialTheme.typography.labelSmall, maxLines = 1, color = if (lit) Color.White else Studio.Dim) }
}

/** Has a meter for each of [channels], or one for the loudest of them if [joined]. */
@Composable
private fun Fader(gain: Float, description: String, live: LiveState, channels: IntArray, modifier: Modifier, automated: Boolean, joined: Boolean = false,
                  shown: () -> Float = { gain }, onTouch: (Boolean) -> Unit = {}, onChange: (Float) -> Unit) {
    val change by rememberUpdatedState(onChange)
    val current by rememberUpdatedState(shown)
    val touch by rememberUpdatedState(onTouch)
    val tip = rememberTip(tipFor(description))
    Column(modifier.tip(tip, hold = false), horizontalAlignment = Alignment.CenterHorizontally) {
        TipBubble(tip)
        Text(if (automated) "auto" else "${gainText(gain)} dB", style = MaterialTheme.typography.labelSmall, color = Studio.Dim)
        Canvas(
            Modifier.weight(1f).width(72.dp).semantics {
                contentDescription = description
                progressBarRangeInfo = ProgressBarRangeInfo(gainToFader(gain), 0f..1f)
                setProgress { touch(true); change(faderToGain(it)); touch(false); true }
            }.pointerInput(Unit) {
                awaitEachGesture {
                    // Relative movement: grabbing the fader never makes the level jump.
                    val down = awaitFirstDown(); down.consume()
                    touch(true)
                    var f = gainToFader(current())
                    try { drag(down.id) { it.consume(); f = (f - (it.position.y - it.previousPosition.y) / (size.height - 28.dp.toPx())).coerceIn(0f, 1f); change(faderToGain(f)) } } finally { touch(false) }
                }
            },
        ) {
            val cap = Size(30.dp.toPx(), 28.dp.toPx()); val x = 22.dp.toPx(); val run = size.height - cap.height
            val y = { f: Float -> cap.height / 2 + (1 - f) * run }
            drawRoundRect(Color(0xFF111113), Offset(x - 2.dp.toPx(), cap.height / 2), Size(4.dp.toPx(), run), CornerRadius(2.dp.toPx()))
            for (db in intArrayOf(3, 0, -6, -12, -24)) {
                val ty = y(gainToFader(Math.pow(10.0, db / 20.0).toFloat()))
                drawLine(if (db == 0) Studio.Dim else Color(0x55FFFFFF), Offset(2.dp.toPx(), ty), Offset(6.dp.toPx(), ty), 1.dp.toPx())
            }
            val top = y(gainToFader(shown())) - cap.height / 2
            drawRoundRect(Brush.verticalGradient(listOf(Color(0xFFE2E2E6), Color(0xFF9A9AA0)), top, top + cap.height), Offset(x - cap.width / 2, top), cap, CornerRadius(4.dp.toPx()))
            drawLine(Color(0xFF2A2A2D), Offset(x - cap.width / 2, top + cap.height / 2), Offset(x + cap.width / 2, top + cap.height / 2), 2.dp.toPx())

            live.meterTick  // subscribes this draw to meter updates
            val levels = channels.map { live.levels[it] }.let { l -> if (joined) listOf(l.maxOrNull() ?: 0f) else l }
            levels.forEachIndexed { i, level ->
                val w = 7.dp.toPx(); val mx = 48.dp.toPx() + i * (w + 2.dp.toPx())
                drawRect(Color(0xFF111113), Offset(mx, 0f), Size(w, size.height))
                val f = gainToFader(level)
                val h = f * size.height
                drawRect(
                    Brush.verticalGradient(0f to Studio.Record, 0.12f to Studio.Cycle, 0.35f to Studio.Play, 1f to Studio.Play, startY = 0f, endY = size.height),
                    Offset(mx, size.height - h), Size(w, max(0f, h)),
                )
            }
        }
    }
}
