package com.riffforge.storage

import com.riffforge.model.*
import com.riffforge.platform.FileRef
import com.riffforge.platform.Host
import com.riffforge.platform.logError
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.text.Normalizer
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile

/*
 * Finds what is needed in a Logic Pro project. That is a folder which macOS shows as one file:
 *
 *     Song.logicx/Resources/ProjectInformation.plist    which alternative is in use
 *     Song.logicx/Alternatives/000/MetaData.plist       tempo, key and so on
 *     Song.logicx/Alternatives/000/ProjectData          the music, see model/LogicData.kt
 *     Song.logicx/Media/Audio Files/                    recordings; or beside Song.logicx, if it was saved as a folder
 */

/** Something in a folder, or in a zip file as if that were one. */
private interface Node {
    val name: String
    val folder: Boolean
    fun inside(): List<Node>
    fun read(): InputStream
    /** Lends the file to [use] in a form that [Host.decode] takes. */
    fun <T> lend(use: (FileRef) -> T): T
}

private class Real(val host: Host, override val name: String, val ref: FileRef, override val folder: Boolean) : Node {
    override fun inside() = host.inside(ref).map { (name, ref, folder) -> Real(host, name, ref, folder) }
    override fun read() = host.read(ref)
    override fun <T> lend(use: (FileRef) -> T) = use(ref)
}

private class Zipped(val host: Host, val zip: ZipFile, override val name: String) : Node {
    val parts = LinkedHashMap<String, Zipped>(); var entry: ZipEntry? = null
    override val folder get() = entry == null
    override fun inside() = parts.values.toList()
    override fun read(): InputStream = zip.getInputStream(entry!!)
    override fun <T> lend(use: (FileRef) -> T): T {
        if (entry!!.size > host.cache.usableSpace - Spare) throw IOException("There is not enough space.")
        val f = File.createTempFile("logic", ".part", host.cache)
        try { read().use { i -> f.outputStream().use { i.copyTo(it, 1 shl 16) } }; return use(host.ref(f)) } finally { f.delete() }
    }
}

private const val Spare = 64L shl 20
private const val MaxData = 192 shl 20
private const val MaxPlist = 16 shl 20
private const val MostFiles = 20_000
private val Sounds = setOf("wav", "aif", "aiff", "aifc", "caf", "mp3", "m4a", "aac", "flac", "ogg")
private const val Ending = ".logicx"

/** The same name may be written in two ways, with accents apart or not, and macOS likes the less usual one. */
private fun plain(name: String) = Normalizer.normalize(name, Normalizer.Form.NFC).lowercase()
private fun Node.find(name: String) = inside().find { it.name.equals(name, true) }

class LogicOpener(private val host: Host, private val audio: AudioLibrary) {
    /** Reads the project in a folder or zip file, and copies the recordings it plays into the library. Slow. Throws with a message for the user. [tell] hears how far it is. */
    fun open(ref: FileRef, tell: (String) -> Unit = {}): LogicImport {
        val name = host.name(ref).orEmpty()
        if (host.isFolder(ref)) return open(Real(host, name, ref, true), host.beside(ref).map { (n, r, folder) -> Real(host, n, r, folder) }, tell)
        val here = host.file(ref); val file = here ?: File.createTempFile("logic", ".zip", host.cache)
        try {
            if (here == null) host.read(ref).use { i -> file.outputStream().use { i.copyTo(it, 1 shl 16) } }
            ZipFile(file).use { zip -> return open(tree(zip, name.substringBeforeLast('.')), emptyList(), tell) }
        } catch (_: ZipException) { throw LogicFormatException("This is neither a Logic Pro project nor a zip file of one.") } finally { if (here == null) file.delete() }
    }

    private fun tree(zip: ZipFile, name: String): Zipped {
        val root = Zipped(host, zip, name)
        zip.entries().asSequence().filter { !it.isDirectory }.take(MostFiles * 5).forEach { e ->
            val path = e.name.split('/', '\\').filter { it.isNotEmpty() }
            // What macOS adds for itself.
            if (path.isEmpty() || path[0] == "__MACOSX" || path.last().startsWith("._")) return@forEach
            path.fold(root) { at, part -> at.parts.getOrPut(part) { Zipped(host, zip, part) } }.entry = e
        }
        return root
    }

    /** The project, and what is beside it. */
    private fun project(chosen: Node, beside: List<Node>, depth: Int = 0): Pair<Node, List<Node>>? {
        val inside = chosen.inside().filter { it.name != "__MACOSX" && !it.name.startsWith(".") }
        if (inside.any { it.folder && it.name.equals("Alternatives", true) }) return chosen to beside
        val found = inside.filter { it.folder && it.name.endsWith(Ending, true) }
        if (found.size > 1) throw LogicFormatException("There are several Logic projects here: ${found.take(5).joinToString(", ") { it.name.dropLast(Ending.length) }}. Choose one of them.")
        found.singleOrNull()?.let { return it to inside }
        // A zip file often has everything in one folder.
        return if (depth < 2) inside.filter { it.folder }.singleOrNull()?.let { project(it, inside, depth + 1) } else null
    }

