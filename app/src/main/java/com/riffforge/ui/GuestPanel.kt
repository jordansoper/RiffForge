package com.riffforge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.riffforge.audio.GuestParam
import com.riffforge.audio.Guests
import com.riffforge.audio.Guests.knob
import com.riffforge.audio.ParamRange
import com.riffforge.model.*
import com.riffforge.platform.PluginPrograms
import com.riffforge.platform.rememberFolder
import com.riffforge.storage.FoundPlugin
import com.riffforge.storage.PluginList
import com.riffforge.ui.theme.Studio
import java.io.File
import kotlin.math.roundToInt

private val Whole = ParamRange(0f, 1f, 0f)
/** More than these are found by name. */
private const val MostShown = 60

/** RiffForge's own on the one hand, and those from other makers on the other, by what sets them apart on this device. */
internal val NativeName get() = if (PluginPrograms.emulated) "Native" else "Built in"
internal val GuestName get() = if (PluginPrograms.emulated) "Emulated (Windows)" else "Other makers"
private val AboutGuests get() = if (PluginPrograms.emulated) "Windows plug-ins, run by an emulator. They need more of the processor than native ones." else "Plug-ins that are installed on this computer."

/** Chooses between the two. */
@Composable
internal fun Worlds(native: Boolean, onChoose: (Boolean) -> Unit) = Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    TextToggle(NativeName, "Kind $NativeName", native, { onChoose(true) }, height = 36.dp, padding = 12.dp)
    TextToggle(GuestName, "Kind $GuestName", !native, { onChoose(false) }, height = 36.dp, padding = 12.dp, active = GuestColor)
}

internal val GuestColor = Color(0xFFFFB74D)

private fun PluginList.all() = files.flatMap { it.found }.distinctBy { Triple(it.format, it.id, it.name) }.sortedWith(compareBy({ it.name.lowercase() }, { it.format }))

/** Those that play, or the rest. Looks for new ones, but on a computer only once the player has asked for any: the first time takes long. */
@Composable
internal fun rememberGuests(plays: Boolean): List<FoundPlugin> {
    val list by Guests.list.collectAsState()
    LaunchedEffect(Unit) { if (PluginPrograms.emulated || list.scanned) Guests.scan() }
    return remember(list, plays) { list.all().filter { it.plays == plays } }
}

/** Some of them to choose from at once, the way to the rest, and what to do when there are none. An installer's windows are under any dialog, so [onLeave] closes this one. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GuestChoice(found: List<FoundPlugin>, plays: Boolean, chosen: (FoundPlugin) -> Boolean, onLeave: () -> Unit, onChoose: (FoundPlugin) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    val scanning by Guests.scanning.collectAsState(); val list by Guests.list.collectAsState()
    var all by remember { mutableStateOf(false) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        (if (all) found else found.filterIndexed { i, f -> i < FirstShown || chosen(f) }).forEach { f ->
            // Many come in more than one format.
            val label = if (found.count { it.name == f.name } > 1) "${f.name} · ${f.format.label}" else f.name
            key(f.format, f.id, f.name) { TextToggle(label, "Use ${f.name}, ${f.format.label}", chosen(f), { onChoose(f) }, height = 40.dp, padding = 12.dp, active = GuestColor) }
        }
        if (!all && found.size > FirstShown) TextToggle("All ${found.size}…", "Show all ${found.size}", false, { all = true }, height = 40.dp, padding = 12.dp)
        val manage = PluginPrograms.manage
        if (manage != null) TextToggle("Add or install…", "Add or install Windows plug-ins", false, { onLeave(); manage() }, height = 40.dp, padding = 12.dp)
        else if (!list.scanned) TextToggle("Look for them", "Look for plug-ins", false, { Guests.scan() }, height = 40.dp, padding = 12.dp)
    }
    Hint(if (scanning != null) "Looking… $scanning" else if (found.isEmpty() && list.scanned) "No ${if (plays) "instrument" else "effect"} is installed yet. $AboutGuests" else AboutGuests)
}
/** So many are shown before the player asks for all. */
private const val FirstShown = 12

