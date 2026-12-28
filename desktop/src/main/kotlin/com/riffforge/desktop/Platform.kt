package com.riffforge.platform

import com.riffforge.audio.Inputs
import com.riffforge.model.PluginFormat
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.loadXmlImageVector
import androidx.compose.ui.unit.Density
import com.riffforge.Build
import com.riffforge.R
import com.riffforge.storage.LibraryRate
import com.riffforge.storage.MaxSeconds
import com.riffforge.storage.Resampler
import com.riffforge.storage.WavFile
import kotlinx.coroutines.flow.MutableStateFlow
import org.xml.sax.InputSource
import java.awt.FileDialog
import java.awt.Frame
import java.awt.KeyboardFocusManager
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.swing.JFileChooser
import javax.swing.SwingUtilities

/* The names of android/Platform.kt in the app module, for Windows, macOS and Linux. Keep the two alike. */

/** A file or folder the user chose. */
typealias FileRef = File

private val os = System.getProperty("os.name").lowercase()
internal val onMac = "mac" in os
internal val onWindows = "windows" in os

fun logError(what: String, e: Throwable) { System.err.println("RiffForge: $what"); e.printStackTrace() }

/** Loads the sound engine. Only for NativeEngine. */
fun loadEngine() = System.load(File(resources, System.mapLibraryName("riffforge")).absolutePath)

/** What the app was installed with: the engine, and in "assets" what the Android app has there. */
private val resources by lazy { File(System.getProperty("compose.application.resources.dir") ?: error("The app must be started by its launcher, or by Gradle.")) }

/** Keeps the previous version of a file if a write is cut short. */
class AtomicFile(private val file: File) {
    private val part = File(file.path + ".new")
    fun readFully() = file.readBytes()
    fun startWrite() = FileOutputStream(part)
    fun finishWrite(out: FileOutputStream) {
        out.fd.sync(); out.close()
        Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
    fun failWrite(out: FileOutputStream) { runCatching { out.close() }; part.delete() }
    fun delete() { part.delete(); file.delete() }
}

/** What a file dialog is for, and the endings of such files. The first is given to one that is saved. */
enum class FileKind(internal vararg val endings: String) {
    Audio("wav", "mp3", "flac", "ogg", "aif", "aiff", "au"), Wav("wav"), Midi("mid", "midi"), Capture("nam"), Impulse("wav"), Logic("logicx", "zip"), Project("riffforge"),
}

class Settings(private val file: File) {
    private val all = Properties().apply { if (file.exists()) runCatching { file.inputStream().use(::load) } }
    fun float(key: String, or: Float) = all.getProperty(key)?.toFloatOrNull() ?: or
    fun flag(key: String, or: Boolean) = all.getProperty(key)?.toBooleanStrictOrNull() ?: or
    fun text(key: String, or: String): String = all.getProperty(key) ?: or
    fun put(key: String, value: Float) = put(key, "$value")
    fun put(key: String, value: Boolean) = put(key, "$value")
    @Synchronized fun put(key: String, value: String) {
        all.setProperty(key, value)
        runCatching { file.outputStream().use { all.store(it, null) } }.onFailure { logError("Settings were not saved", it) }
    }
}

/** Where a program keeps its files on this system. */
private fun home(): File {
    System.getProperty("riffforge.home")?.let { return File(it) }  // for tests
    val user = File(System.getProperty("user.home"))
    return when {
        onWindows -> File(System.getenv("APPDATA") ?: File(user, "AppData/Roaming").path)
        onMac -> File(user, "Library/Application Support")
        else -> System.getenv("XDG_DATA_HOME")?.takeIf { it.startsWith("/") }?.let(::File) ?: File(user, ".local/share")
    }.resolve(if (onWindows || onMac) "RiffForge" else "riffforge")
}

class Host {
    val files: File = home().apply { mkdirs() }
    val cache: File = File(files, "temporary").apply { mkdirs() }
    val settings = Settings(File(files, "settings.properties"))

    private val assets = File(resources, "assets")
    fun open(asset: String): InputStream = File(assets, asset).inputStream()
    fun assets(dir: String): List<String> = File(assets, dir).list().orEmpty().toList()
    /** The recordings of an instrument, mapped rather than read. */
    fun pack(name: String): ByteBuffer = RandomAccessFile(File(assets, "instruments/$name.pack"), "r").use { it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.length()) }

    /** What there is to record from. All of it is always opened. */
    fun inputs() = Inputs(NativeDesktop.inputs(), true)

