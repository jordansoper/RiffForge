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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.riffforge.R
import com.riffforge.platform.timeAgo
import com.riffforge.storage.Version
import com.riffforge.ui.theme.Studio
import java.text.DateFormat
import java.util.Date

private fun many(n: Int, what: String) = "$n $what${if (n == 1) "" else "s"}"
private fun Version.date(): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(at))

/** What the project was like before, to go back to. */
@Composable
fun VersionsDialog(vm: DawViewModel, onClose: () -> Unit) {
    var naming by remember { mutableStateOf(false) }
    var chosen by remember { mutableStateOf<Version?>(null) }
    LaunchedEffect(Unit) { vm.listVersions() }
    AlertDialog(
        onClose, title = { Text("Versions") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TextToggle("Save this version…", "Save this version", false, { naming = true }, height = 40.dp)
                Hint("While you work, a version is also kept every ten minutes. The last 20 of those stay, and one a day before that.")
                LazyColumn(Modifier.heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(vm.versions, { it.at }) { v ->
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Studio.Panel).clickable { chosen = v }.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(v.label ?: v.date(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${timeAgo(v.at)} · ${many(v.tracks, "track")}, ${many(v.regions, "region")}", style = MaterialTheme.typography.bodySmall, color = Studio.Dim)
                            }
                            StudioButton(R.drawable.ic_delete, "Delete the version ${v.label ?: v.date()}", { vm.deleteVersion(v) }, size = 36.dp)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClose) { Text("Close") } },
    )
    if (naming) NameDialog("Save this version", "", { naming = false }, "Save") { vm.saveVersion(it) }
    chosen?.let { v ->
        AlertDialog(
            { chosen = null }, title = { Text(v.label ?: v.date()) },
            text = { Text("Going back makes the project what it was ${timeAgo(v.at).replaceFirstChar { it.lowercase() }}. What it is now is kept as a version. Or open the old one as a project of its own.") },
            confirmButton = { TextButton({ chosen = null; onClose(); vm.goBackTo(v) }) { Text("Go back") } },
            dismissButton = { Row {
                TextButton({ chosen = null }) { Text("Cancel") }
                TextButton({ chosen = null; onClose(); vm.openVersion(v, "${vm.project.name}, ${v.label ?: v.date()}".take(60)) }) { Text("Open as a copy") }
            } },
        )
    }
}
