package com.riffforge.share

import com.riffforge.model.Project
import com.riffforge.model.fileName
import com.riffforge.platform.logError
import com.riffforge.storage.SettingsFile
import kotlinx.serialization.Serializable
import java.io.File
import java.io.OutputStream

/** A folder of the device that stays when the app is uninstalled. */
interface Outside {
    /** What the user finds it under. */
    val where: String
    /** Puts a file there, and returns what finds it again. [old], if there is one, stays until all of the new one is written. */
    fun put(name: String, old: String?, write: (OutputStream) -> Unit): String
    /** Whether the file is still there, and this app's. */
    fun has(ref: String): Boolean
    fun delete(ref: String)
}

/** Keeps a project file of every project [outside] the app. */
class Copies(private val book: File, private val outside: Outside, private val shelves: Shelves, private val app: String) {
    /** Where the copy of a project is, and when the project had last changed when it was made. */
    @Serializable private data class Copy(val ref: String, val modified: Long)
    @Serializable private data class Book(val copies: Map<String, Copy> = emptyMap())

    val where get() = outside.where
    private val file = SettingsFile(book, Book.serializer(), Book())

    /** Whether the copy of a project is as it was when it last changed. */
    fun holds(id: String, modified: Long) = file.load().copies[id]?.let { it.modified == modified && outside.has(it.ref) } == true

    /** Copies a project, unless its copy is as new. Throws if it cannot. [read] is asked only if it has to be. */
    fun keep(id: String, modified: Long, read: () -> Project?): Unit = synchronized(lock) {
        val all = file.load(); val old = all.copies[id]; val there = old?.takeIf { outside.has(it.ref) }
        if (there?.modified == modified) return
        val p = read() ?: return
        if (shelves.size(p) > shelves.space - Spare) throw ShareException("There is not enough space.")
        val ref = outside.put(p.name.fileName() + ProjectEnding, there?.ref) { ProjectFile.write(it, id, p, modified, app, shelves) }
        if (!file.save(Book(all.copies + (id to Copy(ref, modified))))) throw ShareException("There is not enough space.")
    }

    /** Deletes the copy of a project that was deleted. */
    fun forget(id: String): Unit = synchronized(lock) {
        val all = file.load(); val old = all.copies[id] ?: return
        runCatching { if (outside.has(old.ref)) outside.delete(old.ref) }.onFailure { logError("A copy could not be deleted", it) }
        file.save(Book(all.copies - id))
    }

    private companion object {
        /** The screen may be opened again before the last one has finished. */
        val lock = Any()
        const val Spare = 256L shl 20
    }
}
