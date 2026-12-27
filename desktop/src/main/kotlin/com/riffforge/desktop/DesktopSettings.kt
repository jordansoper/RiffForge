package com.riffforge.platform

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.riffforge.desktop.Command
import com.riffforge.desktop.Keymap
import com.riffforge.desktop.MouseList
import com.riffforge.desktop.chooseDevices
import com.riffforge.ui.SettingsSection
import com.riffforge.ui.TextToggle
import com.riffforge.ui.theme.Studio
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Settings that only this system has. */
@Composable
fun PlatformSettings() {
    val host = rememberHost(); val scope = rememberCoroutineScope()
    var devices by remember { mutableStateOf<Pair<List<String>, List<String>>?>(null) }
    LaunchedEffect(Unit) { devices = withContext(Dispatchers.IO) { NativeDesktop.devices(false).toList() to NativeDesktop.devices(true).toList() } }
    // Opening a device can take a while.
    fun set(key: String, value: String) { host.settings.put(key, value); scope.launch(Dispatchers.IO) { chooseDevices(host) } }
    SettingsSection("Audio") {
        val usual = "" to "System default"
        Choice("Output", host.settings.text("output", ""), listOf(usual) + devices?.first.orEmpty().distinct().map { it to it }) { set("output", it) }
        Choice("Input", host.settings.text("input", ""), listOf(usual) + devices?.second.orEmpty().distinct().map { it to it }) { set("input", it) }
        Choice("Buffer", host.settings.text("buffer", "0"), listOf("64", "128", "256", "512", "1024").map { (if (it == "256") "0" else it) to "$it samples, ${"%.1f".format(it.toInt() / 48.0)} ms" }) { set("buffer", it) }
        Text("A small buffer answers sooner. Use a larger one if the sound breaks up.", color = Studio.Dim, style = MaterialTheme.typography.bodySmall)
    }
    SettingsSection("Keys and mouse") {
        val map = remember { Keymap(host.settings) }
        Text("To change these, choose Keyboard Shortcuts in the Help menu.", color = Studio.Dim, style = MaterialTheme.typography.bodySmall)
        (Command.entries.map { map.text(it) to it.label } + MouseList).forEach { (keys, what) -> Row(Modifier.fillMaxWidth()) { Text(keys, Modifier.width(150.dp), color = Studio.Dim); Text(what, Modifier.weight(1f), color = Studio.Text) } }
    }
}

@Composable
private fun Choice(name: String, now: String, all: List<Pair<String, String>>, onChoose: (String) -> Unit) = Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    var open by remember { mutableStateOf(false) }
    var chosen by remember { mutableStateOf(now) }
    Text(name, Modifier.width(88.dp), color = Studio.Dim)
    Box {
        TextToggle(all.find { it.first == chosen }?.second ?: "$chosen (not connected)", name, false, { open = true }, height = 36.dp)
        DropdownMenu(open, { open = false }) { all.forEach { (id, label) -> DropdownMenuItem({ Text(label) }, { open = false; chosen = id; onChoose(id) }) } }
    }
}

/** Android has something of its own in the project menu. */
@Suppress("UNUSED_PARAMETER")
@Composable
fun PlatformMenu(close: () -> Unit) {}
