package com.riffforge.storage

import com.riffforge.audio.AudioController.NeuralFile
import com.riffforge.audio.at
import com.riffforge.platform.FileRef
import com.riffforge.platform.Host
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

/** Amp captures, cabinet impulse responses and rooms, copied into app storage so projects keep working. */
class CaptureLibrary(val dir: File) {
    fun list(kind: NeuralFile): List<String> =
        kind.at(dir, "").list().orEmpty().filter { it.endsWith(kind.extension, ignoreCase = true) }.sortedBy { it.lowercase() }

    fun file(kind: NeuralFile, name: String) = kind.at(dir, name)

    fun info(name: String): CaptureInfo = parseCaptureInfo(File(dir, name).readText())

    fun installStarters(host: Host) {
        for ((kind, assets) in listOf(NeuralFile.Capture to "captures", NeuralFile.Space to "rooms")) {
            file(kind, "").mkdirs()
            host.assets(assets).filter { !file(kind, it).exists() }.forEach { name -> store(file(kind, name)) { host.open("$assets/$name") } }
        }
    }

    /** Returns the stored file name. Throws with a readable message if the file is unsuitable. */
    fun import(host: Host, ref: FileRef, kind: NeuralFile): String {
        val base = safeName(host.name(ref)?.removeSuffix(kind.extension), "Imported")
        val name = generateSequence(1) { it + 1 }.map { if (it == 1) "$base${kind.extension}" else "$base ($it)${kind.extension}" }.first { !file(kind, it).exists() }
        file(kind, "").mkdirs()
        store(file(kind, name)) { host.read(ref) }
        try {
            when (kind) {
                NeuralFile.Capture -> info(name)
                NeuralFile.Impulse, NeuralFile.Space -> file(kind, name).inputStream().use { s ->
                    val head = ByteArray(4)
                    require(s.read(head) == 4 && head.decodeToString() == "RIFF") { "This is not a WAV file." }
                }
            }
        } catch (e: Exception) {
            file(kind, name).delete()
            throw if (e is kotlinx.serialization.SerializationException) IllegalArgumentException("This is not a Neural Amp Modeler file.") else e
        }
        // Importing the same file twice should not fill the list with copies.
        val same = list(kind).find { it != name && file(kind, it).let { f -> f.length() == file(kind, name).length() && f.readBytes().contentEquals(file(kind, name).readBytes()) } }
        if (same != null) file(kind, name).delete()
        return same ?: name
    }

    /** Written aside and renamed, so an interrupted copy never looks like a usable file. */
    private fun store(to: File, open: () -> InputStream) {
        val part = File(to.path + ".part")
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
            if (!part.renameTo(to)) throw IOException("The file could not be saved.")
        } finally { part.delete() }
    }

    private companion object { const val MaxBytes = 32L shl 20 }
}

val NeuralFile.extension get() = if (this == NeuralFile.Capture) ".nam" else ".wav"
