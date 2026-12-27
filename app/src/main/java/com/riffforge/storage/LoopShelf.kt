package com.riffforge.storage

import com.riffforge.model.SongLoop
import com.riffforge.platform.AtomicFile
import com.riffforge.platform.logError
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

/** The player's own loops, and which of all loops have a mark by them: by name, after [Own] if it is the player's. Audio stays in the audio library. */
@Serializable data class LoopShelf(val loops: List<SongLoop> = emptyList(), val favourites: Set<String> = emptySet()) { companion object { const val Own = "own:" } }

class LoopShelfFile(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true }
    fun load(): LoopShelf {
        if (!file.exists()) return LoopShelf()
        return try { json.decodeFromString(LoopShelf.serializer(), file.readText()) } catch (e: Exception) {
            // Perhaps from a later version. It must not be written over.
            logError("The loops are unreadable; keeping them aside", e)
            file.renameTo(File(file.path + "-unreadable-${System.currentTimeMillis()}"))
            LoopShelf()
        }
    }
    fun save(s: LoopShelf): Boolean {
        val to = AtomicFile(file)
        return try {
            val out = to.startWrite()
            try { out.write(json.encodeToString(LoopShelf.serializer(), s).encodeToByteArray()); to.finishWrite(out); true } catch (e: IOException) { to.failWrite(out); throw e }
        } catch (_: IOException) { false }
    }
}
