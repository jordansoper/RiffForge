package com.riffforge.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.riffforge.audio.ParamRange
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio
import kotlin.math.roundToInt

private val Amount = ParamRange(0f, 1f, 0.4f)

/** What a session player is told: how, how busy and how hard to play. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SessionEditor(vm: DawViewModel, track: Track, region: Region, session: Session, modifier: Modifier = Modifier) {
    val player = track.instrument.player ?: return
    val color = Studio.track(track)
    val set = { key: String?, f: (Session) -> Session -> vm.edit(key?.let { "$it${region.id}" }) { p -> p.updateRegion(region.id) { r -> r.copy(session = r.session?.let(f)) } } }
    Column(modifier.fillMaxSize().background(Studio.Window).verticalScroll(rememberScrollState()).padding(12.dp), Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(player.label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            TextToggle("New take", "Play it differently", false, { set(null) { it.copy(take = it.take + 1) } }, height = 40.dp, padding = 12.dp)
            NotesButton(vm)
            ConvertMenu(vm, region)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Style.entries.forEach { s -> TextToggle(s.label, "Style ${s.label}", session.style == s, { set(null) { it.copy(style = s, swing = s.swing) } }, active = color, height = 40.dp, padding = 12.dp) }
        }
        FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(20.dp), Arrangement.spacedBy(14.dp)) {
            FeelPad(session.complexity, session.intensity, color) { c, i -> set("feel") { it.copy(complexity = c, intensity = i) } }
            Column(Modifier.widthIn(max = 440.dp), Arrangement.spacedBy(12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (player == Player.Drummer) Knob("Fills", session.fills, Amount, percent(session.fills), { v -> set("fills") { it.copy(fills = v) } }, color = color)
                    if (player == Player.Drummer && session.follow != null) Knob("Kick lock", session.lock, Amount.copy(default = 1f), percent(session.lock), { v -> set("lock") { it.copy(lock = v) } }, color = color)
                    Knob("Swing", session.swing, Amount.copy(default = session.style.swing), percent(session.swing), { v -> set("swing") { it.copy(swing = v) } }, color = color)
                    Knob("Humanize", session.human, Amount.copy(default = 0.5f), percent(session.human), { v -> set("human") { it.copy(human = v) } }, color = color)
                }
                when (player) {
                    Player.Drummer -> {
                        Chips("Backbeat") { Backbeat.entries.forEach { b -> TextToggle(b.label, "${b.label} backbeat", session.backbeat == b, { set(null) { it.copy(backbeat = b) } }, active = color, height = 36.dp) } }
                        Chips("Plays") { DrumPart.entries.forEach { d -> TextToggle(d.label, "${d.label} plays", d !in session.resting, { set(null) { it.copy(resting = if (d in it.resting) it.resting - d else it.resting + d) } }, active = color, height = 36.dp) } }
                        Chips("Keeps time on") { Lead.entries.forEach { l -> TextToggle(l.label, "Keeps time on ${l.label}", session.lead == l, { set(null) { it.copy(lead = l) } }, active = color, height = 36.dp) } }
                        Chips("Cymbals play") { Pulse.entries.forEach { p -> TextToggle(p.label, "${p.label} on cymbals", session.pulse == p, { set(null) { it.copy(pulse = p) } }, active = color, height = 36.dp) } }
                    }
                    Player.Bassist -> Chips("Octave") { listOf(0 to "Low", 1 to "High").forEach { (o, n) -> TextToggle(n, "$n octave", session.octave.coerceIn(0, 1) == o, { set(null) { it.copy(octave = o) } }, active = color, height = 36.dp) } }
                    Player.Keyboardist -> {
                        Chips("Right hand") { Hands.entries.forEach { h -> TextToggle(h.label, h.label, session.hands == h, { set(null) { it.copy(hands = h) } }, active = color, height = 36.dp) } }
                        Chips("Left hand") { TextToggle(if (session.leftHand) "Bass notes" else "Off", "Left hand", session.leftHand, { set(null) { it.copy(leftHand = !it.leftHand) } }, active = color, height = 36.dp) }
                        Chips("Octave") { listOf(-1 to "Low", 0 to "Middle", 1 to "High").forEach { (o, n) -> TextToggle(n, "$n octave", session.octave == o, { set(null) { it.copy(octave = o) } }, active = color, height = 36.dp) } }
                    }
                }
                Chips(if (player == Player.Drummer) "Kick follows" else "Rhythm follows") {
                    val others = vm.project.tracks.filter { t -> t.id != track.id && t.instrument.isTrack && t.regions.none { it.session?.follow == track.id } }
                    Choice("Follow the rhythm of", vm.project.track(session.follow)?.name ?: "Its own feel", listOf<Pair<String, Long?>>("Its own feel" to null) + others.map { it.name to it.id }) { f -> set(null) { it.copy(follow = f) } }
                }
            }
        }
        val listening = vm.project.track(session.follow)?.sounding?.any { r -> r.clip?.let { it.file !in session.heard && it.file !in vm.unknowable } == true } == true
        Text(
            if (listening) "Listening to ${vm.project.track(session.follow)?.name}…" else if (player == Player.Drummer) "Fills land before new sections, at the end of the region and every few bars." else if (vm.project.chords.isEmpty()) "Playing on C until the chord track has chords. Show it from the project menu." else "Follows the chord track.",
            style = MaterialTheme.typography.bodySmall, color = Studio.Dim,
        )
    }
}

private fun percent(v: Float) = "${(v * 100).roundToInt()} %"

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Chips(title: String, content: @Composable FlowRowScope.() -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Text(title, style = MaterialTheme.typography.labelMedium, color = Studio.Dim)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp), content = content)
}

@Composable
fun ConvertMenu(vm: DawViewModel, region: Region) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextToggle("Convert ▾", "Convert this region", false, { open = true }, height = 40.dp, padding = 12.dp)
        DropdownMenu(open, { open = false }) { ConvertItems(vm, region) { open = false } }
    }
}

@Composable
fun ConvertItems(vm: DawViewModel, region: Region, close: () -> Unit) {
    DropdownMenuItem({ Text("Convert to MIDI region") }, { close(); vm.edit { it.toMidiRegion(region.id) } })
    if (region.session != null || region.motion != null) DropdownMenuItem({ Text("Convert to pattern region") }, {
        close()
        val pattern = region.toPattern()
        if (pattern == null) vm.message = "A pattern holds up to $MaxSteps steps. Split or shorten the region first."
        else vm.edit { p -> p.updateRegion(region.id) { it.copy(session = null, motion = null, pattern = pattern) } }
    })
}

/** Across is simple to complex, up is soft to loud. */
@Composable
private fun FeelPad(complexity: Float, intensity: Float, color: Color, onChange: (Float, Float) -> Unit) {
    val change by rememberUpdatedState(onChange)
    Column(Modifier.width(230.dp), Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) { listOf("Loud", "").forEach { Text(it, style = MaterialTheme.typography.labelSmall, color = Studio.Dim) } }
        Canvas(
            Modifier.fillMaxWidth().height(170.dp).clip(RoundedCornerShape(10.dp)).background(Studio.Lcd)
                .semantics {
                    contentDescription = "Complexity ${percent(complexity)}, intensity ${percent(intensity)}"
                    val step = { c: Float, i: Float -> { change((complexity + c).coerceIn(0f, 1f), (intensity + i).coerceIn(0f, 1f)); true } }
                    customActions = listOf(CustomAccessibilityAction("More complex", step(0.1f, 0f)), CustomAccessibilityAction("Simpler", step(-0.1f, 0f)), CustomAccessibilityAction("Louder", step(0f, 0.1f)), CustomAccessibilityAction("Softer", step(0f, -0.1f)))
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val to = { at: Offset -> change((at.x / size.width).coerceIn(0f, 1f), (1 - at.y / size.height).coerceIn(0f, 1f)) }
                        val down = awaitFirstDown(); down.consume(); to(down.position)
                        drag(down.id) { it.consume(); to(it.position) }
                    }
                },
        ) {
            for (i in 1..3) {
                drawLine(Color(0x22FFFFFF), Offset(size.width * i / 4, 0f), Offset(size.width * i / 4, size.height))
                drawLine(Color(0x22FFFFFF), Offset(0f, size.height * i / 4), Offset(size.width, size.height * i / 4))
            }
            val r = 13.dp.toPx()
            val at = Offset((complexity * size.width).coerceIn(r, size.width - r), ((1 - intensity) * size.height).coerceIn(r, size.height - r))
            drawRect(color.copy(alpha = 0.16f), Offset(0f, at.y), Size(at.x, size.height - at.y))
            drawCircle(color, r, at); drawCircle(Color.White, r, at, style = Stroke(2.dp.toPx()))
        }
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) { listOf("Soft · simple", "Complex").forEach { Text(it, style = MaterialTheme.typography.labelSmall, color = Studio.Dim) } }
    }
}
