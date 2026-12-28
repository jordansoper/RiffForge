package com.riffforge.model

import kotlin.math.max

/*
 * Reads "ProjectData", the file in a Logic Pro project that holds its tracks, regions and notes. Apple does not document
 * it. The layout used here was worked out by the logic2ableton project (github.com/Evilander/logic2ableton, MIT licence,
 * copyright 2025 evilander), from saves of Logic 10.6 and 11; this is a rewrite of its logic_project_data.py.
 *
 * The file is a row of objects. Each begins with a tag of four letters, stored backwards, and a header of 32 bytes. What
 * is not recognised is stepped over. Three clocks are in use, all of 960 ticks to a quarter note: notes and markers count
 * from [Origin], and regions from [RegionOrigin], which is wherever the project starts.
 */

/** Thrown with a message for the user. */
class LogicFormatException(message: String) : Exception(message)

class LogicNote(val tick: Long, val pitch: Int, val velocity: Int, val length: Long)
/** What a MIDI region holds. [start] is how far into the notes the region begins. */
class LogicSequence(val name: String, val start: Long, val length: Long, val notes: List<LogicNote>)
/** A region in the arrangement, in ticks from bar 1. [span] is how far it is looped, if it is. What a take folder plays is cut to the [window] of the folder. */
data class LogicRegion(
    val tick: Long, val track: Long, val lane: Int, val muted: Boolean, val span: Long?,
    val sequence: Long? = null, val file: Long? = null, val part: Long = 0, val window: LongRange? = null,
)
/** Part of a sound file, in samples at that file's own rate. */
class LogicPart(val name: String, val offset: Long, val length: Long)
class LogicStrip(val gain: Float, val pan: Float, val muted: Boolean, val soloed: Boolean, val name: String?, /** The bus it plays into, from 0. */ val bus: Int?)
class LogicTempo(val tick: Long, val bpm: Double)
class LogicMeter(val tick: Long, val signature: TimeSignature)
class LogicMarker(val tick: Long, val name: String)

class LogicSong(
    val trackNames: Map<Long, String>, val sequences: Map<Long, LogicSequence>, val regions: List<LogicRegion>,
    val files: Map<Long, String>, val parts: Map<Pair<Long, Long>, LogicPart>,
    val tempos: List<LogicTempo>, val meters: List<LogicMeter>, val markers: List<LogicMarker>,
    /** By track. */
    val strips: Map<Long, LogicStrip>,
    /** The channel that plays each bus, for those with exactly one. */
    val buses: Map<Int, LogicStrip>, val out: LogicStrip?,
    val takeFolders: Int,
    /** False if where the project starts could not be read, so that everything may be some bars off. */
    val knowsStart: Boolean,
)

const val LogicTicks = 960.0
private const val Origin = 38400L
private const val RegionOrigin = 34560L
private const val NoLoop = 0x3FFFFFFFL
private const val Arrangement = 4L
private const val MaxPasses = 10_000

private class Item(val tag: String, val at: Int, val id: Long, val part: Long, val size: Long)
private class Event(val kind: Int, val tick: Long, val at: Int, val size: Int)
private class Placed(val region: LogicRegion, val within: Long, val take: Boolean)

private class LogicReader(val d: ByteArray) {
    fun u8(at: Int) = d[at].toInt() and 0xFF
    fun u16(at: Int) = u8(at) or (u8(at + 1) shl 8)
    fun i32(at: Int) = u16(at) or (u16(at + 2) shl 16)
    fun u32(at: Int) = i32(at).toLong() and 0xFFFFFFFFL
    fun u64(at: Int) = u32(at) or (u32(at + 4) shl 32)
    fun has(at: Int, n: Int) = at >= 0 && at.toLong() + n <= d.size

    val items: List<Item> = ArrayList<Item>().apply {
        fun letter(at: Int) = d[at].toInt().toChar().let { it in 'a'..'z' || it in 'A'..'Z' }
        var songs = 0
        for (at in 0..d.size - 32) {
            if (d[at + 22] != 2.toByte() || i32(at + 22) != 2 || i32(at + 18).let { it != -1 && it != 0x7FFFFFFF }) continue
            if (u8(at + 26) !in 1..2 || u8(at + 27) != 0 || !(0..3).all { letter(at + it) }) continue
            val tag = String(CharArray(4) { u8(at + 3 - it).toChar() })
            // Every further "Song" is an old state, kept for undo, with the objects that were changed since.
            if (tag == "Song" && ++songs > 1) break
            add(Item(tag, at, u32(at + 10), u32(at + 14), u32(at + 28)))
        }
    }
    fun all(tag: String) = items.filter { it.tag == tag }

