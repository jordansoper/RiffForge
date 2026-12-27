package com.riffforge.platform

import android.os.Build
import android.system.Os
import android.system.OsConstants
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.riffforge.audio.AudioController
import com.riffforge.audio.Guests
import com.riffforge.storage.FoundPlugin
import com.riffforge.ui.TextToggle
import com.riffforge.ui.WideDialog
import com.riffforge.ui.theme.Studio
import com.riffforge.ui.wideDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.max

/** What a share of the blocks took, in hundredths of the time there is for one. */
internal data class Load(val half: Double, val nearly: Double, val worst: Double)

/** What the test measures, in the order that native code gives it. */
internal class BenchReading(v: DoubleArray) {
    val seconds = v[0]; val blocks = v[1].toLong(); val gaps = v[2].toLong(); val underruns = v[3].toInt(); val lost = v[4] > 0
    val rate = v[5].toInt(); val burst = v[6].toInt(); val buffer = v[7].toInt(); val exclusive = v[8] > 0; val output = v[9]
    val plays = load(v, 10); val effect = load(v, 13); val both = load(v, 16); val mmap = v[19] > 0
    private fun load(v: DoubleArray, at: Int) = Load(v[at], v[at + 1], v[at + 2])
}

/** Whether Windows plug-ins keep up on this device: one instrument played into one effect, each in Wine. */
internal object FexTest {
    var shown by mutableStateOf(false)
    var running by mutableStateOf(false)
    var stage by mutableStateOf<String?>(null); private set
    var trouble by mutableStateOf<String?>(null); private set
    var reading by mutableStateOf<BenchReading?>(null)
    var over by mutableStateOf(false)
    private var delays = 0                 // what the plug-ins hold back, in frames
    private var startup = 0.0              // seconds until both were ready
    private var names = ""

