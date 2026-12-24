package com.riffforge.ui

import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.riffforge.ui.theme.Studio

private const val SourceAddress = "https://github.com/jordansoper/RiffForge"

/** The app's settings, one [Section] after another. */
@Composable
fun SettingsDialog(onClose: () -> Unit) {
    var licences by remember { mutableStateOf(false) }
    AlertDialog(
        onClose, title = { Text("Settings") },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) { Section("About") { About { licences = true } } } },
        confirmButton = { TextButton(onClose) { Text("Close") } },
    )
    if (licences) LicencesDialog { licences = false }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) = Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text(title, Modifier.semantics { heading() }, color = Studio.Accent, style = MaterialTheme.typography.titleSmall)
    content()
}

@Composable
private fun About(onLicences: () -> Unit) {
    val context = LocalContext.current
    val links = LocalUriHandler.current
    val app = remember { context.packageManager.getPackageInfo(context.packageName, 0) }
    Text("RiffForge", color = Studio.Text, style = MaterialTheme.typography.titleLarge)
    Text("A music studio for Android: MIDI and audio tracks, instruments, plug-ins and a mixer.", color = Studio.Dim)
    Fact("Version", app.versionName.orEmpty() + if (app.versionName.orEmpty().startsWith("0.")) " (beta)" else "")
    Fact("Build", "${app.longVersionCode}")
    Fact("Android", Build.VERSION.RELEASE)
    Fact("Device", "${Build.MANUFACTURER} ${Build.MODEL}")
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
