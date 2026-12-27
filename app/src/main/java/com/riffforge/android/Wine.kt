package com.riffforge.platform

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.system.Os
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/**
 * Runs Windows programs, in RiffForge-fex only: fex/README.md says how. Android starts programs from the folder of the
 * app's libraries alone, so Wine's own two are there. The rest of it is unpacked from the assets.
 */
@SuppressLint("StaticFieldLeak") // the application's
object Wine {
    private var context: Context? = null
    private val libraries by lazy { File(context!!.applicationInfo.nativeLibraryDir) }
    private val server by lazy { File(libraries, "libwineserver.so") }
    private val home by lazy { File(context!!.noBackupFilesDir, "wine") }
    private val prefix by lazy { File(home, "prefix") }
    /** The program that runs plug-ins. Null in the app proper, which has no Wine. */
    var loader: File? = null; private set
    /** Plug-ins that came with the app, and those that the player added. */
    val own by lazy { File(home, "x64") }
    val added by lazy { File(context!!.filesDir, "plugins").apply { mkdirs() } }
    val wires by lazy { File(context!!.noBackupFilesDir, "wires").apply { mkdirs() } }
    /** Where installers put plug-ins: for everyone, and for one user. */
    val installed get() = listOf("Program Files/Common Files", "users/player/AppData/Local/Programs/Common").map { File(prefix, "drive_c/$it") }
    val log by lazy { File(context!!.cacheDir, "wine.log") }

    fun begin(c: Context) {
        if (context != null) return
        context = c.applicationContext
        loader = context!!.applicationInfo.nativeLibraryDir?.let { File(it, "libwine.so") }?.takeIf { it.exists() }
        if (loader == null) return
        log.delete(); WineScreen.begin(context!!)
        wires.listFiles()?.forEach { it.delete() }  // of a run that was cut short
    }

    private val made get() = context!!.packageManager.getPackageInfo(context!!.packageName, 0).lastUpdateTime.toString()
    private val mark by lazy { File(home, "made") }
    val unpacked get() = runCatching { mark.readText() == made }.getOrDefault(false)

