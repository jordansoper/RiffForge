package com.riffforge.storage

import com.riffforge.model.*
import com.riffforge.platform.AtomicFile
import com.riffforge.platform.logError
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

/** An instrument with its plug-ins, made in the app. */
@Serializable data class SavedSound(val name: String, val instrument: Instrument, val effects: List<EffectSlot> = emptyList(), val synth: Map<SynthParam, Float> = emptyMap()) {
    val sound get() = Sound(name, instrument.group ?: SoundGroup.Synths, instrument, effects, synth)
}
/** The plug-ins of a channel. */
@Serializable data class SavedChain(val name: String, val effects: List<EffectSlot>)
/** One plug-in's settings. */
@Serializable data class SavedSettings(val name: String, val slot: EffectSlot)

/** What the player keeps for every project. Tracks have their own copy of what they use. [favourites] are names of sounds, the player's own after [Own]. */
@Serializable data class SoundShelf(
    val favourites: Set<String> = emptySet(), val sounds: List<SavedSound> = emptyList(), val chains: List<SavedChain> = emptyList(), val settings: List<SavedSettings> = emptyList(),
) { companion object { const val Own = "own:" } }

/** A plug-in without what ties it to its project: the slot of the track that drives a compressor. */
fun EffectSlot.portable() = if (type == EffectType.Compressor) copy(values = values - SidechainParam) else this

class SoundShelfFile(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true }
    fun load(): SoundShelf {
        if (!file.exists()) return SoundShelf()
        return try { json.decodeFromString(SoundShelf.serializer(), file.readText()) } catch (e: Exception) {
            // Perhaps from a later version. It must not be written over.
            logError("The sound shelf is unreadable; keeping it aside", e)
            file.renameTo(File(file.path + "-unreadable-${System.currentTimeMillis()}"))
            SoundShelf()
        }
    }
    fun save(s: SoundShelf): Boolean {
        val to = AtomicFile(file)
        return try {
            val out = to.startWrite()
            try { out.write(json.encodeToString(SoundShelf.serializer(), s).encodeToByteArray()); to.finishWrite(out); true } catch (e: IOException) { to.failWrite(out); throw e }
        } catch (_: IOException) { false }
    }
}