/** For a track whose instrument is a plug-in, when it has none. */
@Composable
internal fun NoPlayer(vm: DawViewModel) = Column(Modifier.fillMaxSize().padding(24.dp), Arrangement.spacedBy(12.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
    if (Guests.here) {
        Text("A plug-in from another maker plays this track.", color = Studio.Dim)
        TextToggle("Choose an instrument…", "Choose a plug-in instrument", false, { vm.pluginList = true }, height = 44.dp, padding = 16.dp)
    } else Text("A plug-in for computers plays this track. It is silent here.", color = Studio.Dim)
}

/** A plug-in from another maker: whether it runs, sixteen of its parameters as knobs, and all of them by name. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColumnScope.GuestPanel(vm: DawViewModel, track: Track, slot: EffectSlot, h: Hosted) = Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(12.dp), Arrangement.spacedBy(12.dp)) {
    val about = listOf(h.maker, h.format.label, if (PluginPrograms.emulated) "Emulated" else "").filter { it.isNotBlank() }.joinToString(" · ")
    val live = Guests.live.collectAsState().value[Guests.Key(track.id, slot.type)]
    if (!Guests.here) { Away(about, h, "Plug-ins like this run on computers only."); return@Column }
    if (live == null) { Text(about, color = Studio.Dim); Text(if (track.frozen != null) "The track is frozen, so the plug-in rests. Unfreeze it to change this." else "Starting…", color = Studio.Text); return@Column }
    val status by live.status.collectAsState(); val why by live.why.collectAsState()
    val params by live.params.collectAsState(); val page by live.page.collectAsState(); val late by live.latency.collectAsState()
    when (status) {
        Guests.Status.Missing -> {
            Away(about, h, if (Guests.scanning.collectAsState().value != null) "Looking for it on this computer…" else "It is not on this computer.")
            TextToggle("Look again", "Look for ${h.name} again", false, { Guests.scan() }, height = 40.dp, padding = 12.dp); return@Column
        }
        Guests.Status.Stopped -> {
            Text(about, color = Studio.Dim)
            Text("It is not running. ${why.orEmpty()}".trim() + (if (h.plays) " The track is silent." else " Sound goes past it unchanged."), color = Studio.Text)
            TextToggle("Start it again", "Start ${h.name} again", false, { Guests.restart(live) }, height = 40.dp, padding = 12.dp); return@Column
        }
        else -> {}
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (page) TextToggle("Open its window", "Open the window of ${h.name}", false, { Guests.openPage(live) }, height = 40.dp, padding = 14.dp)
        Text(about + (if (status == Guests.Status.Starting) " · starting…" else "") + if (late > 0) " · $late samples late, which is made up for" else "", Modifier.weight(1f), color = Studio.Dim, style = MaterialTheme.typography.bodySmall)
    }
    val color = slot.type.color
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        h.knobs.forEachIndexed { i, k ->
            if (k == null) return@forEachIndexed
            val target = slot.type to i; val now = params.find { it.id == k.id }
            val own = slot.values[i] ?: now?.value?.toFloat() ?: 0f
            key(slot.type, i, k.id) {
                Knob(k.name, own, now?.let { ParamRange(0f, 1f, it.default.toFloat()) } ?: Whole, if (vm.automated(track, target)) "auto" else now?.text?.ifBlank { null } ?: "${(own * 100).roundToInt()} %",
                    { vm.setControl(track, target, it.stepped(k.steps), "fx${slot.type.ordinal}.$i.${track.id}") }, color = color,
                    shown = { if (vm.automated(track, target) || vm.writing(track, target)) vm.shown(track, target) else own }, onTouch = { vm.touchControl(track, target, it) }, tip = k.name)
            }
        }
    }
    if (params.isEmpty()) return@Column
    HorizontalDivider(color = Color(0x22FFFFFF))
    var search by remember(live) { mutableStateOf("") }
    val words = search.trim().split(' ')
    val found = params.filter { p -> words.all { p.name.contains(it, true) || p.group.contains(it, true) } }
    Text("All parameters", style = MaterialTheme.typography.labelLarge, color = color)
    if (params.size > 12) OutlinedTextField(search, { search = it.take(40) }, Modifier.fillMaxWidth(), placeholder = { Text("Search ${params.size} parameters") }, singleLine = true)
    found.take(MostShown).forEach { p -> key(p.id) { Parameter(vm, track, slot, h, live, p, color) } }
    if (found.size > MostShown) Hint("${found.size - MostShown} more. Search for them by name.")
    Hint("Knobs can be automated, moved by a MIDI controller and undone. What is changed here or in the plug-in’s own window is saved with the project, but Undo does not reach it.")
}

private fun Float.stepped(steps: Int) = if (steps > 0) (this * steps).roundToInt() / steps.toFloat() else this

@Composable
private fun Away(about: String, h: Hosted, why: String) {
    Text(about, color = Studio.Dim)
    Text("$why " + (if (h.plays) "The track is silent." else "Sound goes past it unchanged."), color = Studio.Text)
    Hint("Its settings are kept. To hear the track on another device, bounce it to audio where the plug-in runs.")
}

@Composable
private fun Parameter(vm: DawViewModel, t: Track, slot: EffectSlot, h: Hosted, live: Guests.Live, p: GuestParam, color: Color) {
    val knob = h.knobs.indexOfFirst { it?.id == p.id }
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(p.name, color = Studio.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            Text(listOf(p.group, p.text).filter { it.isNotBlank() }.joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall, color = Studio.Dim)
        }
        Slider(
            p.value.toFloat().coerceIn(0f, 1f),
            { v -> v.stepped(p.steps).let { if (knob >= 0) vm.setControl(t, slot.type to knob, it, "fx${slot.type.ordinal}.$knob.${t.id}") else Guests.turn(live, p.id, it) } },
            Modifier.weight(1.2f).semantics { contentDescription = "${p.name}, ${p.text}" }, colors = SliderDefaults.colors(thumbColor = color, activeTrackColor = color),
        )
        TextToggle("Knob", if (knob >= 0) "Take ${p.name} off the knobs" else "Give ${p.name} a knob", knob >= 0, {
            val free = (0 until HostedKnobs).firstOrNull { h.knobs.getOrNull(it) == null }
            if (knob >= 0) vm.setTrack(null, t.id) { it.withKnob(slot.type, knob, null) }
            else if (free == null) vm.message = "All $HostedKnobs knobs are in use. Take another parameter off first."
            else vm.setTrack(null, t.id) { it.withKnob(slot.type, free, p.knob) }
        }, active = color, height = 36.dp)
    }
}

/** The plug-ins from other makers on this computer: those that play, or the rest. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PluginBrowser(vm: DawViewModel, plays: Boolean, onClose: () -> Unit) {
    val list by Guests.list.collectAsState(); val scanning by Guests.scanning.collectAsState()
    var search by remember { mutableStateOf("") }
    var folders by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { Guests.scan() }  // it only looks into what is new
    val all = remember(list) { list.all() }
    val words = search.trim().split(' ')
    val found = all.filter { f -> f.plays == plays && words.all { "${f.name} ${f.maker} ${f.kind} ${f.format.label}".contains(it, true) } }
    val failed = list.files.filter { it.error != null }
    AlertDialog(
        onClose, modifier = Modifier.wideDialog(), properties = WideDialog, title = { Text(if (plays) "Instruments" else if (PluginPrograms.emulated) "Emulated effects" else "Effects from other makers") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (plays && vm.track?.instrument?.hasNotes == true) Worlds(false) { if (it) { onClose(); vm.browsing = true } }
                OutlinedTextField(search, { search = it.take(40) }, Modifier.fillMaxWidth(), placeholder = { Text("Search by name, maker or kind") }, singleLine = true)
                LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(found, { "${it.format} ${it.id} ${it.name}" }) { f -> PluginRow(f) { onClose(); vm.addPlugin(f, plays) } }
                }
                if (found.isEmpty() && scanning == null) Text(if (search.isNotBlank()) "None is called that." else if (PluginPrograms.manage != null) "None is installed yet." else "None was found on this computer. Install some, or choose the folder that they are in.", color = Studio.Dim)
                scanning?.let { Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Text("Looking… $it", color = Studio.Dim, maxLines = 1) } }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextToggle("Look again", "Look into every plug-in again", false, { Guests.scan(all = true) }, height = 36.dp, padding = 10.dp)
                    val manage = PluginPrograms.manage
                    if (manage != null) TextToggle("Add or install…", "Add or install Windows plug-ins", false, { onClose(); manage() }, height = 36.dp, padding = 10.dp)
                    else TextToggle("Folders…", "Folders of plug-ins", false, { folders = true }, height = 36.dp, padding = 10.dp)
                }
                if (failed.isNotEmpty()) Hint("${failed.size} could not be read: " + failed.take(4).joinToString("; ") { "${File(it.path).name} (${it.error})" } + if (failed.size > 4) "…" else "")
            }
        },
        confirmButton = { TextButton(onClose) { Text("Cancel") } },
    )
    if (folders) FoldersDialog(list.folders) { folders = false }
}

@Composable
private fun PluginRow(f: FoundPlugin, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Studio.Raised).clickable(role = Role.Button, onClick = onClick)
        .semantics(mergeDescendants = true) { contentDescription = "Use ${f.name}, ${f.format.label}" }.padding(horizontal = 12.dp, vertical = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) {
        Text(f.name, color = Studio.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(listOf(f.maker, f.kind).filter { it.isNotBlank() }.joinToString(" · "), color = Studio.Dim, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    Text(f.format.label, color = Studio.Dim, style = MaterialTheme.typography.labelMedium)
}

@Composable
private fun FoldersDialog(own: List<String>, onClose: () -> Unit) {
    val choose = rememberFolder { ref -> (ref as Any as? File)?.let { Guests.setFolders((own + it.path).distinct()) } }
    AlertDialog(
        onClose, title = { Text("Folders of plug-ins") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                PluginPrograms.formats.forEach { f -> PluginPrograms.folders(f).forEach { Text(it.path, color = Studio.Dim, style = MaterialTheme.typography.bodySmall) } }
                own.forEach { path ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(path, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Mark("✕", "Leave out $path", Studio.Text) { Guests.setFolders(own - path) }
                    }
                }
                TextToggle("Add a folder…", "Add a folder of plug-ins", false, choose, height = 40.dp, padding = 12.dp)
            }
        },
        confirmButton = { TextButton(onClose) { Text("Done") } },
    )
}
