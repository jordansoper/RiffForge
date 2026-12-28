package com.riffforge.storage

import com.riffforge.platform.AtomicFile
import com.riffforge.platform.logError
import com.riffforge.model.Project
import com.riffforge.model.renumbered
import com.riffforge.model.unfrozen
import com.riffforge.model.audioFiles
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

private val json = Json { ignoreUnknownKeys = true }

fun encodeProject(p: Project) = json.encodeToString(Project.serializer(), p)
fun decodeProject(s: String) = json.decodeFromString(Project.serializer(), s).renumbered()

@Serializable private class Title(val name: String = "Untitled")

/** A project as it once was. One without a [label] was kept by itself. */
@Serializable private class Kept(val label: String? = null, val project: Project)
@Serializable private class KeptAbout(val label: String? = null, val project: Contents) {
    @Serializable class Contents(val tracks: List<Row> = emptyList()); @Serializable class Row(val regions: List<Nothingness> = emptyList()); @Serializable class Nothingness
}
/** [at] tells them apart, and is when it was like that. */
data class Version(val at: Long, val label: String?, val tracks: Int, val regions: Int)

data class ProjectEntry(val id: String, val name: String, val modified: Long)

/** One autosaved file per project. AtomicFile keeps the previous version if a write is cut short. */
class ProjectStore(private val home: File, private val now: () -> Long = System::currentTimeMillis) {
    private val dir = File(home, "projects").apply { mkdirs() }
    private val templateDir = File(home, "templates")
    private val versionDir = File(home, "versions")
    private val currentFile = File(home, "current-project")

    /** The project to open at launch. */
    var current: String?
        get() = runCatching { currentFile.readText() }.getOrNull()?.takeIf { file(it).exists() } ?: list().firstOrNull()?.id
        set(id) { runCatching { if (id == null) currentFile.delete() else currentFile.writeText(id) } }

    init {
        // Versions up to 0.4 had a single project.
        val old = File(home, "project.json")
        if (old.exists()) { val id = newId(); if (old.renameTo(file(id))) current = id }
        restore()
    }

    /** Puts back projects that were set aside but can be read. Version 0.6 did that to sound ones with plug-ins. */
    private fun restore() {
        val back = home.listFiles().orEmpty().filter { it.name.startsWith("project-unreadable-") }.sortedBy { it.name }.mapNotNull { f ->
            try { decodeProject(f.readText()) } catch (_: Exception) { return@mapNotNull null }
            newId().takeIf { f.renameTo(file(it)) }
        }
        restored = back.size
        // In its place there was an empty project.
        val open = current?.let { runCatching { decodeProject(file(it).readText()) }.getOrNull() }
        if (back.isNotEmpty() && (open == null || open.tracks.isEmpty())) current = back.last()
    }
    /** How many projects were put back at this launch. */
    var restored = 0; private set

    private fun file(id: String) = File(dir, "$id.json")
    fun newId(): String = generateSequence(System.currentTimeMillis()) { it + 1 }.map { "p$it" }.first { !file(it).exists() }

    /** Newest first. */
    fun list() = entries(dir).sortedByDescending { it.modified }
    private fun entries(dir: File): List<ProjectEntry> = dir.listFiles().orEmpty().filter { it.extension == "json" }.mapNotNull { f ->
        runCatching { ProjectEntry(f.nameWithoutExtension, json.decodeFromString(Title.serializer(), f.readText()).name, f.lastModified()) }.getOrNull()
    }

    fun load(id: String): Project? {
        if (!file(id).exists()) return null
        // Only for what the file is to blame for: an Error is the app's own fault, and must not cost anyone a project.
        return try { decodeProject(AtomicFile(file(id)).readFully().decodeToString()) } catch (it: Exception) {
            logError("Project file is unreadable; keeping it aside", it)
            file(id).renameTo(File(home, "project-unreadable-${System.currentTimeMillis()}.json"))
            null
        }
    }

    /** As it is on disk, for copying. Unlike [load] this never moves the file, nor gets in the way of a save. */
    fun peek(id: String): Project? = runCatching { decodeProject(file(id).readText()) }.getOrNull()

    fun modified(id: String) = file(id).lastModified()

    /** Leaves the file alone if nothing has changed, so that its time says when something last did. False if it could not be written. [modified] is for a project that was changed elsewhere. */
    @Synchronized
    fun save(id: String, p: Project, modified: Long? = null) = write(file(id), p, modified) { runCatching { keepBefore(id) }.onFailure { logError("A version could not be kept", it) } }

    /** Calls [before] unless there is nothing to change. */
    private fun write(to: File, p: Project, modified: Long?, before: () -> Unit = {}) = write(to, encodeProject(p).encodeToByteArray(), modified, before)
    private fun write(to: File, bytes: ByteArray, modified: Long?, before: () -> Unit = {}): Boolean {
        val target = AtomicFile(to)
        if (to.let { it.length() == bytes.size.toLong() && runCatching { it.readBytes() }.getOrNull().contentEquals(bytes) }) return true
        before()
        return try {
            val out = target.startWrite()
            try {
                out.write(bytes)
                target.finishWrite(out)
                if (modified != null) to.setLastModified(modified.coerceIn(1, System.currentTimeMillis()))
                true
            } catch (e: java.io.IOException) { target.failWrite(out); throw e }
        } catch (e: java.io.IOException) { logError("Autosave failed", e); false }
    }

