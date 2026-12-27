package com.riffforge.storage

import com.riffforge.model.Feel
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

/** Feels taken from regions, offered in every project. */
class FeelLibrary(private val file: File) {
    fun load(): List<Feel> = runCatching { Json.decodeFromString<List<Feel>>(file.readText()).filter { it.grid > 0 && it.steps.isNotEmpty() } }.getOrDefault(emptyList())
    fun save(all: List<Feel>) = try { file.writeText(Json.encodeToString(all)); true } catch (_: IOException) { false }
}