    fun text(at: Int, limit: Int, wide: Boolean = false): String? {
        if (!has(at, 2)) return null
        val n = u16(at); val bytes = if (wide) n * 2 else n
        if (n == 0 || n > limit || !has(at + 2, bytes)) return null
        return String(d, at + 2, bytes, if (wide) Charsets.UTF_16LE else Charsets.UTF_8).trim('\u0000', ' ').ifEmpty { null }
    }

    /** An event is one or more units of 16 bytes; in all but the first of them the top bit of the eighth byte is set. */
    fun events(of: Item): List<Event> {
        val out = ArrayList<Event>(); var at = of.at + 36
        val end = minOf(of.at + 32 + of.size, d.size.toLong()).toInt()
        while (at + 16 <= end) {
            val status = u32(at); val tick = u32(at + 4)
            if (status == 0xF1L || status == 0L && tick == NoLoop) break
            var size = 16
            while (at + size + 16 <= end && u8(at + size + 7) and 0x80 != 0) size += 16
            if (u8(at + 7) and 0x80 == 0) out += Event((status and 0xFF).toInt(), tick, at, size)
            at += size
        }
        return out
    }
}

/** The words of a short text in Rich Text Format. */
internal fun plainText(rtf: String): String {
    val latin = charset("windows-1252")
    return rtf.substring(max(0, rtf.lastIndexOf("\\cf")))
        .replace(Regex("\\\\'([0-9a-fA-F]{2})")) { String(byteArrayOf(it.groupValues[1].toInt(16).toByte()), latin) }
        .replace(Regex("\\\\u(-?\\d{1,5})\\??")) { it.groupValues[1].toInt().toChar().toString() }
        .replace(Regex("\\\\[a-zA-Z]+-?\\d* ?"), "").replace(Regex("\\\\(.)"), "$1").filter { it != '{' && it != '}' }
        .split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
}

