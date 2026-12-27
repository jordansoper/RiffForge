package com.riffforge.platform

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.riffforge.ui.TextToggle
import com.riffforge.ui.theme.Studio
import kotlinx.coroutines.delay
import java.io.File
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** The windows of Windows programs. They float over RiffForge, where Windows has them. */
internal object WineScreen {
    /** One of them. All of it is in Windows' pixels. */
    class Window(val hwnd: Int) {
        var left by mutableIntStateOf(0); var top by mutableIntStateOf(0); var width by mutableIntStateOf(1); var height by mutableIntStateOf(1)
        internal var laidX = 0; internal var laidY = 0  // where it was last laid out, which is what touches go by
        /** What is in it. Two take turns, as one of them is being drawn. */
        var picture by mutableStateOf<Bitmap?>(null)
        private var other: Bitmap? = null
        private var had = 0L
        fun take(screen: Long, at: Int, surface: Int, drawn: Int) {
            val now = surface.toLong() shl 32 or (drawn.toLong() and 0xffffffff)
            if (now == had && picture?.let { it.width == width && it.height == height } == true) return
            val into = other?.takeIf { it.width == width && it.height == height } ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            if (!NativeScreen.copy(screen, at, into)) return
            other = picture; picture = into; had = now
        }
    }

    var width = 1280; private set
    var height = 800; private set
    val windows = mutableStateListOf<Window>()  // the farthest first
    /** Windows waits for text. */
    var typing by mutableStateOf(false); private set
    private var handle = 0L
    private var folder: File? = null
    val path get() = folder?.path

    /** Before any Windows program starts, as they ask only once. */
    fun begin(c: Context) {
        val m = c.resources.displayMetrics
        val a = max(m.widthPixels, m.heightPixels) / m.density; val b = min(m.widthPixels, m.heightPixels) / m.density
        // As large as in the rest of the app, but plug-ins need some room.
        val more = max(1f, 720 / b)
        width = (a * more).roundToInt() and 1.inv(); height = (b * more).roundToInt() and 1.inv()
        val f = File(c.noBackupFilesDir, "screen").apply { deleteRecursively(); mkdirs() }
        loadEngine()  // this comes before anything else that needs it
        handle = NativeScreen.open(f.path, width, height)
        if (handle != 0L) folder = f
    }

    private val seen = IntArray(64 * 8)
    private var last = -1
    private var looks = 0
    /** Gets what has changed. Says whether there is anything to see. */
    fun look(): Boolean {
        if (handle == 0L) return false
        val now = NativeScreen.changes(handle)
        if (now == last && ++looks % 30 != 0) return windows.isNotEmpty()  // a program that was stopped does not say so
        last = now
        val n = NativeScreen.read(handle, seen)
        val next = (0 until n).map { i ->
            val at = i * 8
            (windows.find { it.hwnd == seen[at + 1] } ?: Window(seen[at + 1])).apply {
                left = seen[at + 2]; top = seen[at + 3]; width = seen[at + 4]; height = seen[at + 5]
                take(handle, seen[at], seen[at + 6], seen[at + 7])
            }
        }
        if (next != windows.toList()) { windows.clear(); windows.addAll(next) }
        if (next.isNotEmpty()) hand()
        return next.isNotEmpty()
    }

    // --- What the player does --------------------------------------------------------------------------------------

    private var hand: Process? = null
    internal var words = LinkedBlockingQueue<String>()
    fun say(line: String) { words.put(line) }
    /** Has the program run that moves Windows' mouse. */
    private fun hand() {
        if (hand?.isAlive == true) return
        val mine = LinkedBlockingQueue<String>(); words = mine; typing = false
        val p = try { Wine.program("${Wine.own}/riffforge-screen.exe", host = false).redirectError(PluginPrograms.log).start() } catch (e: IOException) { logError("Windows' mouse", e); return }
        hand = p
        Thread {
            try { p.outputStream.bufferedWriter(Charsets.UTF_8).use { w -> while (p.isAlive) { w.write(mine.take()); w.write("\n"); if (mine.isEmpty()) w.flush() } } } catch (_: IOException) {}
        }.apply { isDaemon = true; name = "Windows' mouse"; start() }
        Thread {
            try { p.inputStream.bufferedReader(Charsets.UTF_8).forEachLine { if (it.startsWith("typing ")) typing = it.endsWith("1") } } catch (_: IOException) {}
            typing = false; mine.put("")
        }.apply { isDaemon = true; start() }
    }
}

