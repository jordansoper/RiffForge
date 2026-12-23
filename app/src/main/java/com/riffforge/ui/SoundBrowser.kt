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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.riffforge.model.*
import com.riffforge.ui.theme.Studio

/** Every ready-made sound, by family. A tap puts it on the selected track and plays a little of it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SoundBrowser(vm: DawViewModel, onClose: () -> Unit) {
    val track = vm.track?.takeIf { it.instrument.hasNotes && it.instrument.hasAudio }
    if (track == null) { LaunchedEffect(Unit) { onClose() }; return }
    var group by remember { mutableStateOf(track.instrument.group ?: SoundGroup.Guitars) }
    AlertDialog(
        onClose, title = { Text("Sound for ${track.name}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SoundGroup.entries.forEach { g -> TextToggle(g.label, "Sounds: ${g.label}", group == g, { group = g }, height = 36.dp, padding = 10.dp) }
                }
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(SoundLibrary.filter { it.group == group }, key = { it.name }) { s ->
                        SoundRow(s, s.instrument == track.instrument && s.effects == track.effects && s.synth == track.synth) { vm.useSound(s) }
                    }
                }
                Text("A sound replaces the track's instrument and plug-ins. Its notes stay.", color = Studio.Dim, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClose) { Text("Done") } },
        dismissButton = { TextButton({ vm.undo() }, enabled = vm.canUndo) { Text("Undo") } },
    )
}

@Composable
private fun SoundRow(s: Sound, on: Boolean, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(if (on) Studio.Accent else Studio.Raised)
        .clickable(role = Role.RadioButton, onClick = onClick).semantics { selected = on; contentDescription = "Use ${s.name}" }.padding(horizontal = 12.dp, vertical = 8.dp),
    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    val color = if (on) Color.Black else Studio.Text
    Icon(painterResource(s.instrument.icon), null, Modifier.size(22.dp), tint = color)
    Column(Modifier.weight(1f)) {
        Text(s.name, color = color, style = MaterialTheme.typography.bodyLarge)
        Text(
            if (s.effects.isEmpty()) "No plug-ins" else s.effects.joinToString(" → ") { it.type.label },
            color = if (on) Color.Black.copy(alpha = 0.7f) else Studio.Dim, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}
