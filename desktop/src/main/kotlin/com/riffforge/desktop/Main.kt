package com.riffforge.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.decodeToImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.MenuBar
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import androidx.lifecycle.viewmodel.compose.viewModel
import com.riffforge.audio.AudioController
import com.riffforge.platform.Host
import com.riffforge.platform.NativeDesktop
import com.riffforge.platform.leaving
import com.riffforge.platform.logError
import com.riffforge.platform.toast
import com.riffforge.ui.DawApp
import com.riffforge.ui.DawViewModel
import com.riffforge.ui.LocalShortcut
import com.riffforge.ui.theme.RiffForgeTheme
import com.riffforge.ui.theme.Studio
import kotlinx.coroutines.delay
import java.awt.Dimension
import java.io.File
import java.io.RandomAccessFile
import javax.swing.JOptionPane
import kotlin.system.exitProcess

/** Held for as long as the app runs, so that two of them do not write the same projects. */
private var lock: Any? = null

fun main() {
    System.setProperty("apple.awt.application.name", "RiffForge")
    System.setProperty("apple.laf.useScreenMenuBar", "true")
    System.setProperty("apple.awt.application.appearance", "NSAppearanceNameDarkAqua")
    val host = Host.instance
    val file = RandomAccessFile(File(host.files, "open"), "rw")
    lock = runCatching { file.channel.tryLock() }.getOrNull()
    if (lock == null) { JOptionPane.showMessageDialog(null, "RiffForge is already open."); exitProcess(0) }
    host.cache.listFiles()?.forEach { it.delete() }  // left by a crash
    chooseDevices(host)
    AudioController.start()
    application(exitProcessOnExit = false) {
        val icon = remember { Host::class.java.getResourceAsStream("/icon.png")!!.use { BitmapPainter(it.readAllBytes().decodeToImageBitmap()) } }
        val state = rememberWindowState(WindowPlacement.Floating, position = WindowPosition(Alignment.Center), size = DpSize(1360.dp, 860.dp))
        var keys by remember { mutableStateOf<Shortcuts?>(null) }
        Window(
            { leaving.toList().forEach { f -> runCatching(f).onFailure { logError("Closing", it) } }; exitApplication() }, state, title = "RiffForge", icon = icon,
            onPreviewKeyEvent = { keys?.first(it) == true }, onKeyEvent = { keys?.last(it) == true },
        ) {
            LaunchedEffect(Unit) { window.minimumSize = Dimension(400, 560) }
            keys?.let { HelpMenu(it) }
            Desktop(host) { keys = it }
        }
    }
    AudioController.stop()
    Thread.sleep(150)  // for the last note to be let go of
    exitProcess(0)
}

/** The keys are only written beside the items: [Shortcuts] is what listens for them, and must not hear them twice. */
@Composable
private fun FrameWindowScope.HelpMenu(keys: Shortcuts) = MenuBar {
    Menu("Help", mnemonic = 'H') {
        Item("Keyboard Shortcuts…", onClick = keys::showPage)
        CheckboxItem("Musical Typing Keyboard   ${keys.map.text(Command.Typing)}", keys.piano, onCheckedChange = { keys.togglePiano() })
    }
}

/** Uses the devices chosen in the settings. */
internal fun chooseDevices(host: Host) = host.settings.run { NativeDesktop.choose(text("output", ""), text("input", ""), text("buffer", "0").toIntOrNull() ?: 0) }

/** The app as it is on a phone, with what a computer adds. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun Desktop(host: Host, vm: DawViewModel = viewModel { DawViewModel(host) }, onKeys: (Shortcuts) -> Unit) {
    val keys = remember(vm) { Shortcuts(vm, Keymap(host.settings)).also(onKeys) }
    val usual = LocalViewConfiguration.current
    // A mouse is steadier than a finger.
    val steady = remember(usual) { object : ViewConfiguration by usual { override val touchSlop get() = usual.touchSlop / 6 } }
    CompositionLocalProvider(LocalViewConfiguration provides steady, LocalShortcut provides keys.map::forControl) {
        // While a name is being typed its letters are not commands.
        InterceptPlatformTextInput({ request, next -> keys.typing = true; try { next.startInputMethod(request) } finally { keys.typing = false } }) {
            RiffForgeTheme {
                Column {
                    Box(Modifier.weight(1f)) {
                        DawApp(host, vm)
                        Toast(Modifier.align(Alignment.BottomCenter))
                    }
                    if (keys.piano) TypingKeyboard(vm, keys)
                }
                if (keys.page) ShortcutsPage(keys)
            }
        }
    }
}

@Composable
private fun Note(text: String, modifier: Modifier) = Text(
    text, modifier.padding(16.dp).background(Studio.Raised, RoundedCornerShape(10.dp)).padding(horizontal = 16.dp, vertical = 10.dp).semantics { liveRegion = LiveRegionMode.Polite }, color = Studio.Text,
)

@Composable
private fun Toast(modifier: Modifier) {
    val text by toast.collectAsState()
    LaunchedEffect(text) { if (text != null) { delay(3500); toast.value = null } }
    text?.let { Note(it, modifier.padding(bottom = 48.dp)) }
}