/** Shows [app] with the windows of Windows programs over it. */
@Composable
internal fun WithWindows(app: @Composable () -> Unit) {
    LaunchedEffect(Unit) { while (true) if (WineScreen.look()) withFrameNanos { } else delay(150) }
    var room by remember { mutableStateOf(IntSize.Zero) }
    val windows = WineScreen.windows
    val scale = min(room.width / WineScreen.width.toFloat(), room.height / WineScreen.height.toFloat()).takeIf { it > 0 } ?: 1f
    val now by rememberUpdatedState(scale)
    var keyboard by remember { mutableStateOf(false) }
    LaunchedEffect(WineScreen.typing) { keyboard = WineScreen.typing }
    LaunchedEffect(windows.isEmpty()) { if (windows.isEmpty()) keyboard = false }
    Box(Modifier.fillMaxSize()) {
        app()
        Box(Modifier.fillMaxSize().safeDrawingPadding()) {
            Box(Modifier.matchParentSize().onSizeChanged { room = it })
            windows.forEach { w ->
                key(w.hwnd) {
                    val d = LocalDensity.current
                    Canvas(
                        Modifier.offset { w.laidX = w.left; w.laidY = w.top; IntOffset((w.left * scale).roundToInt(), (w.top * scale).roundToInt()) }
                            .requiredSize(with(d) { (w.width * scale).toDp() }, with(d) { (w.height * scale).toDp() })
                            .semantics { contentDescription = "Window of a Windows program" }
                            .pointerInput(w) { hand { at -> Offset(w.laidX + at.x / now, w.laidY + at.y / now) } },
                    ) { w.picture?.let { drawImage(it.asImageBitmap(), dstSize = IntSize((w.width * scale).roundToInt(), (w.height * scale).roundToInt()), filterQuality = if (scale == 1f) FilterQuality.None else FilterQuality.Medium) } }
                }
            }
            val install = Wine.installing
            if (windows.isNotEmpty() || install != null) Surface(Modifier.align(Alignment.BottomEnd).padding(12.dp), color = Studio.Panel, shadowElevation = 6.dp, shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp)) {
                Row(Modifier.padding(6.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    if (install != null) Text(install, Modifier.padding(horizontal = 8.dp), color = Studio.Text)
                    if (windows.isNotEmpty()) TextToggle("Keyboard", "Type into the Windows program", keyboard, { keyboard = !keyboard }, height = 40.dp, padding = 14.dp)
                    if (install != null) TextToggle("Stop", "Stop the installer", false, { Wine.stopInstall() }, height = 40.dp, padding = 14.dp)
                }
            }
            if (keyboard) Typing { keyboard = false }
        }
    }
}

/** A finger or a mouse on a window. A long touch is the right button, two fingers scroll. [to] is where that is in Windows. */
private suspend fun PointerInputScope.hand(to: (Offset) -> Offset) = awaitPointerEventScope {
    fun say(what: String, at: Offset, more: String = "") { val p = to(at); WineScreen.say("$what ${p.x.toInt()} ${p.y.toInt()}$more") }
    while (true) {
        val e = awaitPointerEvent()
        val c = e.changes.first()
        when (e.type) {
            PointerEventType.Move, PointerEventType.Enter -> if (!c.pressed) say("move", c.position)
            PointerEventType.Scroll -> { val n = -c.scrollDelta.y.roundToInt(); if (n != 0) say("wheel", c.position, " $n") }
            PointerEventType.Press -> {
                e.changes.forEach { it.consume() }
                if (e.buttons.isSecondaryPressed) { say("right", c.position); continue }
                say("down", c.position)
                val from = c.position; var last = c.position; var down = true; var rolled = 0f; var held = false
                val finger = c.type == PointerType.Touch
                while (true) {
                    val still = finger && down && !held && (last - from).getDistance() < viewConfiguration.touchSlop
                    val n = if (still) withTimeoutOrNull(max(1L, 600 - (currentEvent.changes.first().uptimeMillis - c.uptimeMillis))) { awaitPointerEvent() } else awaitPointerEvent()
                    if (n == null) { held = true; say("up", last); down = false; say("right", last); continue }
                    n.changes.forEach { it.consume() }
                    val pressed = n.changes.filter { it.pressed }
                    if (pressed.size > 1) {
                        if (down) { say("up", last); down = false }
                        rolled += pressed.map { it.positionChange().y }.average().toFloat()
                        val lines = (rolled / 40.dp.toPx()).toInt()
                        if (lines != 0) { rolled -= lines * 40.dp.toPx(); say("wheel", last, " $lines") }
                        held = true; continue
                    }
                    val f = n.changes.firstOrNull { it.id == c.id } ?: break
                    if (!f.pressed) { last = f.position; if (down) say("up", last); break }
                    if (down && f.position != last) say("move", f.position)
                    last = f.position
                }
            }
            else -> {}
        }
    }
}

private val Keys = mapOf(
    Key.Enter to 0x0D, Key.NumPadEnter to 0x0D, Key.Tab to 0x09, Key.Escape to 0x1B, Key.Delete to 0x2E, Key.DirectionLeft to 0x25, Key.DirectionUp to 0x26, Key.DirectionRight to 0x27, Key.DirectionDown to 0x28,
    Key.MoveHome to 0x24, Key.MoveEnd to 0x23, Key.PageUp to 0x21, Key.PageDown to 0x22,
)

/** Takes what is typed. The field keeps one letter, so that taking it away can be told. */
@Composable
private fun Typing(onDone: () -> Unit) {
    val kept = remember { TextFieldValue("x", TextRange(1)) }
    var value by remember { mutableStateOf(kept) }
    val focus = remember { FocusRequester() }; val focused = LocalFocusManager.current
    LaunchedEffect(Unit) { focus.requestFocus() }
    DisposableEffect(Unit) { onDispose { focused.clearFocus() } }
    BasicTextField(
        value, { v ->
            if (v.text.isEmpty()) WineScreen.say("key 8") else if (v.text.length > 1) v.text.drop(1).split('\n').forEachIndexed { i, t -> if (i > 0) WineScreen.say("key 13"); if (t.isNotEmpty()) WineScreen.say("text $t") }
            value = if (value === kept) kept.copy() else kept
        },
        Modifier.size(1.dp).alpha(0f).focusRequester(focus).onPreviewKeyEvent { e ->
            val code = Keys[e.key] ?: return@onPreviewKeyEvent false
            if (e.type == KeyEventType.KeyDown) WineScreen.say("key $code")
            true
        },
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { WineScreen.say("key 13"); onDone() }),
    )
}
