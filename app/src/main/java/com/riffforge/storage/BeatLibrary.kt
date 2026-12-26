package com.riffforge.storage

import com.riffforge.model.DrumLoop
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

/** Beats and fills made in the app, offered in every project. Projects keep their own copies. */
class BeatLibrary(private val file: File) {
    fun load(): List<DrumLoop> = runCatching { Json.decodeFromString<List<DrumLoop>>(file.readText()) }.getOrDefault(emptyList())
    fun save(all: List<DrumLoop>) = try { file.writeText(Json.encodeToString(all)); true } catch (_: IOException) { false }
}
