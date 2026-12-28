package com.riffforge.platform

import com.riffforge.audio.Inputs
import com.riffforge.model.PluginFormat
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.text.format.DateUtils
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.riffforge.share.Outside
import com.riffforge.share.ProjectEnding
import com.riffforge.storage.WavFile
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/*
 * What the app needs of the system it runs on. The desktop module has the same names in its own Platform.kt, and
 * compiles everything outside this folder as it is, so nothing out there may use Android itself.
 */

/** A file or folder the user chose. */
typealias FileRef = Uri
typealias AtomicFile = android.util.AtomicFile

/** Loads the sound engine. Only for NativeEngine. */
fun loadEngine() = System.loadLibrary("riffforge")

fun logError(what: String, e: Throwable) { Log.e("RiffForge", what, e) }

/** What a file dialog is for. */
enum class FileKind(internal vararg val types: String) {
    Audio("audio/*", "application/ogg"), Wav("audio/x-wav"),
    Midi("audio/midi", "audio/x-midi", "audio/mid", "application/x-midi", "application/octet-stream"),
    // Neither format has a dependable MIME type; the library checks the contents.
    Capture("*/*"), Impulse("*/*"), Logic("*/*"), Project("application/octet-stream", "*/*"),
}

class Settings(context: Context) {
    private val all = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    fun float(key: String, or: Float) = all.getFloat(key, or)
    fun flag(key: String, or: Boolean) = all.getBoolean(key, or)
    fun put(key: String, value: Float) = all.edit().putFloat(key, value).apply()
    fun put(key: String, value: Boolean) = all.edit().putBoolean(key, value).apply()
}

class Host(internal val context: Context) {
    val files: File get() = context.filesDir
    val cache: File get() = context.cacheDir
    val settings = Settings(context)

    // What the app was installed with.
    fun open(asset: String): InputStream = context.assets.open(asset)
    fun assets(dir: String): List<String> = context.assets.list(dir).orEmpty().toList()
    /** The recordings of an instrument, mapped rather than read. */
    fun pack(name: String): ByteBuffer = context.assets.openFd("instruments/$name.pack").use { f ->
        f.createInputStream().channel.use { it.map(FileChannel.MapMode.READ_ONLY, f.startOffset, f.length) }
    }

    /** What there is to record from: an interface that is plugged in, or else the microphones. */
    fun inputs(): Inputs {
        val plugged = context.getSystemService(android.media.AudioManager::class.java).getDevices(android.media.AudioManager.GET_DEVICES_INPUTS)
            .filter { it.type == android.media.AudioDeviceInfo.TYPE_USB_DEVICE || it.type == android.media.AudioDeviceInfo.TYPE_USB_HEADSET }
        return if (plugged.isEmpty()) Inputs(2, false) else Inputs(plugged.maxOf { d -> d.channelCounts.maxOrNull() ?: 1 }.coerceIn(1, 32), true)
    }

