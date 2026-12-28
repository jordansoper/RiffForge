package com.riffforge.ui

import com.riffforge.platform.*
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import androidx.lifecycle.viewmodel.compose.viewModel
import com.riffforge.ui.theme.Studio

@Composable
fun DawApp(host: Host = rememberHost(), vm: DawViewModel = viewModel { DawViewModel(host) }) {
    val window = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.let { it.width.toDp() to it.height.toDp() } }
    // Split from Medium width, not Expanded: an unfolded inner screen can be under 840 dp in
    // one orientation. The height test keeps a folded phone in landscape single-pane.
    val split = window.first >= 600.dp && window.second >= 480.dp
    val narrow = window.first < 600.dp

    LaunchedEffect(vm) { while (true) withFrameNanos { vm.live.poll(); vm.tick() } }
    OnLeave { if (vm.recording || vm.performing || vm.cellTake != null) vm.stop(); vm.saveNow(); vm.copyOut() }
    WhileShown(vm::meet, vm::part)
    // While it is open too, but not over the sound.
    LaunchedEffect(vm) { while (true) { if (!vm.live.playing && !vm.recording && !vm.busy) vm.copyOut(); delay(300_000) } }
    val toast = rememberToast()
    LaunchedEffect(vm.message) { vm.message?.let { toast(it); vm.message = null } }

    Surface(Modifier.fillMaxSize(), color = Studio.Panel, contentColor = Studio.Text) {
        Column(Modifier.safeDrawingPadding()) {
            ControlBar(vm, compact = narrow, roomy = window.first >= 720.dp)
            LearnBar(vm)  // not over anything, as everything can be touched
            HorizontalDivider(color = Studio.Line)
            CompositionLocalProvider(LocalRoomy provides (window.first >= 720.dp)) { if (split) SplitWorkspace(vm) else SinglePane(vm) }
        }
        Box(Modifier.fillMaxSize().safeDrawingPadding(), Alignment.BottomCenter) { DeletedBar(vm, Modifier.padding(bottom = 56.dp)) }
        if (vm.fading != null) FadeDialog(vm)
        RegionDialogs(vm)
        NoteDialogs(vm)
        ExportProgress(vm)
        FilingProgress(vm)
        LogicReport(vm)
        ShareDialogs(vm)
        if (vm.browsing) SoundBrowser(vm) { vm.browsing = false }
        vm.pluginList?.let { PluginBrowser(vm, it) { vm.pluginList = null } }
        vm.loops?.let { CompositionLocalProvider(LocalRoomy provides (window.first >= 720.dp)) { LoopBrowser(vm, it) } }
        if (vm.addingTrack) NewTrackDialog(vm) { vm.addingTrack = false; vm.addingInto = null }
    }
}

/** Kits have beats where other instruments have chords. */
private fun Pane.name(vm: DawViewModel) = if (this == Pane.Chords && vm.track?.instrument?.isKit == true) "Beats" else label

@Composable
private fun EditorPane(vm: DawViewModel, modifier: Modifier = Modifier) = Box(modifier) {
    when (vm.pane) {
        Pane.Roll -> PianoRoll(vm, Modifier.fillMaxSize())
        Pane.Chords -> if (vm.track?.instrument?.isKit == true) BeatsPane(vm, vm.track!!, Modifier.fillMaxSize()) else ChordsPane(vm, Modifier.fillMaxSize())
        Pane.Tab -> TabEditor(vm, Modifier.fillMaxSize())
        Pane.Play -> PlaySurface(vm, Modifier.fillMaxSize())
        Pane.Mixer -> MixerView(vm, { vm.pane = Pane.Plugins }, Modifier.fillMaxSize())
        Pane.Plugins -> PluginView(vm, Modifier.fillMaxSize())
    }
}

@Composable
private fun SplitWorkspace(vm: DawViewModel) = BoxWithConstraints(Modifier.fillMaxSize()) {
    var top by rememberSaveable { mutableFloatStateOf(0.44f) }
    val total = constraints.maxHeight.toFloat()
    val strings = vm.track?.takeIf { it.instrument.isStringed && vm.pane == Pane.Play && LocalRoomy.current }
    Column {
        if (vm.gridShown) LoopGrid(vm, compact = false, onOpenCell = { vm.pane = Pane.Roll }, modifier = Modifier.weight(top))
        else ArrangeView(vm, compact = false, onOpenRegion = { vm.pane = Pane.Roll }, modifier = Modifier.weight(top))
        Row(
            Modifier.fillMaxWidth().background(Studio.Panel).padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Pane.entries.forEach { p -> TextToggle(p.name(vm), p.name(vm), vm.pane == p, { vm.pane = p }, height = 36.dp, about = "${p.name(vm)} page") }
            Box(
                Modifier.weight(1f).height(36.dp).semantics { contentDescription = "Drag to resize the editor" }
                    .pointerInput(total) { detectVerticalDragGestures { c, dy -> c.consume(); top = (top + dy / total).coerceIn(0.2f, 0.75f) } },
                contentAlignment = Alignment.Center,
            ) { Box(Modifier.size(44.dp, 5.dp).background(Color(0xFF6A6A70), RoundedCornerShape(3.dp))) }
            val name = vm.track?.name.orEmpty() + (vm.cell?.let { c -> vm.project.scenes.find { it.id == c.scene }?.let { " · ${it.name}" } } ?: "")
            if (strings != null) { PlayModes(vm, strings); SetupMenu(vm, strings, name) }
            else Text(name, style = MaterialTheme.typography.labelLarge, color = Studio.Dim, maxLines = 1)
        }
        CompositionLocalProvider(LocalToolsAbove provides (strings != null)) { EditorPane(vm, Modifier.weight(1f - top)) }
    }
}

@Composable
private fun SinglePane(vm: DawViewModel) {
    val tracks = vm.tracksShown
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f)) {
            if (tracks && vm.gridShown) LoopGrid(vm, compact = true, onOpenCell = { vm.pane = Pane.Roll; vm.tracksShown = false }, modifier = Modifier.fillMaxSize())
            else if (tracks) ArrangeView(vm, compact = true, onOpenRegion = { vm.pane = Pane.Roll; vm.tracksShown = false }, modifier = Modifier.fillMaxSize())
            else EditorPane(vm, Modifier.fillMaxSize())
        }
        HorizontalDivider(color = Studio.Line)
        Row(Modifier.fillMaxWidth().background(Studio.Panel).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextToggle(if (vm.gridShown) "Loops" else "Tracks", if (vm.gridShown) "Show Live Loops" else "Tracks", tracks, { vm.tracksShown = true }, Modifier.weight(1f), height = 44.dp, padding = 1.dp)
            Pane.entries.forEach { p ->
                TextToggle(p.name(vm), p.name(vm), !tracks && vm.pane == p, { vm.pane = p; vm.tracksShown = false }, Modifier.weight(1f), height = 44.dp, padding = 1.dp, about = "${p.name(vm)} page")
            }
        }
    }
}