    fun name(ref: FileRef): String? = ref.name
    fun read(ref: FileRef): InputStream = ref.inputStream()
    fun write(ref: FileRef): OutputStream = ref.outputStream()
    /** Of a file that was to be saved. Here it may be one the user meant to replace, so only an empty one goes. */
    fun delete(ref: FileRef) { if (ref.length() == 0L) ref.delete() }

    /** Moves files to a new folder in one the user chose. If that fails the folder is taken away again. */
    fun saveInto(tree: FileRef, name: String, files: List<File>) {
        val folder = generateSequence(1) { it + 1 }.map { File(tree, if (it == 1) name else "$name ($it)") }.first { !it.exists() }
        if (!folder.mkdirs()) throw IOException("The folder could not be made.")
        try { files.forEach { f -> f.copyTo(File(folder, f.name)); f.delete() } } catch (e: Exception) { folder.deleteRecursively(); throw e }
    }

    // Looking around in a folder the user chose.
    /** macOS shows some folders, such as Logic's projects, as files. */
    fun isFolder(ref: FileRef) = ref.isDirectory
    /** Everything in a folder: name, file, and whether it is a folder itself. */
    fun inside(folder: FileRef): List<Triple<String, FileRef, Boolean>> = (folder.listFiles() ?: throw IOException("The folder could not be opened.")).sorted().map { Triple(it.name, it, it.isDirectory) }
    /** What is in the same folder as this one. */
    fun beside(folder: FileRef) = folder.absoluteFile.parentFile?.listFiles().orEmpty().sorted().map { Triple(it.name, it, it.isDirectory) }
    /** Null where files are not reached by a path. */
    fun file(ref: FileRef): File? = ref
    fun ref(file: File): FileRef = file

    /** The project files in a folder the user chose. */
    fun projectsIn(tree: FileRef): List<FileRef> = tree.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(com.riffforge.share.ProjectEnding, true) }
    /** Not needed: projects stay in the user's own folder when the program is uninstalled. */
    val outside: com.riffforge.share.Outside? = null

    /** Decodes a sound file into [out]. Slow. Throws with a readable message. */
    fun decode(ref: FileRef, out: WavFile) {
        if (!ref.canRead()) throw IOException("The file could not be opened.")
        val shape = IntArray(2)
        val handle = NativeDesktop.openSound(ref.path, shape)
        if (handle == 0L) { decodeByJava(ref, out); return }
        try {
            val block = FloatArray(shape[0] * 16384)
            convert(shape[0], shape[1], out) { NativeDesktop.readSound(handle, block).let { if (it == 0) null else block to it } }
        } finally { NativeDesktop.closeSound(handle) }
    }

    /** AIFF and AU, which Java knows. */
    private fun decodeByJava(ref: FileRef, out: WavFile) {
        val raw = runCatching { AudioSystem.getAudioInputStream(ref) }.getOrNull() ?: throw IOException("This audio format is not supported. Use WAV, FLAC, MP3, Ogg or AIFF.")
        raw.use { source ->
            val f = source.format; val c = f.channels
            AudioSystem.getAudioInputStream(AudioFormat(AudioFormat.Encoding.PCM_SIGNED, f.sampleRate, 16, c, c * 2, f.sampleRate, false), source).use { s ->
                val bytes = ByteArray(16384 * c * 2); val block = FloatArray(16384 * c)
                convert(c, f.sampleRate.toInt(), out) {
                    val n = s.readNBytes(bytes, 0, bytes.size) / (c * 2)
                    for (i in 0 until n * c) block[i] = ((bytes[2 * i].toInt() and 0xFF) or (bytes[2 * i + 1].toInt() shl 8)) / 32768f
                    if (n == 0) null else block to n
                }
            }
        }
    }

    /** From interleaved blocks to the library's rate, in one or two channels. */
    private fun convert(channels: Int, rate: Int, out: WavFile, next: () -> Pair<FloatArray, Int>?) {
        val kept = channels.coerceIn(1, 2); val resamplers = if (rate == LibraryRate) null else List(kept) { Resampler(rate, LibraryRate) }
        var written = 0L
        fun emit(parts: List<FloatArray>) {
            out.write(parts); written += parts[0].size
            if (written > MaxSeconds.toLong() * LibraryRate) throw IOException("The file is longer than ${MaxSeconds / 60} minutes.")
        }
        while (true) {
            val (block, n) = next() ?: break
            val parts = List(kept) { c -> FloatArray(n) { block[it * channels + c] } }
            emit(resamplers?.mapIndexed { c, r -> r.process(parts[c], n) } ?: parts)
        }
        if (written == 0L) throw IOException("There is no audio in this file.")
        resamplers?.let { r -> emit(r.map { it.finish() }) }
    }

    /** What the user calls this computer. */
    val deviceName: String by lazy {
        (System.getenv("COMPUTERNAME") ?: runCatching { java.net.InetAddress.getLocalHost().hostName }.getOrNull())?.substringBefore('.')?.takeIf { it.isNotBlank() && it != "localhost" } ?: "$system computer"
    }
    val mayUseNetwork get() = true
    fun hearEveryone() = AutoCloseable {}

    val system = if (onWindows) "Windows" else if (onMac) "macOS" else "Linux"
    val version get() = Build.VERSION
    val facts get() = listOf("System" to "${System.getProperty("os.name")} ${System.getProperty("os.version")} (${System.getProperty("os.arch")})", "Audio" to NativeDesktop.system(), "Files" to files.path)

    companion object { val instance by lazy { Host() } }
}