    suspend fun run(plays: FoundPlugin, effect: FoundPlugin, seconds: Int) {
        if (running) return
        running = true; over = false; trouble = null; reading = null; names = "${plays.name} into ${effect.name}"
        val log = Wine.log
        val opened = ArrayList<Long>(); val programs = ArrayList<Process>(); var bench = 0L
        AudioController.stop()  // the song rests, so that this has the device to itself
        try {
            withContext(Dispatchers.IO) {
                stage = "Starting Wine…"
                val begun = System.nanoTime()
                for (p in listOf(plays, effect)) {
                    val wire = File(Wine.wires, "test${System.nanoTime()}").path
                    val h = NativeGuests.open(wire, p.plays, false)
                    check(h != 0L) { "There is no memory to share with ${p.name}." }
                    opened += h
                    programs += Wine.program("run", p.format.key, p.path, p.id, wire, p.name).redirectError(ProcessBuilder.Redirect.appendTo(log)).redirectOutput(ProcessBuilder.Redirect.appendTo(log)).start()
                        .also { it.outputStream.apply { write("start\t48000\t0\n".toByteArray()); flush() } }
                }
                stage = "Starting the plug-ins…"
                while (opened.any { !NativeGuests.ready(it) }) {
                    programs.forEachIndexed { i, p -> check(p.isAlive) { "${listOf(plays, effect)[i].name} did not start (${p.exitValue()})." } }
                    check(System.nanoTime() - begun < 90e9) { "The plug-ins did not start within 90 seconds." }
                    delay(50)
                }
                startup = (System.nanoTime() - begun) / 1e9
                bench = NativeGuests.benchStart(opened[0], opened[1])
                check(bench != 0L) { "The sound output could not be opened." }
                stage = null
                while (true) {
                    delay(500)
                    delays = opened.sumOf { NativeGuests.latency(it) }
                    val now = BenchReading(NativeGuests.benchRead(bench)); reading = now
                    programs.forEachIndexed { i, p -> check(p.isAlive) { "${listOf(plays, effect)[i].name} stopped working after ${now.seconds.toInt()} s (${p.exitValue()})." } }
                    check(!now.lost) { "The sound output went away, as when headphones are pulled out." }
                    if (now.seconds >= seconds) break
                }
                over = true
            }
        } catch (e: CancellationException) { trouble = "Stopped."; throw e } catch (e: Exception) { trouble = e.message ?: "$e"; logError("The test failed", e) } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                if (bench != 0L) NativeGuests.benchStop(bench)
                programs.forEach { p -> runCatching { p.outputStream.apply { write("quit\n".toByteArray()); close() } } }
                delay(300); programs.forEach { it.destroy() }
                opened.forEach(NativeGuests::close)
            }
            AudioController.start()
            stage = null; running = false
        }
    }

    private val apart = CoroutineScope(SupervisorJob() + Dispatchers.Main)  // an installer goes on when the page is closed
    /** Adds a plug-in, or runs an installer, for which the page makes room. */
    fun take(host: Host, ref: FileRef, toast: (String) -> Unit) {
        val installer = host.name(ref).orEmpty().lowercase().let { it.endsWith(".exe") || it.endsWith(".msi") }
        apart.launch {
            try {
                if (installer) shown = false
                val before = found()
                withContext(Dispatchers.IO) { if (installer) Wine.install(host, ref) else Wine.add(host, ref) }
                Guests.scan(); Guests.scanning.first { it == null }
                val new = found() - before
                toast(if (new.isEmpty()) "No new 64-bit VST3 or CLAP plug-in was found." else "Added: ${new.joinToString()}")
            } catch (e: java.io.IOException) { toast(e.message ?: "$e") }
            if (installer) shown = true
        }
    }
    fun uninstall(toast: (String) -> Unit) { shown = false; apart.launch { try { withContext(Dispatchers.IO) { Wine.uninstall() } } catch (e: java.io.IOException) { toast(e.message ?: "$e") }; Guests.scan(); shown = true } }
    private fun found() = Guests.list.value.files.flatMap { it.found }.map { it.name }.toSet()

    /** What the player hears later than without plug-ins, in milliseconds: what those hold back, and what the buffer grew by. */
    val delay get() = reading?.let { (delays + max(0, it.buffer - 2 * it.burst)) * 1000.0 / it.rate } ?: 0.0
    /** What stage 4 of the plan asks for. */
    fun verdict(r: BenchReading): List<Pair<String, Boolean>> = listOf(
        "No gaps" to (r.gaps == 0L && r.underruns <= 0),
        "Less than half of the time for each block" to (r.both.nearly < 50),
        "Less than 20 ms of delay added" to (delay < 20),
    )
    fun lines(r: BenchReading): List<Pair<String, String>> {
        fun f(v: Double) = String.format(Locale.ROOT, "%.0f%%", v)
        fun l(x: Load) = "${f(x.half)} usual · ${f(x.nearly)} at most, 999 times in 1000 · ${f(x.worst)} worst"
        return listOf("Played" to "${r.seconds.toInt()} s, ${r.blocks} blocks", "Instrument" to l(r.plays), "Effect" to l(r.effect), "Both" to l(r.both),
            "Gaps" to "${r.gaps} from the plug-ins, ${if (r.underruns < 0) "?" else "${r.underruns}"} in the output", "Delay added" to String.format(Locale.ROOT, "%.1f ms", delay),
            "Output" to "${r.rate} Hz, bursts of ${r.burst}, buffer ${r.buffer}, ${if (r.exclusive) "exclusive" else "shared"}${if (r.mmap) ", MMAP" else ""}" + if (r.output > 0) String.format(Locale.ROOT, ", %.1f ms", r.output) else "",
            "Start" to String.format(Locale.ROOT, "%.1f s", startup))
    }
    fun report(host: Host): String = buildString {
        appendLine("RiffForge-fex ${host.version}, ${Build.MANUFACTURER} ${Build.MODEL}, ${if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else Build.HARDWARE}, Android ${Build.VERSION.RELEASE}")
        appendLine("Windows drawn by the ${if (Wine.byChip) "graphics chip" else "processor"}. Chip: ${Wine.chip ?: "cannot"}. Processor: ${Wine.processor ?: "cannot"}")
        appendLine(names); trouble?.let { appendLine("Trouble: $it") }
        reading?.let { r -> lines(r).forEach { (a, b) -> appendLine("$a: $b") }; verdict(r).forEach { (a, b) -> appendLine("${if (b) "yes" else "NO"}: $a") } }
        val failed = Guests.list.value.files.filter { it.error != null }
        failed.forEach { appendLine("${File(it.path).name}: ${it.error}") }
        if (trouble == null && reading != null && failed.isEmpty()) return@buildString
        // Why it did not work is for the most part said by Wine, and by Android about programs that crashed.
        appendLine("--- pages of ${Os.sysconf(OsConstants._SC_PAGESIZE)}, ${Os.uname().release}, processors ${File("/sys/devices/system/cpu/online").runCatching { readText().trim() }.getOrDefault("hidden")}")
        runCatching { Wine.log.readLines() }.getOrDefault(emptyList()).takeLast(40).forEach { appendLine(it.take(300)) }
        appendLine("--- Android")
        runCatching { ProcessBuilder("logcat", "-d", "-v", "brief", "-t", "60", "*:W").redirectErrorStream(true).start().inputStream.bufferedReader().readLines() }.getOrDefault(emptyList()).takeLast(60).forEach { appendLine(it.take(300)) }
    }
}

