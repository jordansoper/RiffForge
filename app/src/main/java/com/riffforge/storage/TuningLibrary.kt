package com.riffforge.storage

import com.riffforge.model.Tuning
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

@Serializable data class SavedTuning(val bass: Boolean, val tuning: Tuning)

/** Tunings made in the app, offered in every project. Tracks keep their own copy. */
class TuningLibrary(private val file: File) {
    fun load(): List<SavedTuning> = runCatching { Json.decodeFromString<List<SavedTuning>>(file.readText()) }.getOrDefault(emptyList())
    fun save(all: List<SavedTuning>) = try { file.writeText(Json.encodeToString(all)); true } catch (_: IOException) { false }
}
