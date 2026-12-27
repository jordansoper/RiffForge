package com.riffforge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import com.riffforge.platform.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.riffforge.audio.Guests
import com.riffforge.model.*
import com.riffforge.storage.SoundShelf
import com.riffforge.storage.portable
import com.riffforge.ui.theme.Studio

/** Sounds with a mark by them, and those the player made. The rest go by family. */
private const val Favourites = "★ Favourites"
private const val Mine = "My sounds"

/** Whether every word of [search] is in what a sound is called or made of. */
internal fun Sound.fits(search: String): Boolean {
    val text = "$name ${instrument.label} ${group.label} ${effects.joinToString(" ") { it.label }}"
    return search.split(' ').all { text.contains(it, ignoreCase = true) }
}

/** Every sound: by family, by name, or the player's own and favourite ones. A tap puts it on the selected track and plays a little of it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SoundBrowser(vm: DawViewModel, onClose: () -> Unit) {
    val track = vm.track?.takeIf { it.instrument.hasNotes && it.instrument.hasAudio }
    if (track == null) { LaunchedEffect(Unit) { onClose() }; return }
    var group by remember { mutableStateOf((track.instrument.group ?: SoundGroup.Guitars).label) }
    var search by remember { mutableStateOf("") }
    var naming by remember { mutableStateOf(false) }
    val shelf = vm.kept
    // Each with the name it has among the favourites.
    val own = shelf.sounds.map { SoundShelf.Own + it.name to it.sound }
    val all = own + SoundLibrary.map { it.name to it }
    val words = search.trim()
    val shown = when {
        words.isNotEmpty() -> all.filter { it.second.fits(words) }
        group == Favourites -> all.filter { it.first in shelf.favourites }
        group == Mine -> own
        else -> SoundLibrary.filter { it.group.label == group }.map { it.name to it }
    }
    AlertDialog(
        onClose, modifier = Modifier.wideDialog(), properties = WideDialog, title = { Text("Sound for ${track.name}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(search, { search = it.take(40) }, Modifier.fillMaxWidth(), placeholder = { Text("Search all sounds") }, singleLine = true,
                    trailingIcon = if (search.isEmpty()) null else { { TextButton({ search = "" }) { Text("Clear") } } })
                if (Guests.here) TextToggle("Plug-in instruments…", "Instruments from other makers", false, { onClose(); vm.pluginList = true }, height = 36.dp, padding = 10.dp)
                if (words.isEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    (listOf(Favourites, Mine) + SoundGroup.entries.map { it.label }).forEach { g -> TextToggle(g, "Sounds: ${g.removePrefix("★ ")}", group == g, { group = g }, height = 36.dp, padding = 10.dp) }
                }
                LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(shown, key = { it.first }) { (key, s) ->
                        SoundRow(
                            s, s.instrument == track.instrument && s.effects == track.effects.map { it.portable() } && s.synth == track.synth, key in shelf.favourites, { vm.toggleFavourite(key) },
                            shelf.sounds.find { SoundShelf.Own + it.name == key }?.let { mine -> { vm.forgetSound(mine) } },
                        ) { vm.useSound(s) }
                    }
                }
                if (shown.isEmpty()) Text(
                    if (words.isNotEmpty()) "No sound is called that." else if (group == Mine) "Sounds you save are listed here, in every project." else "Tap ☆ beside a sound to keep it here.",
                    color = Studio.Dim,
                )
                // A sampler's sound is in its recordings, which belong to the project.
                if (track.instrument != Instrument.Sampler) TextToggle("Save this sound…", "Save the sound of ${track.name}", false, { naming = true }, height = 36.dp, padding = 10.dp)
                Text("A sound replaces the track's instrument and plug-ins. Its notes stay.", color = Studio.Dim, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClose) { Text("Done") } },
        dismissButton = { TextButton({ vm.undo() }, enabled = vm.canUndo) { Text("Undo") } },
    )
    if (naming) NameDialog("Save this sound", track.name, { naming = false }, "Save") { vm.saveSound(it, track); search = ""; group = Mine }
}

@Composable
private fun SoundRow(s: Sound, on: Boolean, favourite: Boolean, onFavourite: () -> Unit, onForget: (() -> Unit)?, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(if (on) Studio.Accent else Studio.Raised)
        .clickable(role = Role.RadioButton, onClick = onClick).semantics { selected = on; contentDescription = "Use ${s.name}" }.padding(start = 12.dp, end = 4.dp),
    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    val color = if (on) Color.Black else Studio.Text
    Icon(painterResource(s.instrument.icon), null, Modifier.size(22.dp), tint = color)
    Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
        Text(s.name, color = color, style = MaterialTheme.typography.bodyLarge)
        Text(
            if (s.effects.isEmpty()) "No plug-ins" else s.effects.joinToString(" → ") { it.label },
            color = if (on) Color.Black.copy(alpha = 0.7f) else Studio.Dim, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
    Row {
        if (onForget != null) Mark("✕", "Forget ${s.name}", color, onForget)
        Mark(if (favourite) "★" else "☆", if (favourite) "Remove ${s.name} from favourites" else "Add ${s.name} to favourites", if (favourite && !on) Studio.Cycle else color, onFavourite)
    }
}

@Composable
internal fun Mark(sign: String, about: String, color: Color, onClick: () -> Unit) {
  val tip = rememberTip(about)
  Box(
    Modifier.size(44.dp).tip(tip).clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = about }, Alignment.Center,
) { TipBubble(tip); Text(sign, color = color, style = MaterialTheme.typography.titleMedium) }
}
