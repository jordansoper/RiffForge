package com.riffforge.share

import com.riffforge.audio.AudioController.NeuralFile
import com.riffforge.model.EffectType
import com.riffforge.model.Project
import com.riffforge.model.audioFiles
import com.riffforge.storage.AudioLibrary
import com.riffforge.storage.CaptureLibrary
import com.riffforge.storage.safeName
import kotlinx.serialization.Serializable
import java.io.File
import java.security.MessageDigest

/** The libraries a project's files are in. */
@Serializable enum class Shelf { Audio, Capture, Impulse, Room }

/** A file that comes with a project. */
@Serializable data class Item(val shelf: Shelf, val name: String, val size: Long, val sha: String)

/** A project on its way: itself, and what it needs. [id] stays the same when it is sent back, so that it can take its old place. */
@Serializable data class Offer(val id: String, val modified: Long, val app: String, val project: String, val items: List<Item>)

/** The names of files in the capture library, by kind. */
fun Project.captureFiles(): Set<Pair<Shelf, String>> =
    channels.flatMap { t -> t.effects.flatMap { listOfNotNull(it.capture?.let { n -> Shelf.Capture to n }, it.cabinet?.let { n -> Shelf.Impulse to n }, it.room?.let { n -> Shelf.Room to n }) } }.toSet()

/** The project with its files under other names. */
fun Project.withFiles(names: Map<Pair<Shelf, String>, String>): Project {
    fun name(shelf: Shelf, n: String) = names[shelf to n] ?: n
    fun com.riffforge.model.AudioClip.moved() = copy(file = name(Shelf.Audio, file))
    fun com.riffforge.model.Region.moved() = copy(clip = clip?.moved(), takes = takes.map { it.copy(clip = it.clip?.moved()) })
    fun com.riffforge.model.Track.moved() = copy(
        effects = effects.map { e -> e.copy(capture = e.capture?.let { name(Shelf.Capture, it) }, impulse = e.impulse?.let { name(if (e.type == EffectType.Convolution) Shelf.Room else Shelf.Impulse, it) }) },
        regions = regions.map { it.moved() }, cells = cells.map { it.copy(region = it.region.moved()) },
        samples = samples.mapValues { name(Shelf.Audio, it.value) }, zones = zones.map { it.copy(file = name(Shelf.Audio, it.file)) },
    )
    return copy(tracks = tracks.map { it.moved() }, buses = buses.map { it.moved() }, master = master.moved())
}

/** Finds, checks and puts away the files of projects. */
class Shelves(private val audio: AudioLibrary, private val captures: CaptureLibrary) {
    private fun dir(s: Shelf) = when (s) { Shelf.Audio -> audio.dir; Shelf.Room -> captures.file(NeuralFile.Space, ""); else -> captures.dir }
    private fun ending(s: Shelf) = if (s == Shelf.Capture) ".nam" else ".wav"
    fun file(s: Shelf, name: String) = File(dir(s), name)
    val space get() = audio.dir.usableSpace

    /** How much the files of a project take up. */
    fun size(p: Project) = (p.audioFiles().map { Shelf.Audio to it } + p.captureFiles()).sumOf { (s, n) -> file(s, n).length() }

    /** What the project needs, apart from files that are missing here too. Reads all of them. */
    fun pack(p: Project): List<Item> = (p.audioFiles().map { Shelf.Audio to it } + p.captureFiles()).mapNotNull { (s, n) ->
        file(s, n).takeIf { it.isFile }?.let { Item(s, n, it.length(), sha(it)) }
    }

    /** The name of the same file here, whatever it is called there. */
    fun same(i: Item): String? {
        val all = dir(i.shelf).listFiles().orEmpty().filter { it.isFile && it.length() == i.size && it.name.endsWith(ending(i.shelf), ignoreCase = true) }
        return all.sortedByDescending { it.name == i.name }.firstOrNull { sha(it) == i.sha }?.name
    }

    fun part(i: Item): File = File.createTempFile("arriving", ".part", dir(i.shelf).apply { mkdirs() })

    /** Gives a file that has arrived its place, and returns its name. A name from elsewhere is never used as it is. */
    fun put(i: Item, part: File): String {
        val end = ending(i.shelf); val base = safeName(i.name.dropLast(if (i.name.endsWith(end, true)) end.length else 0), "Audio")
        val to = generateSequence(1) { it + 1 }.map { file(i.shelf, if (it == 1) "$base$end" else "$base ($it)$end") }.first { !it.exists() }
        if (!part.renameTo(to)) throw ShareException("${i.name} could not be saved.")
        return to.name
    }

    /** Whether a file is what it should be. */
    fun holds(f: File, i: Item) = sha(f) == i.sha

    private fun sha(f: File): String {
        val d = MessageDigest.getInstance("SHA-256"); val b = ByteArray(1 shl 17)
        f.inputStream().use { while (true) { val n = it.read(b); if (n < 0) break; d.update(b, 0, n) } }
        return d.digest().hex()
    }
}

internal fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
