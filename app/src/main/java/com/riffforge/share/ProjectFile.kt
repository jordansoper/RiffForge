package com.riffforge.share

import com.riffforge.model.Project
import com.riffforge.model.unfrozen
import com.riffforge.storage.decodeProject
import com.riffforge.storage.encodeProject
import com.riffforge.storage.readUpTo
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** What project files end in. */
const val ProjectEnding = ".riffforge"

/** A project that was read from a file, with its files in the libraries. */
class Unpacked(val id: String, val project: Project, val modified: Long)

/** A project with everything it needs as one file: a zip with "project.json", an [Offer], and the files, numbered as the offer lists them. */
object ProjectFile {
    private const val Index = "project.json"
    private const val MaxIndex = 64 shl 20
    private const val Spare = 64L shl 20
    private val json = Json { ignoreUnknownKeys = true }

    /** Closes [to]. */
    fun write(to: OutputStream, id: String, p: Project, modified: Long, app: String, shelves: Shelves) = ZipOutputStream(to.buffered(1 shl 16)).use { zip ->
        zip.setLevel(Deflater.BEST_SPEED)
        val sent = p.unfrozen(); val items = shelves.pack(sent)
        zip.putNextEntry(ZipEntry(Index)); zip.write(json.encodeToString(Offer.serializer(), Offer(id, modified, app, encodeProject(sent), items)).encodeToByteArray()); zip.closeEntry()
        items.forEachIndexed { i, item -> zip.putNextEntry(ZipEntry("files/$i")); shelves.file(item.shelf, item.name).inputStream().use { it.copyTo(zip, 1 shl 16) }; zip.closeEntry() }
    }

    /** Which project a file has, and when that last changed, or null if it is not a project file. Closes [from]. */
    fun about(from: InputStream): Pair<String, Long>? = runCatching {
        ZipInputStream(from.buffered(1 shl 16)).use { zip ->
            if (zip.nextEntry?.name != Index) return null
            json.decodeFromString(About.serializer(), zip.readUpTo(MaxIndex).decodeToString()).let { it.id to it.modified }
        }
    }.getOrNull()
    @Serializable private class About(val id: String, val modified: Long)

    /** Puts the files in the libraries. If anything is wrong nothing stays there, and this throws with a readable message. Closes [from]. */
    fun read(from: InputStream, app: String, shelves: Shelves): Unpacked = ZipInputStream(from.buffered(1 shl 16)).use { zip ->
        val notOurs = "This is not a RiffForge project file."
        val parts = HashMap<Int, File>(); val put = ArrayList<File>(); var good = false
        try {
            if (zip.nextEntry?.name != Index) throw ShareException(notOurs)
            val bytes = zip.readUpTo(MaxIndex + 1); if (bytes.size > MaxIndex) throw ShareException("The project is too large.")
            val offer = try { json.decodeFromString(Offer.serializer(), bytes.decodeToString()) } catch (_: IllegalArgumentException) { throw ShareException(notOurs) }
            if (later(offer.app, app)) throw ShareException("This project is from RiffForge ${offer.app}, which is newer than $app here. Update the app first.")
            val p = try { decodeProject(offer.project) } catch (_: IllegalArgumentException) { throw ShareException("The project in this file could not be read.") }
            val names = HashMap<Pair<Shelf, String>, String>()
            offer.items.forEach { i -> shelves.same(i)?.let { names[i.shelf to i.name] = it } }
            val missing = offer.items.filter { (it.shelf to it.name) !in names }
            if (missing.any { it.size < 0 } || missing.sumOf { it.size } > shelves.space - Spare) throw ShareException("There is not enough space for this project.")
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = (zip.nextEntry ?: break).name.removePrefix("files/").toIntOrNull(); val i = n?.let(offer.items::getOrNull) ?: continue
                if (i !in missing || n in parts) continue
                val part = shelves.part(i); parts[n] = part; var size = 0L
                part.outputStream().use { f -> while (true) { val k = zip.read(buffer); if (k < 0) break; size += k; if (size > i.size) break; f.write(buffer, 0, k) } }
                if (size != i.size || !shelves.holds(part, i)) throw ShareException("“${i.name}” in this file is damaged.")
            }
            missing.find { offer.items.indexOf(it) !in parts }?.let { throw ShareException("“${it.name}” is missing from this file.") }
            parts.forEach { (n, part) -> val i = offer.items[n]; names[i.shelf to i.name] = shelves.put(i, part).also { put += shelves.file(i.shelf, it) } }
            good = true
            Unpacked(offer.id, p.withFiles(names), offer.modified)
        } catch (_: ZipException) { throw ShareException("This file is damaged.") } catch (_: java.io.EOFException) { throw ShareException("This file is not complete.") }
        finally { parts.values.forEach { it.delete() }; if (!good) put.forEach { it.delete() } }
    }
}

/** Whether an id is one that this app gives, and so is safe as a file name. */
internal fun isProjectId(id: String) = Regex("p\\d{1,19}").matches(id)
