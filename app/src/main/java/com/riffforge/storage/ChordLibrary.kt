package com.riffforge.storage

import com.riffforge.model.ChordPattern
import com.riffforge.model.ChordShape
import com.riffforge.model.ChordStep
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

/** [steps] are in [key]. */
@Serializable data class SavedProgression(val name: String, val key: Int, val steps: List<ChordStep>)
@Serializable data class ChordShelf(val shapes: List<ChordShape> = emptyList(), val patterns: List<ChordPattern> = emptyList(), val progressions: List<SavedProgression> = emptyList())

/** Chords, patterns and progressions made in the app, offered in every project. Projects keep their own copies. */
class ChordLibrary(private val file: File) {
    fun load(): ChordShelf = runCatching { Json.decodeFromString<ChordShelf>(file.readText()) }.getOrDefault(ChordShelf())
    fun save(all: ChordShelf) = try { file.writeText(Json.encodeToString(all)); true } catch (_: IOException) { false }
}
