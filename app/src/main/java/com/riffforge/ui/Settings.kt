package com.riffforge.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.riffforge.platform.PlatformSettings
import com.riffforge.platform.rememberHost
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.riffforge.ui.theme.Studio

private const val SourceAddress = "https://github.com/jordansoper/RiffForge"

/** The app's settings, one [SettingsSection] after another. */
@Composable
fun SettingsDialog(onClose: () -> Unit) {
    var licences by remember { mutableStateOf(false) }
    AlertDialog(
        onClose, title = { Text("Settings") },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) { PlatformSettings(); SettingsSection("About") { About { licences = true } } } },
        confirmButton = { TextButton(onClose) { Text("Close") } },
    )
    if (licences) LicencesDialog { licences = false }
}

@Composable
internal fun SettingsSection(title: String, content: @Composable ColumnScope.() -> Unit) = Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text(title, Modifier.semantics { heading() }, color = Studio.Accent, style = MaterialTheme.typography.titleSmall)
    content()
}

@Composable
private fun About(onLicences: () -> Unit) {
    val host = rememberHost()
    val links = LocalUriHandler.current
    Text("RiffForge", color = Studio.Text, style = MaterialTheme.typography.titleLarge)
    Text("A music studio for ${host.system}: MIDI and audio tracks, instruments, plug-ins and a mixer.", color = Studio.Dim)
    Fact("Version", host.version + if (host.version.startsWith("0.")) " (beta)" else "")
    host.facts.forEach { (name, value) -> Fact(name, value) }
    Fact("Licence", "MIT")
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        // Without a browser there is nothing to open it with.
        TextToggle("Source code", "Source code on GitHub", false, { runCatching { links.openUri(SourceAddress) } }, height = 40.dp)
        TextToggle("Open-source licences", "Open-source licences", false, onLicences, height = 40.dp)
    }
}

@Composable
private fun Fact(name: String, value: String) = Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
    Text(name, Modifier.width(88.dp), color = Studio.Dim)
    Text(value, Modifier.weight(1f), color = Studio.Text)
}