fun readLogicSong(data: ByteArray): LogicSong {
    val r = LogicReader(data)
    if (r.items.isEmpty()) throw LogicFormatException("This Logic project is in a format that RiffForge does not know.")
    val events = r.all("EvSq").associateWith(r::events)

    // The notes of a region are in the event list that follows it.
    val sequences = HashMap<Long, LogicSequence>()
    val chain = r.items.filter { it.tag == "MSeq" || it.tag == "Trak" || it.tag == "EvSq" }
    fun afterName(at: Int) = at + 2 + r.u16(at).let { it + (it and 1) }
    chain.forEachIndexed { i, s ->
        if (s.tag != "MSeq" || !r.has(s.at + 52, 2)) return@forEachIndexed
        val base = afterName(s.at + 52); if (!r.has(base, 64)) return@forEachIndexed
        val list = chain.subList(i + 1, minOf(i + 3, chain.size)).takeWhile { it.tag != "MSeq" }.find { it.tag == "EvSq" }
        val notes = list?.let(events::getValue).orEmpty().mapNotNull { e ->
            if (e.kind != 0x90 || e.size < 32 || r.u8(e.at + 23) != 0x89) return@mapNotNull null
            LogicNote(e.tick - Origin, r.u8(e.at + 12), r.u8(e.at + 11), r.u32(e.at + 28)).takeIf { it.pitch <= 127 && it.velocity in 1..127 && it.length > 0 }
        }
        sequences[s.id] = LogicSequence(r.text(s.at + 52, 255).orEmpty(), r.u32(base + 4), r.u32(base + 60), notes)
    }

    // Where the project starts is in the arrangement itself: the sequence with the regions, and not an empty one of the same number.
    var start: Long? = null
    chain.forEachIndexed { i, s ->
        if (start != null || s.tag != "EvSq" || s.id != Arrangement || events.getValue(s).none { it.kind == 0x20 || it.kind == 0x24 }) return@forEachIndexed
        val holder = chain.subList(0, i).findLast { it.tag == "MSeq" } ?: return@forEachIndexed
        val at = if (r.has(holder.at + 52, 2)) afterName(holder.at + 52) + 224 else return@forEachIndexed
        if (r.has(at, 4) && at + 4 <= holder.at + 32 + holder.size) start = r.i32(at).toLong().takeIf { it in -Origin..3_840_000L }
    }

    val placed = events.flatMap { (list, es) ->
        es.mapNotNull { e ->
            val midi = e.kind == 0x20
            if (!midi && e.kind != 0x24 || e.size < 80 || r.u8(e.at + 23) != 0x89 || r.u8(e.at + 39) != (if (midi) 0x88 else 0xBC)) return@mapNotNull null
            val flags = r.i32(e.at + 12); val span = r.u32(e.at + 28)
            val region = LogicRegion(
                e.tick - RegionOrigin, r.u32(e.at + 16), r.u8(e.at + 20), flags and 1 != 0, span.takeIf { flags and 0x200 != 0 && it != NoLoop && it > 0 },
                if (midi) r.u32(e.at + 32) else null, if (midi) null else r.u32(e.at + 44), if (midi) 0 else r.u32(e.at + 40),
            )
            // Lists of automation are kept as regions too, with a star before the name.
            if (midi && sequences[region.sequence]?.name?.startsWith("*") != false) null else Placed(region, list.id, flags and 0x10 != 0)
        }
    }
    // Should the arrangement have another number, it is the only list with regions.
    val top = placed.map { it.within }.distinct().singleOrNull() ?: Arrangement
    val inside = placed.filter { it.within != top }.groupBy { it.within }
    var folders = 0
    val regions = ArrayList<LogicRegion>()
    placed.filter { it.within == top }.forEach { (g) ->
        val held = g.sequence?.let(inside::get)
        if (held == null) { regions += g; return@forEach }
        // A take folder. What it plays is in it beside the takes, and counts from its start.
        folders++
        val length = sequences.getValue(g.sequence).length
        val span = if (length > 0) g.span ?: length else 0
        val passes = if (length > 0) ((span + length - 1) / length).coerceAtMost(MaxPasses.toLong()) else 1
        for (n in 0 until passes) for (p in held) {
            if (p.take || length > 0 && p.region.tick >= length) continue
            val from = g.tick + n * length
            regions += p.region.copy(tick = from + p.region.tick, track = g.track, lane = g.lane, muted = p.region.muted || g.muted, span = null, window = if (length > 0) from until minOf(from + length, g.tick + span) else null)
            if (regions.size > MaxPasses) throw LogicFormatException("This Logic project has too many regions.")
        }
    }

    val names = r.all("Envi").mapNotNull { e -> r.text(e.at + 194, 63)?.let { e.id to it } }.toMap()
    val texts = HashMap<Long, String>()
    r.items.forEachIndexed { i, t ->
        if (t.tag != "TxSq") return@forEachIndexed
        val end = max(r.items.getOrNull(i + 1)?.at?.toLong() ?: data.size.toLong(), t.at + 32 + t.size).coerceAtMost(data.size.toLong()).toInt()
        val raw = String(data, t.at, end - t.at, Charsets.ISO_8859_1); val from = raw.indexOf("{\\rtf1"); val to = raw.lastIndexOf('}')
        if (from in 0 until to) plainText(raw.substring(from, to + 1)).ifEmpty { null }?.let { texts[t.id] = it }
    }
    /** The first list that has any of these. */
    fun <T : Any> first(read: (Event) -> T?) = events.values.firstNotNullOfOrNull { es -> es.mapNotNull(read).ifEmpty { null } }.orEmpty()
    val tempos = first { e -> if (e.kind != 0x60 || e.size < 32 || r.u8(e.at + 23) != 0x88) null else LogicTempo(e.tick - Origin, r.u32(e.at + 16) / 10_000.0).takeIf { it.bpm in 1.0..1000.0 } }
    val meters = first { e ->
        if (e.kind != 0x30 || e.size < 48 || r.u8(e.at + 23) != 0x88 || r.u8(e.at + 12) !in 1..32 || r.u8(e.at + 11) !in 0..5) null
        else LogicMeter(e.tick - Origin, TimeSignature(r.u8(e.at + 12), 1 shl r.u8(e.at + 11)))
    }
    val markers = events.values.flatten().filter { it.kind == 0x12 && it.size >= 48 && r.u8(it.at + 23) == 0x88 }.map { LogicMarker(it.tick - Origin, texts[r.u32(it.at + 16)] ?: "Marker") }
    val files = r.all("AuFl").mapNotNull { f -> r.text(f.at + 44, 1024, wide = true)?.let { f.id to it } }.toMap()
    val parts = r.all("AuRg").filter { r.has(it.at, 112) }.associate { (it.id to it.part) to LogicPart(r.text(it.at + 110, 255).orEmpty(), r.u64(it.at + 42), r.u64(it.at + 58)) }

    val mixer = r.mixer()
    return LogicSong(
        names, sequences, regions.map { g -> val by = start ?: 0L; g.copy(tick = g.tick + by, window = g.window?.let { it.first + by..it.last + by }) }, files, parts,
        tempos.sortedBy { it.tick }, meters.sortedBy { it.tick }, markers.sortedBy { it.tick }, mixer.first, mixer.second, mixer.third, folders, start != null || regions.isEmpty(),
    )
}
private operator fun Placed.component1() = region

