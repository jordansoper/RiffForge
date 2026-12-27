package com.riffforge.storage

import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

private val json = Json { ignoreUnknownKeys = true }

/** Settings of one kind, which are the same in every project. [usual] if there are none, or none that can be read. */
class SettingsFile<T>(private val file: File, private val kind: KSerializer<T>, private val usual: T) {
    fun load(): T = runCatching { json.decodeFromString(kind, file.readText()) }.getOrDefault(usual)
    fun save(s: T) = try { file.writeText(json.encodeToString(kind, s)); true } catch (_: IOException) { false }
}
