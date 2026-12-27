package com.riffforge.platform

import android.annotation.SuppressLint
import android.content.Context
import android.system.Os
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
    val log by lazy { File(context!!.cacheDir, "wine.log") }

    fun begin(c: Context) {
        if (context != null) return
        context = c.applicationContext
        loader = context!!.applicationInfo.nativeLibraryDir?.let { File(it, "libwine.so") }?.takeIf { it.exists() }
        if (loader == null) return
        log.delete(); wires.listFiles()?.forEach { it.delete() }  // of a run that was cut short
    }

    private val made get() = context!!.packageManager.getPackageInfo(context!!.packageName, 0).lastUpdateTime.toString()
    private val mark by lazy { File(home, "made") }
    val unpacked get() = runCatching { mark.readText() == made }.getOrDefault(false)

    /** Slow. [report] gets how much is done, from 0 to 1. */
    fun unpack(report: (Float) -> Unit) {
        if (unpacked) return
        stop()
        home.deleteRecursively()
        val size = context!!.assets.openFd("wine.zip").use { it.length }.toFloat()
        var links = ""
        Counted(context!!.assets.open("wine.zip")).let { raw ->
            ZipInputStream(raw.buffered(1 shl 16)).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    if (e.isDirectory) { File(home, e.name).mkdirs(); continue }
                    if (e.name == "links") { links = zip.readBytes().decodeToString(); continue }
                    val f = File(home, e.name); f.parentFile!!.mkdirs()
                    f.outputStream().use { zip.copyTo(it, 1 shl 16) }
                    if (!e.name.startsWith("prefix/")) f.setReadOnly()  // Android wants that of code
                    report(raw.count / size)
                }
            }
        }
        // Where one file is to stand for another: "<link>\t<to what>".
        for (l in links.lineSequence().filter { '\t' in it }) { val (at, to) = l.split('\t'); File(home, at).let { it.parentFile!!.mkdirs(); Os.symlink(to, it.path) } }
        mark.writeText(made)
    }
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
        }
    }

    /** Starts the host for plug-ins with these words. Those that are paths are turned into what Windows calls them. */
    fun program(vararg words: String): ProcessBuilder {
        keep()
        return ProcessBuilder(listOf(loader!!.path) + (listOf("$own/riffforge-plugin.exe") + words).map(::windows)).at()
    }
    internal fun windows(word: String) = if (word.startsWith("/")) "Z:" + word.replace('/', '\\') else word

    /** Has Wine stay for a while after its last program, as it takes seconds to start. */
    private fun keep() { try { ProcessBuilder(server.path, "-p120").at().redirectErrorStream(true).redirectOutput(File("/dev/null")).start() } catch (e: IOException) { logError("Wine's server did not start", e) } }

    fun note(what: String) { runCatching { log.appendText(what + "\n") } }

    fun stop() {
        if (!File(prefix, "system.reg").exists()) return
        try { ProcessBuilder(server.path, "-k").at().start().waitFor(5, TimeUnit.SECONDS) } catch (e: IOException) { logError("Wine's server did not stop", e) }
    }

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
                else -> throw IOException("Choose a .vst3, a .clap, or a .zip with one. Installers (.exe) cannot be used.")
            }
        } catch (e: IOException) { if (end == "zip") to.deleteRecursively(); throw e }
        return name
    }
}
