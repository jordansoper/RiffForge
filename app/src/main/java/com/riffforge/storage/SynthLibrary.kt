package com.riffforge.storage

import com.riffforge.model.SynthParam
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

@Serializable data class SavedPatch(val name: String, val values: Map<SynthParam, Float>)

/** Synthesizer patches made in the app, offered in every project. Tracks keep their own copy. */
class SynthLibrary(private val file: File) {
    fun load(): List<SavedPatch> = runCatching { Json.decodeFromString<List<SavedPatch>>(file.readText()) }.getOrDefault(emptyList())
    fun save(all: List<SavedPatch>) = try { file.writeText(Json.encodeToString(all)); true } catch (_: IOException) { false }
}
