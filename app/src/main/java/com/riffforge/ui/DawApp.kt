package com.riffforge.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.window.core.layout.WindowSizeClass
import com.riffforge.ui.theme.Studio

@Composable
fun DawApp(vm: DawViewModel = viewModel()) {
    val window = currentWindowAdaptiveInfoV2().windowSizeClass
    // Split from Medium width, not Expanded: an unfolded inner screen can be under 840 dp in
    // one orientation. The height test keeps a folded phone in landscape single-pane.
    val split = window.isWidthAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_MEDIUM_LOWER_BOUND) &&
        window.isHeightAtLeastBreakpoint(WindowSizeClass.HEIGHT_DP_MEDIUM_LOWER_BOUND)
    val narrow = !window.isWidthAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_MEDIUM_LOWER_BOUND)

    LaunchedEffect(vm) { while (true) withFrameNanos { vm.live.poll(); vm.tick() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { if (vm.recording || vm.performing) vm.stop(); vm.saveNow() }
    val context = LocalContext.current
    LaunchedEffect(vm.message) { vm.message?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show(); vm.message = null } }

    Surface(Modifier.fillMaxSize(), color = Studio.Panel, contentColor = Studio.Text) {
        Column(Modifier.safeDrawingPadding()) {
            ControlBar(vm, compact = narrow)
            HorizontalDivider(color = Studio.Line)
            if (split) SplitWorkspace(vm) else SinglePane(vm)
        }
        Box(Modifier.fillMaxSize().safeDrawingPadding(), Alignment.BottomCenter) { DeletedBar(vm, Modifier.padding(bottom = 56.dp)) }
        if (vm.fading != null) FadeDialog(vm)
        RegionDialogs(vm)
        NoteDialogs(vm)
        ExportProgress(vm)
        if (vm.browsing) SoundBrowser(vm) { vm.browsing = false }
        if (vm.addingTrack) NewTrackDialog(vm) { vm.addingTrack = false }
    }
}

@Composable
private fun EditorPane(vm: DawViewModel, modifier: Modifier = Modifier) = Box(modifier) {
    when (vm.pane) {
        Pane.Roll -> PianoRoll(vm, Modifier.fillMaxSize())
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
    Column {
        if (vm.gridShown) LoopGrid(vm, compact = false, onOpenCell = { vm.pane = Pane.Roll }, modifier = Modifier.weight(top))
        else ArrangeView(vm, compact = false, onOpenRegion = { vm.pane = Pane.Roll }, modifier = Modifier.weight(top))
        Row(
            Modifier.fillMaxWidth().background(Studio.Panel).padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Pane.entries.forEach { p -> TextToggle(p.label, p.label, vm.pane == p, { vm.pane = p }, height = 36.dp) }
            Box(
                Modifier.weight(1f).height(36.dp).semantics { contentDescription = "Drag to resize the editor" }
                    .pointerInput(total) { detectVerticalDragGestures { c, dy -> c.consume(); top = (top + dy / total).coerceIn(0.2f, 0.75f) } },
                contentAlignment = Alignment.Center,
            ) { Box(Modifier.size(44.dp, 5.dp).background(Color(0xFF6A6A70), RoundedCornerShape(3.dp))) }
            Text(vm.track?.name.orEmpty() + (vm.cell?.let { c -> vm.project.scenes.find { it.id == c.scene }?.let { " · ${it.name}" } } ?: ""), style = MaterialTheme.typography.labelLarge, color = Studio.Dim, maxLines = 1)
        }
        EditorPane(vm, Modifier.weight(1f - top))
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
                TextToggle(p.label, p.label, !tracks && vm.pane == p, { vm.pane = p; vm.tracksShown = false }, Modifier.weight(1f), height = 44.dp, padding = 1.dp)
            }
        }
    }
}