/** The mixer channels of tracks, those that play buses, and that of the first stereo output. */
private fun LogicReader.mixer(): Triple<Map<Long, LogicStrip>, Map<Int, LogicStrip>, LogicStrip?> {
    // Every channel Logic could show is there, in one pool. Its type says which list its number is in.
    val all = all("AuCO").filter { it.size >= 124 && has(it.at, 156) }
    val pool = all.groupingBy { it.id }.eachCount().maxByOrNull { it.value }?.key ?: return Triple(emptyMap(), emptyMap(), null)
    val strips = LinkedHashMap<Pair<Int, Int>, Item>()
    all.filter { it.id == pool }.forEach { strips.putIfAbsent(u16(it.at + 40) to u16(it.at + 42), it) }
    val sizes = sortedMapOf<Int, Int>()
    strips.keys.forEach { (kind, n) -> sizes[kind] = max(sizes[kind] ?: 0, n + 1) }
    all("AuCn").filter { it.id == pool && it.size >= 64 && has(it.at, 96) }.map { o -> (0 until 16).map { u16(o.at + 64 + 2 * it) } to u16(o.at + 62) }.find { it.first.sum() == it.second }
        ?.first?.forEachIndexed { i, n -> if (n > 0) sizes[0x40 + i] = max(sizes[0x40 + i] ?: 0, n) }
    // Channels are numbered through all types in turn.
    val byNumber = HashMap<Int, Item>()
    sizes.entries.fold(0) { from, (kind, size) -> strips.forEach { (k, s) -> if (k.first == kind) byNumber[from + k.second] = s }; from + size }

    fun size(kind: Int) = sizes[kind] ?: 0
    val buses = size(0x45)
    fun strip(s: Item, name: String?): LogicStrip {
        val fader = u32(s.at + 152) / 16777216f; val pan = u8(s.at + 125) - 64
        val bus = if (size(0x4C) == 0) null else (u16(s.at + 128) - size(0x4C)).takeIf { it in 0 until buses }
        // The fader is 40 * log10(value / 90) decibels.
        return LogicStrip((fader / 90f).let { it * it }, (if (pan < 0) pan / 64f else pan / 63f).coerceIn(-1f, 1f), u8(s.at + 126) and 1 != 0, u8(s.at + 124) and 1 != 0, name, bus)
    }
    val tracks = LinkedHashMap<Long, LogicStrip>(); val listening = HashMap<Int, MutableMap<Item, LogicStrip>>()
    all("Envi").forEach { e ->
        val name = text(e.at + 194, 63)
        if (name == null || u8(e.at + 117) != 0x11) return@forEach
        val at = e.at + 196 + u16(e.at + 194).let { it + (it and 1) }
        if (!has(at, 2) || at + 2 > e.at + 32 + e.size) return@forEach
        val s = byNumber[u16(at) - 1] ?: return@forEach
        val strip = tracks.getOrPut(e.id) { strip(s, name) }
        if (u16(s.at + 40) == 0x42) {
            val bus = u16(s.at + 130) - size(if (u8(s.at + 122) and 1 != 0) 0x49 else 0x41)
            if (bus in 0 until buses) listening.getOrPut(bus) { LinkedHashMap() }.putIfAbsent(s, strip)
        }
    }
    return Triple(tracks, listening.filterValues { it.size == 1 }.mapValues { it.value.values.first() }, strips[0x4C to 0]?.let { strip(it, null) })
}
