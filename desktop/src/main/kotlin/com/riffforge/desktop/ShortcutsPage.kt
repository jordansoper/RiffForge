package com.riffforge.desktop

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.riffforge.ui.SettingsSection
import com.riffforge.ui.TextToggle
import com.riffforge.ui.theme.Studio

/** Every command and its key. Click a key and press another to change it. */
@Composable
internal fun ShortcutsPage(keys: Shortcuts) {
    val map = keys.map
    DisposableEffect(Unit) { onDispose { keys.asking = null } }
    AlertDialog(
        { keys.page = false }, title = { Text("Keyboard shortcuts") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(keys.said ?: "Click a shortcut, then press the new keys. Esc leaves it as it was.", color = if (keys.said == null) Studio.Dim else Studio.Accent)
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Command.entries.groupBy { it.group }.forEach { (group, all) ->
                        SettingsSection(group) {
                            all.forEach { c ->
                                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                                    Text(c.label, Modifier.weight(1f), color = Studio.Text)
                                    val asking = keys.asking == c
                                    TextToggle(if (asking) "Press keys…" else map.text(c), "Shortcut for ${c.label}: ${map.text(c)}", asking, { keys.said = null; keys.asking = if (asking) null else c }, height = 32.dp, padding = 10.dp)
                                    if (map.changed(c)) TextToggle("Reset", "Reset ${c.label}", false, { keys.asking = null; map.reset(c) }, height = 32.dp)
                                    else if (map.chords(c).isNotEmpty()) TextToggle("Clear", "Clear ${c.label}", false, { keys.asking = null; map.clear(c) }, height = 32.dp)
                                }
                            }
                        }
                    }
                    SettingsSection("Mouse") { MouseList.forEach { (what, does) -> Row(Modifier.fillMaxWidth()) { Text(does, Modifier.weight(1f), color = Studio.Text); Text(what, color = Studio.Dim) } } }
                }
            }
        },
        confirmButton = { TextButton({ keys.page = false }) { Text("Close") } },
        dismissButton = { TextButton({ keys.asking = null; keys.said = "All shortcuts are back to the usual ones."; map.resetAll() }, enabled = map.anyChanged) { Text("Reset all") } },
    )
}