    // Files the user chose. All of these may throw.
    fun name(ref: FileRef): String? =
        if (ref.scheme == "file") ref.lastPathSegment else context.contentResolver.query(if (isFolder(ref)) document(ref) else ref, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    fun read(ref: FileRef): InputStream = context.contentResolver.openInputStream(ref) ?: throw IOException("The file could not be opened.")
    fun write(ref: FileRef): OutputStream = context.contentResolver.openOutputStream(ref, "wt") ?: throw IOException("The file could not be opened.")
    fun delete(ref: FileRef) { DocumentsContract.deleteDocument(context.contentResolver, ref) }
    /** Decodes a sound file into [out]. Slow. Throws with a readable message. */
    fun decode(ref: FileRef, out: WavFile) = com.riffforge.storage.decode(context.contentResolver, ref, out)
    /** Moves files to a new folder in one the user chose. If that fails the folder is taken away again. */
    fun saveInto(tree: FileRef, name: String, files: List<File>) {
        val resolver = context.contentResolver
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val folder = DocumentsContract.createDocument(resolver, parent, DocumentsContract.Document.MIME_TYPE_DIR, name) ?: throw IOException("The folder could not be made.")
        try {
            files.forEach { f ->
                val to = DocumentsContract.createDocument(resolver, folder, "audio/x-wav", f.name) ?: throw IOException("${f.name} could not be made.")
                (resolver.openOutputStream(to, "wt") ?: throw IOException("${f.name} could not be opened.")).use { o -> f.inputStream().use { it.copyTo(o) } }
                f.delete()
            }
        } catch (e: Exception) { runCatching { DocumentsContract.deleteDocument(resolver, folder) }; throw e }
    }

    // Looking around in a folder the user chose. What is in one is known by the tree it was found through.
    private fun document(folder: FileRef) = if (DocumentsContract.isDocumentUri(context, folder)) folder else DocumentsContract.buildDocumentUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder))
    /** Of something chosen in a dialog. */
    fun isFolder(ref: FileRef) = DocumentsContract.isTreeUri(ref)
    /** Everything in a folder: name, file, and whether it is a folder itself. */
    fun inside(folder: FileRef): List<Triple<String, FileRef, Boolean>> {
        val at = document(folder); val found = ArrayList<Triple<String, FileRef, Boolean>>()
        context.contentResolver.query(
            DocumentsContract.buildChildDocumentsUriUsingTree(folder, DocumentsContract.getDocumentId(at)),
            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null,
        )?.use { while (it.moveToNext()) found += Triple(it.getString(1).orEmpty(), DocumentsContract.buildDocumentUriUsingTree(folder, it.getString(0)), it.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) } ?: throw IOException("The folder could not be opened.")
        return found
    }
    /** What is in the same folder as this one. Android shows only what is inside the folder that was chosen. */
    fun beside(@Suppress("UNUSED_PARAMETER") folder: FileRef) = emptyList<Triple<String, FileRef, Boolean>>()
    /** Null where files are not reached by a path. */
    fun file(ref: FileRef): File? = ref.takeIf { it.scheme == "file" }?.path?.let(::File)
    fun ref(file: File): FileRef = Uri.fromFile(file)

    /** The project files in a folder the user chose. */
    fun projectsIn(tree: FileRef): List<FileRef> {
        val inside = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree)); val found = ArrayList<FileRef>()
        context.contentResolver.query(inside, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
            while (it.moveToNext()) { val name = it.getString(1).orEmpty(); if (!name.startsWith(".") && ProjectEnding in name) found += DocumentsContract.buildDocumentUriUsingTree(tree, it.getString(0)) }
        } ?: throw IOException("The folder could not be opened.")
        return found
    }
    /** Where copies of the projects go, as Android deletes [files] with the app. */
    val outside: Outside? = Documents(context)

    // Other devices on the same network.
    /** What the user calls this device. */
    val deviceName: String get() = android.provider.Settings.Global.getString(context.contentResolver, android.provider.Settings.Global.DEVICE_NAME)?.takeIf { it.isNotBlank() } ?: Build.MODEL
    val mayUseNetwork get() = Build.VERSION.SDK_INT < 37 || context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED
    /** Lets what is sent to every device reach this one, until it is closed. Wi-Fi drops it otherwise, to save power. */
    fun hearEveryone(): AutoCloseable {
        val lock = context.getSystemService(android.net.wifi.WifiManager::class.java)?.createMulticastLock("RiffForge")?.apply { setReferenceCounted(false); runCatching { acquire() } }
        return AutoCloseable { runCatching { lock?.release() } }
    }

    // About the app.
    val system get() = "Android"
    private val app by lazy { context.packageManager.getPackageInfo(context.packageName, 0) }
    val version get() = app.versionName.orEmpty()
    val facts get() = listOf("Build" to "${app.longVersionCode}", "Android" to Build.VERSION.RELEASE, "Device" to "${Build.MANUFACTURER} ${Build.MODEL}")
}

