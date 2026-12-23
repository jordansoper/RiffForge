package com.riffforge.storage

import android.content.ContentResolver
import android.content.res.AssetManager
import android.net.Uri
import com.riffforge.audio.AudioController.NeuralFile
import kotlinx.serialization.json.*
import java.io.File
import java.io.IOException
import java.io.InputStream

/** What a `.nam` file says about itself. Every field is optional in the format. */
data class CaptureInfo(val summary: String, val includesCabinet: Boolean?, val sampleRate: Double?)

fun parseCaptureInfo(json: String): CaptureInfo {
    val root = Json.parseToJsonElement(json).jsonObject
    require("architecture" in root) { "This is not a Neural Amp Modeler file." }
    val meta = root["metadata"] as? JsonObject
    fun text(key: String) = (meta?.get(key) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    val gear = listOfNotNull(text("gear_make"), text("gear_model")).joinToString(" ").ifEmpty { null }
    val type = text("gear_type")
    return CaptureInfo(
        summary = listOfNotNull(gear ?: text("name"), text("tone_type")?.replace('_', ' '), text("modeled_by")?.let { "by $it" }).joinToString(" · "),
        includesCabinet = type?.let { "cab" in it || it == "studio" },
        sampleRate = (root["sample_rate"] as? JsonPrimitive)?.doubleOrNull,
    )
}

/** Amp captures and cabinet impulse responses, copied into app storage so projects keep working. */
class CaptureLibrary(val dir: File) {
    fun list(kind: NeuralFile): List<String> =
        dir.list().orEmpty().filter { it.endsWith(kind.extension, ignoreCase = true) }.sortedBy { it.lowercase() }

    fun info(name: String): CaptureInfo = parseCaptureInfo(File(dir, name).readText())

    fun installStarters(assets: AssetManager) {
        dir.mkdirs()
        assets.list("captures").orEmpty().filter { !File(dir, it).exists() }.forEach { name -> store(name) { assets.open("captures/$name") } }
    }

    /** Returns the stored file name. Throws with a readable message if the file is unsuitable. */
    fun import(resolver: ContentResolver, uri: Uri, kind: NeuralFile): String {
        val base = safeName(displayName(resolver, uri)?.removeSuffix(kind.extension), "Imported")
        val name = generateSequence(1) { it + 1 }.map { if (it == 1) "$base${kind.extension}" else "$base ($it)${kind.extension}" }.first { !File(dir, it).exists() }
        store(name) { resolver.openInputStream(uri) ?: throw IOException("The file could not be opened.") }
        try {
            when (kind) {
                NeuralFile.Capture -> info(name)
                NeuralFile.Impulse -> File(dir, name).inputStream().use { s ->
                    val head = ByteArray(4)
                    require(s.read(head) == 4 && head.decodeToString() == "RIFF") { "This is not a WAV file." }
                }
            }
        } catch (e: Exception) {
            File(dir, name).delete()
            throw if (e is kotlinx.serialization.SerializationException) IllegalArgumentException("This is not a Neural Amp Modeler file.") else e
        }
        // Importing the same file twice should not fill the list with copies.
        val same = list(kind).find { it != name && File(dir, it).let { f -> f.length() == File(dir, name).length() && f.readBytes().contentEquals(File(dir, name).readBytes()) } }
        if (same != null) File(dir, name).delete()
        return same ?: name
    }

    /** Written aside and renamed, so an interrupted copy never looks like a usable file. */
    private fun store(name: String, open: () -> InputStream) {
        val part = File(dir, "$name.part")
        try {
            open().use { input ->
                part.outputStream().use { out ->
                    val buffer = ByteArray(1 shl 16)
                    var total = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > MaxBytes) throw IOException("The file is too large.")
                        out.write(buffer, 0, n)
                    }
                }
            }
            if (!part.renameTo(File(dir, name))) throw IOException("The file could not be saved.")
        } finally { part.delete() }
    }

    private companion object { const val MaxBytes = 32L shl 20 }
}

val NeuralFile.extension get() = if (this == NeuralFile.Capture) ".nam" else ".wav"