/** Runs plug-ins from other makers. See audio/Guests.kt. */
object PluginPrograms {
    /** Takes a plug-in, or looks into a file of them. Null where none can run. */
    val file: File? by lazy { runnable(File(resources, if (onWindows) "riffforge-plugin.exe" else "riffforge-plugin"), Host.instance.files) }

    /** Packages lose the mark that a file may be run, and an installed one cannot be given it back: then a copy in [own] is run. */
    internal fun runnable(f: File, own: File): File? = when {
        !f.isFile -> null
        f.canExecute() -> f
        else -> runCatching {
            val new = File.createTempFile(f.name, "", own.apply { mkdirs() }); f.copyTo(new, true); check(new.setExecutable(true))
            File(own, f.name).also { Files.move(new.toPath(), it.toPath(), StandardCopyOption.REPLACE_EXISTING) }
        }.onFailure { logError("The program for plug-ins", it) }.getOrNull()
    }
    val formats = if (onMac) PluginFormat.entries.toList() else listOf(PluginFormat.Clap, PluginFormat.Vst3)

    /** Where installers put them. Audio Units are known to the system instead. */
    fun folders(f: PluginFormat): List<File> {
        System.getProperty("riffforge.plugins")?.let { return listOf(File(it)) }  // for tests
        val user = File(System.getProperty("user.home")); val end = if (f == PluginFormat.Clap) "CLAP" else "VST3"
        fun env(name: String, below: String) = System.getenv(name)?.let { File(it, below) }
        return when {
            f == PluginFormat.Au -> emptyList()
            onWindows -> listOfNotNull(env("COMMONPROGRAMFILES", end), env("LOCALAPPDATA", "Programs/Common/$end"))
            onMac -> listOf(File("/Library/Audio/Plug-Ins/$end"), File(user, "Library/Audio/Plug-Ins/$end"))
            else -> end.lowercase().let { e -> listOf(File(user, ".$e"), File("/usr/lib/$e"), File("/usr/local/lib/$e"), File("/usr/lib/${System.getProperty("os.arch").let { if (it == "aarch64") it else "x86_64" }}-linux-gnu/$e")) }
        }
    }

    fun open(name: String, plays: Boolean, offline: Boolean) = NativeDesktop.guestOpen(name, plays, offline)
    fun put(target: Long, channel: Int, slot: Int, guest: Long) = NativeDesktop.guestPut(target, channel, slot, guest)
    fun own(guest: Long, knob: Int, value: Float) = NativeDesktop.guestOwn(guest, knob, value)
    fun late(guest: Long) = NativeDesktop.guestLate(guest)
    fun close(guest: Long) = NativeDesktop.guestClose(guest)
}

@Composable
fun rememberHost(): Host = Host.instance

// --- Dialogs. Each gives what opens it, and is told what was chosen; nothing if the user backs out. -----------

private fun ask(kind: FileKind, save: String?, many: Boolean): List<File> {
    val owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow as? Frame
    val d = FileDialog(owner, if (save != null) "Save" else "Open", if (save != null) FileDialog.SAVE else FileDialog.LOAD)
    d.isMultipleMode = many
    val fits = { name: String -> kind.endings.any { name.endsWith(".$it", ignoreCase = true) } }
    if (save != null) d.file = save
    else if (onWindows) d.file = kind.endings.joinToString(";") { "*.$it" }  // the only filter Windows heeds
    else d.setFilenameFilter { _, name -> fits(name) }
    d.isVisible = true
    val chosen = d.files.toList(); d.dispose()
    // An ending added here has not been checked by the dialog, so it must not replace anything.
    return if (save == null) chosen else chosen.map { f ->
        if (fits(f.name)) f else generateSequence(1) { it + 1 }.map { File(f.parentFile, f.name + (if (it == 1) "" else " ($it)") + "." + kind.endings[0]) }.first { !it.exists() }
    }
}