    /** Deletes a project. Returns the audio files that only it used. */
    @Synchronized
    fun delete(id: String): Set<String> {
        val used = load(id)?.audioFiles().orEmpty() + versionFiles(id).flatMap { f -> runCatching { read(f).project.audioFiles() }.getOrDefault(emptySet()) }
        AtomicFile(file(id)).delete()
        File(versionDir, id).deleteRecursively()
        return unused(used)
    }

    /** Those of these audio files that no project, version or template uses. */
    @Synchronized
    fun unused(used: Set<String>): Set<String> {
        if (used.isEmpty()) return used
        val others = listOf(dir, templateDir).flatMap { it.listFiles().orEmpty().toList() }.filter { it.extension == "json" }.map { f -> runCatching { decodeProject(f.readText()) }.getOrNull() } +
            versionDir.listFiles().orEmpty().flatMap { versionFiles(it.name) }.map { f -> runCatching { read(f).project }.getOrNull() }
        if (others.any { it == null }) return emptySet()  // no telling what an unreadable one needs
        return used - others.flatMap { it!!.audioFiles() }.toSet()
    }

    // --- Versions: what a project was like before -----------------------------------------------------

    private fun versionFiles(id: String) = File(versionDir, id).listFiles().orEmpty().filter { it.extension == "json" && it.nameWithoutExtension.toLongOrNull() != null }.sortedByDescending { it.nameWithoutExtension.toLong() }
    private fun read(f: File) = json.decodeFromString(Kept.serializer(), f.readText()).let { Kept(it.label, it.project.renumbered()) }

    /** Newest first. */
    fun versions(id: String): List<Version> = versionFiles(id).mapNotNull { f -> runCatching { json.decodeFromString(KeptAbout.serializer(), f.readText()) }.getOrNull()?.let { v -> Version(f.nameWithoutExtension.toLong(), v.label, v.project.tracks.size, v.project.tracks.sumOf { it.regions.size }) } }
    fun version(id: String, at: Long): Project? = runCatching { read(File(File(versionDir, id), "$at.json")).project }.getOrNull()

    /** Frozen tracks are worked out again, rather than keep the files they played from. */
    @Synchronized
    fun saveVersion(id: String, p: Project, label: String?, at: Long = now()): Boolean {
        val dir = File(versionDir, id).apply { mkdirs() }
        val f = generateSequence(at) { it + 1 }.map { File(dir, "$it.json") }.first { !it.exists() }
        return write(f, json.encodeToString(Kept.serializer(), Kept(label, p.unfrozen())).encodeToByteArray(), null)
    }

    /** Its recordings stay in the audio library, as Undo may still need them. */
    @Synchronized
    fun deleteVersion(id: String, at: Long) { File(File(versionDir, id), "$at.json").delete() }

    /** Keeps what is about to be replaced, if the last version is some time ago. So there always is what a project was like before today. */
    private fun keepBefore(id: String) {
        val f = file(id).takeIf { it.exists() } ?: return
        val last = versionFiles(id).firstOrNull()?.nameWithoutExtension?.toLong() ?: id.drop(1).toLongOrNull() ?: 0
        if (now() - last < Between) return
        val old = runCatching { decodeProject(f.readText()) }.getOrNull()?.takeIf { it.tracks.isNotEmpty() } ?: return
        // As of when it was like that, unless a version was saved since.
        if (!saveVersion(id, old, null, maxOf(f.lastModified(), last + 1).coerceAtMost(now()))) return
        thin(id)
    }
    /** Of those kept by themselves the newest stay, and of older ones the last of each day. */
    private fun thin(id: String) {
        val own = versionFiles(id).filter { f -> runCatching { json.decodeFromString(KeptAbout.serializer(), f.readText()).label }.getOrDefault("") == null }
        val zone = java.util.TimeZone.getDefault()
        val older = own.drop(Newest); val days = older.distinctBy { it.nameWithoutExtension.toLong().let { t -> Math.floorDiv(t + zone.getOffset(t), 86_400_000L) } }.take(Days)
        (older - days.toSet()).forEach { it.delete() }
    }

    private companion object { const val Between = 600_000L; const val Newest = 20; const val Days = 30 }

    // --- Templates: projects that others are started from ----------------------------------------------

    fun templates() = entries(templateDir).sortedBy { it.name.lowercase() }

    /** One of the same name is replaced. */
    @Synchronized
    fun saveTemplate(p: Project): Boolean {
        templateDir.mkdirs()
        val id = templates().find { it.name.equals(p.name, true) }?.id ?: generateSequence(System.currentTimeMillis()) { it + 1 }.map { "t$it" }.first { !File(templateDir, "$it.json").exists() }
        return write(File(templateDir, "$id.json"), p, null)
    }
    fun template(id: String): Project? = runCatching { decodeProject(File(templateDir, "$id.json").readText()) }.getOrNull()

    /** Returns the audio files that only it used. */
    @Synchronized
    fun deleteTemplate(id: String): Set<String> {
        val used = template(id)?.audioFiles().orEmpty()
        File(templateDir, "$id.json").delete()
        return unused(used)
    }
}