/** Android has no plug-ins of the kinds that computers have. */
object PluginPrograms {
    val file: File? = null
    val formats = emptyList<PluginFormat>()
    fun folders(f: PluginFormat) = emptyList<File>()
    fun open(name: String, plays: Boolean, offline: Boolean) = 0L
    fun put(target: Long, channel: Int, slot: Int, guest: Long) {}
    fun own(guest: Long, knob: Int, value: Float) {}
    fun late(guest: Long) = 0
    fun close(guest: Long) {}
}

@Composable
fun rememberHost(): Host = LocalContext.current.applicationContext.let { remember(it) { Host(it) } }

// --- Dialogs. Each gives what opens it, and is told what was chosen; nothing if the user backs out. -----------

@Composable
fun rememberOpen(kind: FileKind, onChosen: (FileRef) -> Unit): () -> Unit {
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { if (it != null) onChosen(it) }
    return { pick.launch(arrayOf(*kind.types)) }
}

@Composable
fun rememberOpenMany(kind: FileKind, onChosen: (List<FileRef>) -> Unit): () -> Unit {
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) onChosen(it) }
    return { pick.launch(arrayOf(*kind.types)) }
}

/** Takes the name to suggest. */
@Composable
fun rememberSave(kind: FileKind, onChosen: (FileRef) -> Unit): (String) -> Unit {
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(kind.types[0])) { if (it != null) onChosen(it) }
    return { save.launch(it) }
}

@Composable
fun rememberFolder(from: String? = null, onChosen: (FileRef) -> Unit): () -> Unit {
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { if (it != null) onChosen(it) }
    return { pick.launch(from?.let { DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:$it") }) }
}

/** Shows a message for a moment. */
@Composable
fun rememberToast(): (String) -> Unit {
    val context = LocalContext.current
    return { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
}

/** Runs an action once the app may use the microphone, asking if needed. [onRefused] gets a message for the user. */
@Composable
fun rememberMicrophoneAccess(onRefused: (String) -> Unit): (() -> Unit) -> Unit {
    val context = LocalContext.current
    var waiting by remember { mutableStateOf<(() -> Unit)?>(null) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) waiting?.invoke() else onRefused("RiffForge needs microphone access to record. You can allow it in Android's settings.")
        waiting = null
    }
    return { action ->
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) action()
        else { waiting = action; ask.launch(Manifest.permission.RECORD_AUDIO) }
    }
}

/** Runs an action once the app may reach devices on the same network, asking if needed. [onRefused] gets a message for the user. */
@Composable
fun rememberNetworkAccess(onRefused: (String) -> Unit): (() -> Unit) -> Unit {
    val host = rememberHost()
    var waiting by remember { mutableStateOf<(() -> Unit)?>(null) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) waiting?.invoke() else onRefused("RiffForge may not look for nearby devices. You can allow it in Android's settings.")
        waiting = null
    }
    return { action -> if (host.mayUseNetwork) action() else { waiting = action; ask.launch(Manifest.permission.ACCESS_LOCAL_NETWORK) } }
}

/** Settings that only this system has. */
@Composable
fun PlatformSettings() {}

// --- The screen ----------------------------------------------------------------------------------------------

@Composable
fun BackHandler(enabled: Boolean, onBack: () -> Unit) = androidx.activity.compose.BackHandler(enabled, onBack)

/** When the app is left, or closed. */
@Composable
fun OnLeave(f: () -> Unit) = LifecycleEventEffect(Lifecycle.Event.ON_STOP) { f() }

/** Runs [enter] when the app comes to the screen and [leave] when it goes. */
@Composable
fun WhileShown(enter: () -> Unit, leave: () -> Unit) = androidx.lifecycle.compose.LifecycleStartEffect(Unit) { enter(); onStopOrDispose { leave() } }

/** Keeps the screen from going dark for as long as this is shown. */
@Composable
fun KeepAwake() {
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(view) { view.keepScreenOn = true; onDispose { view.keepScreenOn = false } }
}

@Composable
fun painterResource(@DrawableRes id: Int): Painter = androidx.compose.ui.res.painterResource(id)

fun timeAgo(at: Long): String = "${DateUtils.getRelativeTimeSpanString(at)}"
