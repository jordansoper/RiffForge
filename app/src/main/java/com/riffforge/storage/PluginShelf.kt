package com.riffforge.storage

import com.riffforge.model.Hosted
import com.riffforge.model.PluginFormat
import com.riffforge.platform.AtomicFile
import com.riffforge.platform.PluginPrograms
import com.riffforge.platform.logError
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** A plug-in from another maker that is on this computer. */
@Serializable data class FoundPlugin(
    val format: PluginFormat, val id: String, val name: String, val maker: String, val version: String, val kind: String, val plays: Boolean, val path: String,
) { val hosted get() = Hosted(format, id, name, maker, plays) }

/** What was in a file when it was last looked into, and had changed at [time]. */
@Serializable data class ScannedFile(val format: PluginFormat, val path: String, val time: Long, val found: List<FoundPlugin>, val error: String? = null)

/** [folders] are the player's own, besides where installers put plug-ins. */
@Serializable data class PluginList(val files: List<ScannedFile> = emptyList(), val folders: List<String> = emptyList(), val scanned: Boolean = false)

/** Knows the plug-ins on this computer. Each file is looked into by a program of its own, as some do not survive it. */
class PluginShelf(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true }

    /** It can always be made again. */
    fun load(): PluginList = if (!file.exists()) PluginList() else try { json.decodeFromString(PluginList.serializer(), file.readText()) } catch (e: Exception) { logError("The list of plug-ins is unreadable", e); PluginList() }
    fun save(l: PluginList) {
        val to = AtomicFile(file)
        try {
            val out = to.startWrite()
            try { out.write(json.encodeToString(PluginList.serializer(), l).encodeToByteArray()); to.finishWrite(out) } catch (e: IOException) { to.failWrite(out); throw e }
        } catch (e: IOException) { logError("The list of plug-ins was not saved", e) }
    }

    /** Looks for plug-ins, and into those files that are new or have changed, or with [all] into every one. Slow. [report] gets the name of each. */
    fun scan(old: PluginList, all: Boolean, report: (String) -> Unit): PluginList {
        val known = old.files.associateBy { it.format to it.path }
        val files = PluginPrograms.formats.flatMap { f ->
            if (f == PluginFormat.Au) listOf(f to "-")  // the system keeps the list of those
            else (PluginPrograms.folders(f) + old.folders.map(::File)).distinct().flatMap { files(it, ".${f.key}") }.distinct().map { f to it.path }
        }
        return old.copy(scanned = true, files = files.map { (f, path) ->
            val time = if (f == PluginFormat.Au) 0 else changed(File(path))
            known[f to path]?.takeIf { !all && f != PluginFormat.Au && it.time == time } ?: look(f, path, time, report)
        })
    }

    /** A plug-in is a file, or a folder with one in it, which is not gone into. */
    private fun files(dir: File, ending: String, depth: Int = 5): List<File> = dir.listFiles().orEmpty().sortedBy { it.name.lowercase() }.flatMap {
        if (it.name.endsWith(ending, true)) listOf(it) else if (it.isDirectory && depth > 0) files(it, ending, depth - 1) else emptyList()
    }

    /** Of a bundle, the latest of what is in it: replacing a file in it does not touch the folder. */
    private fun changed(f: File): Long = if (f.isDirectory) f.walkTopDown().maxDepth(4).maxOf { it.lastModified() } else f.lastModified()

    private fun look(f: PluginFormat, path: String, time: Long, report: (String) -> Unit): ScannedFile {
        report(if (f == PluginFormat.Au) f.label + "s" else File(path).name)
        val found = ArrayList<FoundPlugin>(); var error: String? = "It stopped working."
        try {
            val p = PluginPrograms.program("scan", f.key, path).redirectError(PluginPrograms.log).start()
            val reader = Thread {
                runCatching {
                    p.inputStream.bufferedReader(Charsets.UTF_8).forEachLine { line ->
                        val w = line.split('\t')
                        if (w[0] == "found" && w.size >= 7) found += FoundPlugin(f, w[1], w[2], w[3], w[4], w[5], w[6] == "1", path)
                        else if (w[0] == "done") error = null else if (w[0] == "error") error = w.getOrNull(1) ?: error
                    }
                }
            }.apply { isDaemon = true; start() }
            p.outputStream.close()
            if (!p.waitFor(if (f == PluginFormat.Au) 60 else 20, TimeUnit.SECONDS)) { p.destroyForcibly(); error = "It took too long." }
            reader.join(2000)
            if (error != null) PluginPrograms.gone(File(path).name, p)
        } catch (e: IOException) { error = e.message }
        return ScannedFile(f, path, time, found.toList(), error)
    }
}

/** Where what plug-ins say to nobody goes. */
internal val Nowhere = File(if ("windows" in System.getProperty("os.name").orEmpty().lowercase()) "NUL" else "/dev/null")