    /** Slow. [report] gets how much is done, from 0 to 1. */
    fun unpack(report: (Float) -> Unit) {
        if (unpacked) return
        stop()
        // What the player installed stays, and so does what Windows knows of it.
        val kept = runCatching { File(prefix, "kind").readText() == Kind }.getOrDefault(false)
        if (kept) { mark.delete(); listOf("lib", "share", "x64").forEach { File(home, it).deleteRecursively() } } else home.deleteRecursively()
        val size = context!!.assets.openFd("wine.zip").use { it.length }.toFloat()
        var links = ""
        Counted(context!!.assets.open("wine.zip")).let { raw ->
            ZipInputStream(raw.buffered(1 shl 16)).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    if (e.isDirectory) { File(home, e.name).mkdirs(); continue }
                    if (kept && e.name.startsWith("prefix/") && e.name.endsWith(".reg")) continue
                    if (e.name == "links") { links = zip.readBytes().decodeToString(); continue }
                    val f = File(home, e.name); f.parentFile!!.mkdirs()
                    if (kept) f.delete()  // it may be a link to another
                    f.outputStream().use { zip.copyTo(it, 1 shl 16) }
                    if (!e.name.startsWith("prefix/")) f.setReadOnly()  // Android wants that of code
                    report(raw.count / size)
                }
            }
        }
        // Where one file is to stand for another: "<link>\t<to what>".
        for (l in links.lineSequence().filter { '\t' in it }) { val (at, to) = l.split('\t'); File(home, at).let { it.parentFile!!.mkdirs(); it.delete(); Os.symlink(to, it.path) } }
        File(prefix, "kind").writeText(Kind)
        mark.writeText(made)
    }
    /** Of the folder that Windows has. Another cannot be brought up to date, and is made anew. */
    private const val Kind = "2"

    private class Counted(private val from: InputStream) : InputStream() {
        var count = 0L; private set
        override fun read() = from.read().also { if (it >= 0) count++ }
        override fun read(b: ByteArray, off: Int, len: Int) = from.read(b, off, len).also { if (it > 0) count += it }
        override fun close() = from.close()
    }

    private fun ProcessBuilder.at() = apply {
        directory(home)
        environment().apply {
            clear()
            val unix = "$home/lib/wine/aarch64-unix"
            putAll(mapOf("PATH" to "/system/bin", "ANDROID_ROOT" to "/system", "ANDROID_DATA" to "/data", "HOME" to home.path, "USER" to "player", "TMPDIR" to context!!.cacheDir.path, "LD_LIBRARY_PATH" to unix,
                "WINEPREFIX" to prefix.path, "WINESERVER" to server.path, "WINEANDROIDNLS" to "$home/share/wine/nls", "WINENTDLL" to "$unix/ntdll.so", "WINEANDROIDLOADER" to loader!!.path, "WINEDEBUG" to "err+all,fixme-all"))
            WineScreen.path?.let { put("RIFFSCREEN", it) }
            put("MESA_SHADER_CACHE_DIR", File(context!!.cacheDir, "mesa").path)
            if (!byChip) put("LIBGL_ALWAYS_SOFTWARE", "1")
        }
    }

    /** Starts the host for plug-ins with these words, or without [host] the program that is the first. Those that are paths are turned into what Windows calls them. */
    fun program(vararg words: String, host: Boolean = true): ProcessBuilder {
        keep()
        return ProcessBuilder(listOf(loader!!.path) + (if (host) listOf("$own/riffforge-plugin.exe") + words else words.toList()).map(::windows)).at()
    }
    internal fun windows(word: String) = if (word.startsWith("/")) "Z:" + word.replace('/', '\\') else word

    /** Has Wine stay for a while after its last program, as it takes seconds to start. */
    private fun keep() { try { ProcessBuilder(server.path, "-p120").at().redirectErrorStream(true).redirectOutput(File("/dev/null")).start() } catch (e: IOException) { logError("Wine's server did not start", e) } }

    // --- Drawing ---------------------------------------------------------------------------------------------------

    /** Something that can draw the windows of plug-ins that use Direct2D, Direct3D or OpenGL, and how long it takes for a large one. */
    data class Draws(val name: String, val version: String, val ms: Double)
    /** The graphics chip, if it can, and the processor. Null until [measure] has tried them. */
    var chip by mutableStateOf<Draws?>(null); private set
    var processor by mutableStateOf<Draws?>(null); private set
    var measured by mutableStateOf(false); private set
    var byChip by mutableStateOf(false); private set
    private val drawn by lazy { File(context!!.noBackupFilesDir, "draws") }

    /** Finds out who draws faster. Another Android may have another driver, so that it is asked again. Slow the first time. */
    @Synchronized fun measure() {
        if (measured || loader == null) return
        val here = "$made ${Build.FINGERPRINT}"
        val kept = runCatching { drawn.readLines() }.getOrDefault(emptyList())
        if (kept.size == 4 && kept[0] == here) { chip = draws(kept[1]); processor = draws(kept[2]); byChip = kept[3] == "chip" && chip != null } else {
            processor = draws(ask(false)); chip = draws(ask(true))?.takeIf { it.name.startsWith("zink", true) }
            byChip = chip?.let { c -> processor?.let { c.ms < it.ms } ?: true } ?: false
            keep(here)
        }
        measured = true
    }
    /** From the next start of a plug-in on. */
    fun drawBy(chip: Boolean) { byChip = chip && this.chip != null; keep("$made ${Build.FINGERPRINT}") }
    private fun keep(here: String) { runCatching { drawn.writeText(listOf(here, line(chip), line(processor), if (byChip) "chip" else "processor").joinToString("\n")) } }
    private fun line(d: Draws?) = d?.let { "${it.name}|${it.version}|${it.ms}" } ?: "none"
    internal fun draws(said: String): Draws? = said.trim().split('|').takeIf { it.size == 3 }?.let { (name, version, ms) -> ms.toDoubleOrNull()?.let { Draws(name, version, it) } }
    private fun ask(chip: Boolean): String = try {
        val out = File(context!!.cacheDir, "draws.txt")
        val p = ProcessBuilder(File(libraries, "libdraws.so").path).at().apply { if (chip) environment().remove("LIBGL_ALWAYS_SOFTWARE") else environment()["LIBGL_ALWAYS_SOFTWARE"] = "1" }
            .redirectOutput(out).redirectError(ProcessBuilder.Redirect.appendTo(log)).start()
        if (!p.waitFor(20, TimeUnit.SECONDS)) { p.destroyForcibly(); note("The ${if (chip) "graphics chip" else "processor"} did not finish drawing.") }
        else if (p.exitValue() != 0) note("Drawing by the ${if (chip) "graphics chip" else "processor"} ended with ${p.exitValue()}.")
        out.readText()
    } catch (e: IOException) { note("Drawing could not be tried: ${e.message}"); "" }

    fun note(what: String) { runCatching { log.appendText(what + "\n") } }

    fun stop() {
        if (!File(prefix, "system.reg").exists()) return
        try { ProcessBuilder(server.path, "-k").at().start().waitFor(5, TimeUnit.SECONDS) } catch (e: IOException) { logError("Wine's server did not stop", e) }
    }

    // --- Installers ------------------------------------------------------------------------------------------------

    /** What is being done, in words. Null when no installer runs. */
    var installing by mutableStateOf<String?>(null); private set

    /** Runs an installer until it ends. The player answers it in its windows. Slow. Throws with a readable message. */
    fun install(host: Host, ref: FileRef) {
        if (installing != null) throw IOException("Another installer is running.")
        val name = (host.name(ref) ?: "setup.exe").replace(Regex("[^\\w .()-]"), "_")
        installing = "Copying $name…"
        val at = File(home, "install").apply { deleteRecursively(); mkdirs() }
        try {
            val file = File(at, name)
            host.read(ref).use { i -> file.outputStream().use { i.copyTo(it, 1 shl 16) } }
            run("Installing $name", if (name.endsWith(".msi", true)) listOf("msiexec", "/i", file.path) else listOf(file.path))
        } finally { installing = null; at.deleteRecursively() }
    }
    /** Shows Windows' list of what is installed, to take some away. */
    fun uninstall() {
        if (installing != null) throw IOException("An installer is running.")
        try { run("Installed programs", listOf("uninstaller")) } finally { installing = null }
    }
    private fun run(what: String, words: List<String>) {
        installing = what
        val begun = System.nanoTime()
        val said = program(*words.toTypedArray(), host = false).apply { environment()["RIFFINSTALL"] = "1" }.redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(log)).start().waitFor()
        while (installers().isNotEmpty()) Thread.sleep(500)  // some only start another
        note("$what ended with $said")
        if (said != 0 && System.nanoTime() - begun < 3e9.toLong()) throw IOException("It could not be started ($said).")
    }
    /** The processes that came of an installer. Windows' own stay, though it may have been the first to need them. */
    private fun installers() = File("/proc").listFiles { f -> f.name.all(Char::isDigit) }.orEmpty().filter { f ->
        try { "RIFFINSTALL=1" in File(f, "environ").readText().split('\u0000') && File(f, "cmdline").readText().let { it.isNotEmpty() && !it.contains("\\system32\\", true) } } catch (_: IOException) { false }
    }.map { it.name.toInt() }
    fun stopInstall() { installers().forEach(android.os.Process::killProcess) }

    /** Takes in a plug-in, or a zip with some. Slow. Throws with a readable message. */
    fun add(host: Host, ref: FileRef): String {
        val name = (host.name(ref) ?: "plug-in").replace(Regex("[^\\w .()-]"), "_")
        val end = name.substringAfterLast('.', "").lowercase()
        val to = File(added, name)
        try {
            when (end) {
                "clap", "vst3" -> host.read(ref).use { i -> to.outputStream().use { i.copyTo(it) } }
                "zip" -> {
                    to.deleteRecursively()
                    ZipInputStream(host.read(ref).buffered()).use { zip ->
                        while (true) {
                            val e = zip.nextEntry ?: break
                            val f = File(to, e.name.replace('\\', '/'))
                            if (!f.canonicalPath.startsWith(to.canonicalPath + "/")) throw IOException("That file is not a usual zip.")
                            if (e.isDirectory) f.mkdirs() else { f.parentFile!!.mkdirs(); f.outputStream().use { zip.copyTo(it) } }
                        }
                    }
                    if (to.walk().none { it.extension.lowercase() in setOf("clap", "vst3") }) throw IOException("There is no VST3 or CLAP in that zip.")
                }
                else -> throw IOException("Choose a .vst3, a .clap, a .zip with one, or an installer (.exe or .msi).")
            }
        } catch (e: IOException) { if (end == "zip") to.deleteRecursively(); throw e }
        return name
    }
}