/** Unpacks Wine the first time, and then shows [app] with the test at hand. */
@Composable
internal fun WithWine(app: @Composable () -> Unit) {
    if (Wine.loader == null) { app(); return }
    var ready by remember { mutableStateOf(Wine.unpacked) }
    var done by remember { mutableFloatStateOf(0f) }
    var trouble by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(ready) { if (ready) withContext(Dispatchers.IO) { Wine.measure() } }
    if (ready) { WithWindows(app); if (FexTest.shown) FexDialog { FexTest.shown = false }; return }
    LaunchedEffect(Unit) {
        try { withContext(Dispatchers.IO) { Wine.unpack { done = it } }; FexTest.shown = true; ready = true } catch (e: java.io.IOException) { logError("Wine was not unpacked", e); trouble = e.message ?: "$e" }
    }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.padding(32.dp), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
            Text("RiffForge-fex", style = MaterialTheme.typography.headlineSmall)
            Text(trouble?.let { "What runs Windows plug-ins could not be unpacked: $it" } ?: "Unpacking what runs Windows plug-ins. This happens once.")
            if (trouble == null) LinearProgressIndicator({ done }, Modifier.widthIn(max = 360.dp).fillMaxWidth())
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FexDialog(onClose: () -> Unit) {
    val host = rememberHost(); val scope = rememberCoroutineScope(); val toast = rememberToast(); val clipboard = LocalClipboard.current
    val list by Guests.list.collectAsState(); val scanning by Guests.scanning.collectAsState()
    val found = remember(list) { list.files.flatMap { it.found }.distinctBy { it.format to it.id } }
    val failed = list.files.filter { it.error != null }
    var plays by remember { mutableStateOf<FoundPlugin?>(null) }; var effect by remember { mutableStateOf<FoundPlugin?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    LaunchedEffect(found) {
        if (plays == null) plays = found.find { it.id == "com.riffforge.load.synth" }
        if (effect == null) effect = found.find { it.id == "com.riffforge.load.reverb" }
    }
    LaunchedEffect(Unit) { Guests.scan() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { job?.cancel() }
    val view = LocalView.current
    DisposableEffect(FexTest.running) { view.keepScreenOn = FexTest.running; onDispose { view.keepScreenOn = false } }
    val add = rememberOpen(FileKind.Capture) { ref ->
        FexTest.take(host, ref, toast)
    }
    AlertDialog(
        { if (!FexTest.running) onClose() }, modifier = Modifier.wideDialog(), properties = WideDialog, title = { Text("Windows plug-ins") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
                Text("Add 64-bit VST3 or CLAP plug-ins, or run their installers. An installer opens its own windows over RiffForge: a long touch is the right button, and two fingers scroll.", color = Studio.Dim)
                Text("The test plays an instrument into an effect, and measures whether this device keeps up. You should hear chords. Leave the app open while it runs.", color = Studio.Dim)
                Choice("Instrument", plays, found.filter { it.plays }, !FexTest.running) { plays = it }
                Choice("Effect", effect, found.filter { !it.plays }, !FexTest.running) { effect = it }
                Drawer()
                scanning?.let { Text("Looking for plug-ins… $it", color = Studio.Dim) }
                failed.forEach { Text("${File(it.path).name}: ${it.error}", color = Studio.Dim, style = MaterialTheme.typography.bodySmall) }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val a = plays; val b = effect
                    if (FexTest.running) TextToggle("Stop", "Stop the test", true, { job?.cancel() }, height = 40.dp, padding = 14.dp)
                    else {
                        if (a != null && b != null && scanning == null) for ((what, long) in listOf("Test 1 minute" to 60, "Test 10 minutes" to 600)) TextToggle(what, what, false, { job = scope.launch { FexTest.run(a, b, long) } }, height = 40.dp, padding = 14.dp)
                        if (Wine.installing == null) TextToggle("Add or install…", "Add a Windows plug-in, or run its installer", false, add, height = 40.dp, padding = 14.dp)
                        if (Wine.installing == null) TextToggle("Uninstall…", "Take away what an installer put here", false, { FexTest.uninstall(toast) }, height = 40.dp, padding = 14.dp)
                    }
                    if (!FexTest.running && scanning == null && failed.isNotEmpty()) TextToggle("Look again", "Look into the plug-ins again", false, { Guests.scan(true) }, height = 40.dp, padding = 14.dp)
                    if (!FexTest.running && (FexTest.reading != null || FexTest.trouble != null || failed.isNotEmpty())) TextToggle("Copy the report", "Copy the report", false, {
                        scope.launch { val report = withContext(Dispatchers.IO) { FexTest.report(host) }; clipboard.setClipEntry(ClipEntry(android.content.ClipData.newPlainText("RiffForge-fex", report))); toast("Copied.") }
                    }, height = 40.dp, padding = 14.dp)
                }
                FexTest.stage?.let { Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Text(it) } }
                FexTest.trouble?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                FexTest.reading?.let { r ->
                    FexTest.lines(r).forEach { (name, value) -> Row { Text(name, Modifier.width(110.dp), color = Studio.Dim); Text(value, Modifier.weight(1f)) } }
                    if (FexTest.over) FexTest.verdict(r).forEach { (what, good) -> Text("${if (good) "✓" else "✗"} $what", color = if (good) Studio.Text else MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = { TextButton(onClose, enabled = !FexTest.running) { Text("Close") } },
    )
}

/** Who draws the windows of plug-ins. Drivers differ, so that the player can choose the other when something looks wrong. */
@Composable
private fun Drawer() = FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
    Text("Drawing", Modifier.width(104.dp), color = Studio.Dim)
    if (!Wine.measured) { Text("Trying the graphics chip…", color = Studio.Dim); return@FlowRow }
    fun ms(d: Wine.Draws?) = d?.let { String.format(Locale.ROOT, " (%.0f ms)", it.ms) } ?: " (cannot)"
    if (Wine.chip == null) { Text("Drawn by the processor${ms(Wine.processor)}. This device's graphics chip cannot do it; the report may say why.", color = Studio.Dim); return@FlowRow }
    TextToggle("Graphics chip${ms(Wine.chip)}", "Windows are drawn by the graphics chip", Wine.byChip, { Wine.drawBy(true) }, height = 40.dp, padding = 14.dp)
    TextToggle("Processor${ms(Wine.processor)}", "Windows are drawn by the processor", !Wine.byChip, { Wine.drawBy(false) }, height = 40.dp, padding = 14.dp)
    Text("What draws the windows of plug-ins. A change counts from the next time a plug-in starts.", color = Studio.Dim, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun Choice(what: String, now: FoundPlugin?, all: List<FoundPlugin>, enabled: Boolean, onChoose: (FoundPlugin) -> Unit) = Row(verticalAlignment = Alignment.CenterVertically) {
    var open by remember { mutableStateOf(false) }
    Text(what, Modifier.width(110.dp), color = Studio.Dim)
    Box {
        TextButton({ open = true }, enabled = enabled && all.isNotEmpty()) { Text(now?.let { "${it.name} (${it.format.label})" } ?: "None yet") }
        DropdownMenu(open, { open = false }) { all.forEach { f -> DropdownMenuItem({ Text("${f.name} (${f.format.label})") }, { open = false; onChoose(f) }) } }
    }
}

/** What the project menu has only here. */
@Composable
fun PlatformMenu(close: () -> Unit) { if (Wine.loader != null) DropdownMenuItem({ Text("Windows plug-ins…") }, { close(); FexTest.shown = true }) }
