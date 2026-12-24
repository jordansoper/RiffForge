package com.riffforge.storage

import com.riffforge.platform.AtomicFile
import com.riffforge.platform.logError
import com.riffforge.model.Project
import com.riffforge.model.MasterSlot
import com.riffforge.model.audioFiles
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

private val json = Json { ignoreUnknownKeys = true }

fun encodeProject(p: Project) = json.encodeToString(Project.serializer(), p)
fun decodeProject(s: String) = json.decodeFromString(Project.serializer(), s).let { p ->
    // The master's channel was lower when there were fewer buses.
    if (p.master.slot == MasterSlot) p else p.copy(master = p.master.copy(slot = MasterSlot))
}

@Serializable private class Title(val name: String = "Untitled")

data class ProjectEntry(val id: String, val name: String, val modified: Long)

/** One autosaved file per project. AtomicFile keeps the previous version if a write is cut short. */
class ProjectStore(private val home: File) {
    private val dir = File(home, "projects").apply { mkdirs() }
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
    fun list(): List<ProjectEntry> = dir.listFiles().orEmpty().filter { it.extension == "json" }.mapNotNull { f ->
        runCatching { ProjectEntry(f.nameWithoutExtension, json.decodeFromString(Title.serializer(), f.readText()).name, f.lastModified()) }.getOrNull()
    }.sortedByDescending { it.modified }

    fun load(id: String): Project? {
        if (!file(id).exists()) return null
        // Only for what the file is to blame for: an Error is the app's own fault, and must not cost anyone a project.
        return try { decodeProject(AtomicFile(file(id)).readFully().decodeToString()) } catch (it: Exception) {
            logError("Project file is unreadable; keeping it aside", it)
            file(id).renameTo(File(home, "project-unreadable-${System.currentTimeMillis()}.json"))
            null
        }
    }

    @Synchronized
    fun save(id: String, p: Project) {
        val target = AtomicFile(file(id))
        try {
            val out = target.startWrite()
            try {
                out.write(encodeProject(p).encodeToByteArray())
                target.finishWrite(out)
            } catch (e: java.io.IOException) { target.failWrite(out); throw e }
        } catch (e: java.io.IOException) { logError("Autosave failed", e) }
    }

    /** Deletes a project. Returns the audio files that only it used. */
    @Synchronized
    fun delete(id: String): Set<String> {
        val used = load(id)?.audioFiles().orEmpty()
        AtomicFile(file(id)).delete()
        val others = dir.listFiles().orEmpty().filter { it.extension == "json" }.map { f -> runCatching { decodeProject(f.readText()) }.getOrNull() }
        if (others.any { it == null }) return emptySet()  // no telling what an unreadable one needs
        return used - others.flatMap { it!!.audioFiles() }.toSet()
    }
}