    private fun open(chosen: Node, near: List<Node>, tell: (String) -> Unit): LogicImport {
        val (root, beside) = project(chosen, near) ?: throw LogicFormatException("There is no Logic Pro project here. Choose the .logicx folder, the folder it is in, or a zip file of it.")
        fun plist(n: Node?) = n?.let { runCatching { readPlist(it.read().use { s -> s.readUpTo(MaxPlist) }) }.getOrNull() } as? Map<*, *> ?: emptyMap<String, Any>()

        val active = (plist(root.find("Resources")?.find("ProjectInformation.plist"))["ActiveVariant"] as? Number)?.toInt()
        val all = root.find("Alternatives")!!.inside().filter { it.folder && it.name.toIntOrNull() != null }.sortedBy { it.name.toInt() }.mapNotNull { a -> a.find("ProjectData")?.let { a to it } }
        val (alternative, music) = all.find { it.first.name.toInt() == active } ?: all.firstOrNull() ?: throw LogicFormatException("There is no music in this Logic project. It may not have been copied whole.")
        val meta = plist(alternative.find("MetaData.plist"))
        val data = music.read().use { it.readUpTo(MaxData + 1) }
        if (data.size > MaxData) throw LogicFormatException("This Logic project is too large.")
        val song = readLogicSong(data)
        if (song.regions.isEmpty()) throw LogicFormatException("There are no regions in this Logic project, or it is in a format that RiffForge does not know.")

        val files = HashMap<String, Node>(); var seen = 0
        fun gather(n: Node, depth: Int) {
            for (f in n.inside()) {
                if (++seen > MostFiles) return
                if (f.folder) { if (depth < 5) gather(f, depth + 1) } else if (f.name.substringAfterLast('.').lowercase() in Sounds) files.putIfAbsent(plain(f.name), f)
            }
        }
        val wanted = song.soundNames()
        if (wanted.isNotEmpty()) {
            listOfNotNull(root.find("Media"), root.find("Audio Files")).forEach { gather(it, 0) }
            beside.filter { it.folder && (it.name.equals("Audio Files", true) || it.name.equals("Media", true)) }.forEach { gather(it, 0) }
        }
        val before = audio.list().toSet(); val sounds = HashMap<String, LogicSound>(); var good = false
        val usual = (meta["SampleRate"] as? Number)?.toInt()?.takeIf { it in 1000..768_000 } ?: 44100
        try {
            wanted.forEachIndexed { i, name ->
                val node = files[plain(name)] ?: return@forEachIndexed
                tell("Copying recording ${i + 1} of ${wanted.size}")
                try {
                    val rate = soundRate(node.read()) ?: usual
                    val file = node.lend { audio.import(host, it, name) }
                    sounds[name] = LogicSound(file, rate, audio.seconds(file))
                } catch (e: IOException) { logError("A recording of a Logic project could not be read", e) }
            }
            val title = root.name.let { if (it.endsWith(Ending, true)) it.dropLast(Ending.length) else it }.ifBlank { "Logic project" }.take(60)
            return song.toProject(title, sounds, about(meta)).also {
                if (it.project.tracks.isEmpty()) throw LogicFormatException("Nothing in this Logic project could be read. ${it.notes.firstOrNull { n -> "sound file" in n || "MIDI region" in n }.orEmpty()}".trim())
                good = true
            }
        } finally { if (!good) sounds.values.map { it.file }.distinct().filter { it !in before }.forEach { File(audio.dir, it).delete() } }
    }

    private fun about(meta: Map<*, *>): LogicAbout {
        val n = (meta["SongSignatureNumerator"] as? Number)?.toInt(); val d = (meta["SongSignatureDenominator"] as? Number)?.toInt()
        return LogicAbout((meta["BeatsPerMinute"] as? Number)?.toDouble()?.takeIf { it in 1.0..1000.0 }, if (n in 1..32 && d in listOf(1, 2, 4, 8, 16, 32)) TimeSignature(n!!, d!!) else null, key(meta["SongKey"] as? String, meta["SongGenderKey"] as? String))
    }
}

/** Logic says C major of a song until it is told something else, so that means nothing. */
internal fun key(root: String?, gender: String?): SongKey? {
    val m = Regex("([A-G])([#♯b♭]?)").matchEntire(root?.trim().orEmpty()) ?: return null
    val step = "C D EF G A B".indexOf(m.groupValues[1]) + when (m.groupValues[2]) { "" -> 0; "#", "♯" -> 1; else -> -1 }
    val key = SongKey(step.mod(12), if (gender.equals("minor", true)) Scale.Minor else Scale.Major)
    return key.takeIf { it != SongKey(0, Scale.Major) }
}
