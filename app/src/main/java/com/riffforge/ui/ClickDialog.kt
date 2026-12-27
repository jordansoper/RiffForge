package com.riffforge.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.riffforge.model.ClickDivisions
import com.riffforge.model.ClickSound
import com.riffforge.ui.theme.Studio

/** How the metronome and the count-in sound. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ClickDialog(vm: DawViewModel, onClose: () -> Unit) {
    val c = vm.click
    @Composable fun Title(text: String) = Text(text, style = MaterialTheme.typography.labelMedium, color = Studio.Dim)
    @Composable fun <T> Choose(all: List<Pair<String, T>>, about: String, now: T, set: (T) -> Unit) =
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { all.forEach { (name, x) -> TextToggle(name, "$about: $name", x == now, { set(x) }, active = Studio.Click, height = 40.dp) } }
    AlertDialog(
        onClose, title = { Text("Metronome") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Title("Level: ${if (c.level > 0) "${gainText(c.level)} dB" else "off"}")
                MiniFader(c.level, Studio.Click, "Level of the metronome", { g -> vm.setClick { it.copy(level = g) } }, Modifier.fillMaxWidth())
                Title("Sound")
                Choose(ClickSound.entries.map { it.label to it }, "Sound", c.sound) { x -> vm.setClick { it.copy(sound = x) } }
                Title("Clicks to a beat")
                Choose(ClickDivisions, "Clicks", c.division) { x -> vm.setClick { it.copy(division = x) } }
                Check("First beat stands out", "Louder and higher than the others.", c.accent) { on -> vm.setClick { it.copy(accent = on) } }
                Check("Only while recording", "Silent when the song just plays.", c.onlyRecording) { on -> vm.setClick { it.copy(onlyRecording = on) } }
                Title("Count-in")
                Choose(listOf("1 bar" to 1, "2 bars" to 2, "4 bars" to 4), "Count-in", c.countBars) { x -> vm.setClick { it.copy(countBars = x) } }
            }
        },
        confirmButton = { TextButton(onClose) { Text("Close") } },
    )
}