private fun askFolder(): File? {
    val owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow
    if (onMac) {
        System.setProperty("apple.awt.fileDialogForDirectories", "true")
        try { return FileDialog(owner as? Frame, "Choose a folder", FileDialog.LOAD).run { isVisible = true; files.firstOrNull() } }
        finally { System.setProperty("apple.awt.fileDialogForDirectories", "false") }
    }
    val c = JFileChooser().apply { fileSelectionMode = JFileChooser.DIRECTORIES_ONLY; dialogTitle = "Choose a folder" }
    return if (c.showDialog(owner, "Choose") == JFileChooser.APPROVE_OPTION) c.selectedFile else null
}

@Composable
fun rememberOpen(kind: FileKind, onChosen: (FileRef) -> Unit): () -> Unit {
    val then by rememberUpdatedState(onChosen)
    return { SwingUtilities.invokeLater { ask(kind, null, false).firstOrNull()?.let { then(it) } } }
}

@Composable
fun rememberOpenMany(kind: FileKind, onChosen: (List<FileRef>) -> Unit): () -> Unit {
    val then by rememberUpdatedState(onChosen)
    return { SwingUtilities.invokeLater { ask(kind, null, true).let { if (it.isNotEmpty()) then(it) } } }
}

/** Takes the name to suggest. */
@Composable
fun rememberSave(kind: FileKind, onChosen: (FileRef) -> Unit): (String) -> Unit {
    val then by rememberUpdatedState(onChosen)
    return { name -> SwingUtilities.invokeLater { ask(kind, name, false).firstOrNull()?.let { then(it) } } }
}

@Composable
fun rememberFolder(from: String? = null, onChosen: (FileRef) -> Unit): () -> Unit {
    val then by rememberUpdatedState(onChosen)
    return { SwingUtilities.invokeLater { askFolder()?.let { then(it) } } }
}

/** What the window shows for a moment at its foot. */
internal val toast = MutableStateFlow<String?>(null)

@Composable
fun rememberToast(): (String) -> Unit = { toast.value = it }

/** The system asks for itself, the first time the input is opened. */
@Composable
fun rememberMicrophoneAccess(onRefused: (String) -> Unit): (() -> Unit) -> Unit = { it() }

/** The system asks for itself, when the network is first used. */
@Composable
fun rememberNetworkAccess(onRefused: (String) -> Unit): (() -> Unit) -> Unit = { it() }

// --- The screen ----------------------------------------------------------------------------------------------

/** What Escape does, the latest first. */
internal val backs = mutableListOf<() -> Unit>()

@Composable
fun BackHandler(enabled: Boolean, onBack: () -> Unit) {
    val now by rememberUpdatedState(onBack)
    if (enabled) DisposableEffect(Unit) { val f = { now() }; backs += f; onDispose { backs -= f } }
}

internal val leaving = mutableListOf<() -> Unit>()

/** When the app is closed. Unlike on a phone, it plays on while another window is in front. */
@Composable
fun OnLeave(f: () -> Unit) {
    val now by rememberUpdatedState(f)
    DisposableEffect(Unit) { val g = { now() }; leaving += g; onDispose { leaving -= g } }
}

/** Runs [enter] when the app opens and [leave] when it closes. */
@Composable
fun WhileShown(enter: () -> Unit, leave: () -> Unit) = DisposableEffect(Unit) { enter(); onDispose { leave() } }

/** A computer does not go to sleep over the length of a transfer. */
@Composable
fun KeepAwake() {}

private val icons = ConcurrentHashMap<Int, ImageVector>()

/** An icon of the Android app, by its number in the R that the build makes. */
@Composable
fun painterResource(id: Int): Painter {
    val density = LocalDensity.current
    return rememberVectorPainter(icons.getOrPut(id) { loadIcon(id, density) })
}

private fun loadIcon(id: Int, density: Density) = Host::class.java.getResourceAsStream("/drawable/${R.names[id]}.xml")!!.use { loadXmlImageVector(InputSource(it), density) }

fun timeAgo(at: Long): String {
    val minutes = (System.currentTimeMillis() - at) / 60_000
    fun some(n: Long, what: String) = "$n $what${if (n == 1L) "" else "s"} ago"
    return when {
        minutes < 1 -> "Just now"
        minutes < 60 -> some(minutes, "minute")
        minutes < 24 * 60 -> some(minutes / 60, "hour")
        minutes < 7 * 24 * 60 -> some(minutes / (24 * 60), "day")
        else -> java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(at))
    }
}
