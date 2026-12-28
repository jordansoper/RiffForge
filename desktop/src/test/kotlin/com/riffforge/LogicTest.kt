package com.riffforge

import com.riffforge.model.*
import com.riffforge.platform.Host
import com.riffforge.storage.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.PI
import kotlin.math.sin

private const val Bar = 3840

/** Writes what [readLogicSong] reads, by the layout described there. No file here was made by Logic itself. */
private class LogicWriter {
    private val out = ByteArrayOutputStream().apply { write(ByteArray(24)) }
    private fun le(n: Int, f: ByteBuffer.() -> Unit): ByteArray = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN).apply(f).array()

    /** The payload begins 32 bytes in; [f] writes at places counted from the start of the object. */
    fun item(tag: String, size: Int, id: Int = 0, part: Int = 0, f: ByteBuffer.() -> Unit = {}) = apply {
        out.write(le(size) { put(tag.reversed().toByteArray()); putShort(1); putInt(0x17); putInt(id); putInt(part); putInt(-1); putInt(2); put(2); put(0); putInt(size - 32); f() })
    }
    private fun ByteBuffer.text(at: Int, s: String): Int { val b = s.toByteArray(); putShort(at, b.size.toShort()); b.forEachIndexed { i, x -> put(at + 2 + i, x) }; return at + 2 + b.size + b.size % 2 }
    fun list(id: Int, vararg events: ByteArray) = apply {
        val all = events.fold(ByteArray(0)) { a, b -> a + b }
        item("EvSq", 36 + all.size + 12, id) { position(36); put(all); putInt(0xF1); putInt(0x3FFFFFFF) }
    }
    fun note(tick: Int, pitch: Int, velocity: Int, length: Int, more: Boolean = false) =
        le(if (more) 64 else 32) { putInt(0, 0x90); putInt(4, 38400 + tick); put(11, velocity.toByte()); put(12, pitch.toByte()); put(23, 0x89.toByte()); putInt(28, length); if (more) { put(39, 0xA3.toByte()); put(55, 0xA7.toByte()) } }
    private fun region(audio: Boolean, tick: Int, track: Int, lane: Int, flags: Int, span: Int, size: Int, f: ByteBuffer.() -> Unit) = le(size) {
        putInt(0, if (audio) 0x24 else 0x20); putInt(4, 34560 + tick); putInt(12, flags or if (span > 0) 0x200 else 0); putInt(16, track); put(20, lane.toByte()); putInt(28, if (span > 0) span else 0x3FFFFFFF)
        for (unit in 1 until size / 16) put(unit * 16 + 7, 0x89.toByte())
        put(39, (if (audio) 0xBC else 0x88).toByte()); f()
    }
    fun midi(tick: Int, track: Int, sequence: Int, lane: Int = 1, flags: Int = 0, span: Int = 0) = region(false, tick, track, lane, flags, span, 80) { putInt(32, sequence) }
    fun audio(tick: Int, track: Int, file: Int, part: Int = 0, lane: Int = 1, flags: Int = 0, fades: Boolean = false) = region(true, tick, track, lane, flags, 0, if (fades) 240 else 80) { putInt(40, part); putInt(44, file) }
    fun tempo(tick: Int, bpm: Double) = le(32) { putInt(0, 0x60); putInt(4, 38400 + tick); putInt(16, (bpm * 10_000).toInt()); put(23, 0x88.toByte()) }
    fun meter(tick: Int, n: Int, power: Int) = le(48) { putInt(0, 0x30); putInt(4, 38400 + tick); put(11, power.toByte()); put(12, n.toByte()); put(23, 0x88.toByte()); put(39, 0x88.toByte()) }
    fun marker(tick: Int, id: Int) = le(48) { putInt(0, 0x12); putInt(4, 38400 + tick); putInt(16, id); put(23, 0x88.toByte()); put(39, 0x88.toByte()) }

    fun sequence(id: Int, name: String, length: Int, from: Int = 0, starts: Int? = null) = item("MSeq", 320, id) { val at = text(52, name); putInt(at + 4, from); putInt(at + 60, length); starts?.let { putInt(at + 224, it) } }
    fun track(id: Int, name: String, channel: Int) = item("Envi", 260, id) { put(117, 0x11); putShort(text(194, name), (channel + 1).toShort()) }
    fun strip(kind: Int, n: Int, fader: Double = 90.0, pan: Int = 64, muted: Boolean = false, output: Int = 0, input: Int = 0) = item("AuCO", 164, 36) {
        putShort(40, kind.toShort()); putShort(42, n.toShort()); put(122, 1); put(125, pan.toByte()); put(126, if (muted) 1 else 0); putShort(128, output.toShort()); putShort(130, input.toShort()); putInt(152, (fader * 16777216).toLong().toInt())
    }
    fun words(id: Int, rtf: String) = item("TxSq", 100 + rtf.length, id) { position(100); put(rtf.toByteArray(Charsets.ISO_8859_1)) }
    fun file(id: Int, name: String) = item("AuFl", 60 + name.length * 2, id) { putShort(44, name.length.toShort()); position(46); put(name.toByteArray(Charsets.UTF_16LE)) }
    fun part(file: Int, n: Int, name: String, offset: Long, length: Long) = item("AuRg", 160, file, n) { putLong(42, offset); putLong(58, length); text(110, name) }
    fun bytes(): ByteArray = out.toByteArray()
}

/** A song in all its files, by their paths. */
internal object NightSong {
    /** The project begins at bar -1, two bars before bar 1. */
    val music = LogicWriter().run {
        val start = -2 * Bar; fun at(bar: Double) = ((bar - 1) * Bar).toInt() - start
        item("Song", 400)
        // A pool with 1 audio channel, 2 auxes, 2 instruments, 4 buses and 1 stereo output, numbered in that order.
        strip(0x40, 0, pan = 127, muted = true); strip(0x42, 0, fader = 80.0, input = 2); strip(0x42, 1, input = 0); strip(0x43, 0, fader = 64.0, pan = 0, output = 3); strip(0x43, 1, output = 3); strip(0x45, 3); strip(0x4C, 0)
        track(0x50, "Bass", 3); track(0x58, "Drum Kit", 4); track(0x60, "Vocals", 0); track(0x70, "Band", 1)
        list(0, tempo(0, 120.0), tempo(8 * Bar, 90.5)); list(1, meter(-10 * Bar, 4, 2), meter(8 * Bar, 3, 2)); list(8, marker(0, 48), marker(4 * Bar, 16))
        words(48, "{\\rtf1\\ansi{\\fonttbl\\f0 Helvetica;}\n\\f0\\fs24 \\cf2 Intro}"); words(16, "{\\rtf1\\ansi\n\\f0\\fs24 \\cf2 Strophe f\\'fcr alle}")
        sequence(44, "Riff", Bar); item("Trak", 36, 44); list(44, note(0, 40, 100, 480), note(960, 43, 90, 480, more = true), note(2880, 45, 127, 1920), note(4800, 64, 90, 120))
        sequence(80, "Beat", 2 * Bar, from = 960); item("Trak", 36, 80); list(80, note(0, 36, 80, 120), note(960, 36, 127, 120), note(1920, 38, 100, 120))
        sequence(90, "*Automation", Bar); list(90, note(0, 1, 1, 1))
        sequence(300, "", 1920); list(300, audio(0, 0x60, 0, flags = 0x10), audio(0, 0x60, 0, part = 1), audio(960, 0x60, 0))
        sequence(4, "Untitled", 0, starts = 26883); list(4)
        sequence(4, "", 0, starts = start)
        list(4,
            midi(at(1.0), 0x50, 44, lane = 1, span = 5 * Bar / 2), midi(at(5.0), 0x58, 80, lane = 2, flags = 1), midi(at(1.0), 0x58, 90, lane = 2),
            audio(at(1.0), 0x60, 0, lane = 3, fades = true), audio(at(1.25), 0x60, 0, part = 1, lane = 3), audio(at(3.0), 0x60, 4, lane = 3), midi(at(9.0), 0x60, 300, lane = 3))
        file(0, "Voé.aif"); file(4, "Lost.wav"); part(0, 0, "Voé", 0, 88200); part(0, 1, "Voé.1", 44100, 22050); part(4, 0, "Lost", 0, 100)
        // An older state, kept for undo.
        item("Song", 400); track(0x50, "Old", 3); list(4, midi(0, 0x50, 44))
        bytes()
    }

    /** Two seconds of a tone, half as loud in the second one, in 24 bits. The odd chunk lacks the byte after it, as Logic writes at times. */
    private val tone = 88200.let { n ->
        val b = ByteBuffer.allocate(12 + 26 + 11 + 16 + n * 3).put("FORM".toByteArray()).putInt(0).put("AIFF".toByteArray())
            .put("COMM".toByteArray()).putInt(18).putShort(1).putInt(n).putShort(24).put(byteArrayOf(0x40, 0x0E, 0xAC.toByte(), 0x44, 0, 0, 0, 0, 0, 0))
            .put("NAME".toByteArray()).putInt(3).put("abc".toByteArray()).put("SSND".toByteArray()).putInt(8 + n * 3).putLong(0)
        repeat(n) { i -> val v = (8388607 * (if (i < 44100) 0.5 else 0.25) * sin(2 * PI * 441 * i / 44100)).toInt(); b.put((v shr 16).toByte()).put((v shr 8).toByte()).put(v.toByte()) }
        b.array()
    }
    private fun plist(inside: String) = """<?xml version="1.0" encoding="UTF-8"?><!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd"><plist version="1.0"><dict>$inside</dict></plist>""".toByteArray()
    val files = mapOf(
        "Song/Night.logicx/Resources/ProjectInformation.plist" to plist("<key>ActiveVariant</key><integer>4</integer>"),
        "Song/Night.logicx/Alternatives/001/ProjectData" to "old".toByteArray(),
        "Song/Night.logicx/Alternatives/004/ProjectData" to music,
        "Song/Night.logicx/Alternatives/004/MetaData.plist" to plist("<key>BeatsPerMinute</key><real>120</real><key>SongKey</key><string>Bb</string><key>SongGenderKey</key><string>minor</string>"),
        "Song/Audio Files/Voe\u0301.aif" to tone,  // the accent is a letter of its own here
        "__MACOSX/Song/._Night.logicx" to "x".toByteArray(),
    )
    fun folder(f: File) = f.also { files.forEach { (path, data) -> File(f, path).run { parentFile.mkdirs(); writeBytes(data) } } }
}

class LogicTest {
    private val music = NightSong.music
    private val files = NightSong.files
    private lateinit var home: File
    private lateinit var host: Host
    private lateinit var audio: AudioLibrary

    @Before fun home() {
        home = File(System.getProperty("riffforge.tests"), "logic ${System.nanoTime()}"); System.setProperty("riffforge.home", home.path)
        host = Host(); audio = AudioLibrary(File(home, "audio"))
    }

    private fun folder(name: String) = NightSong.folder(File(home, name))
    private fun open(f: File) = LogicOpener(host, audio).open(f)

    private fun check(r: LogicImport) {
        val p = r.project
        assertEquals("Night", p.name); assertEquals(120, p.bpm); assertEquals(SongKey(10, Scale.Minor), p.key)
        assertEquals(listOf(TempoChange(32.0, 91)), p.tempoChanges); assertEquals(listOf(MeterChange(8, TimeSignature(3, 4))), p.meterChanges)
        assertEquals(listOf(Marker(0.0, "Intro"), Marker(16.0, "Strophe für alle")), p.markers)
        assertEquals(listOf("Bass" to Instrument.Bass, "Drum Kit" to Instrument.Drums, "Vocals" to Instrument.Audio), p.tracks.map { it.name to it.instrument })
        val (bass, drums, vocals) = p.tracks

        // Looped for two and a half bars. The note past the end of the region is not there.
        assertEquals(listOf(0.0 to 4.0, 4.0 to 4.0, 8.0 to 2.0), bass.regions.map { it.start to it.length })
        assertEquals(listOf(listOf(40, 43, 45), listOf(40, 43, 45), listOf(40, 43)), bass.regions.map { g -> g.notes.map { it.pitch } })
        assertEquals(listOf(0.0, 1.0, 3.0), bass.regions[0].notes.map { it.start }); assertEquals(1.0, bass.regions[0].notes[2].length, 1e-9)
        // This region begins a beat into its notes.
        val beat = drums.regions.single(); assertTrue(beat.muted); assertEquals(16.0, beat.start, 1e-9); assertEquals(8.0, beat.length, 1e-9)
        assertEquals(listOf(0.0 to 36, 1.0 to 38), beat.notes.map { it.start to it.pitch })

        // The second lies on the first, from beat 1 to 2, which leaves two pieces of the first. Then the comp of a take folder.
        val a = vocals.regions
        assertEquals(5, a.size); listOf(0.0, 1.0, 2.0, 32.0, 33.0).zip(a).forEach { (at, g) -> assertEquals(at, g.start, 1e-6) }
        listOf(0.0, 1.0, 1.0, 1.0, 0.0).zip(a).forEach { (offset, g) -> assertEquals(offset, g.clip!!.offset, 1e-6) }
        assertEquals(4.0, a[2].end, 1e-6); assertEquals("the folder ends the comp", 34.0, a[4].end, 1e-6)
        assertEquals(1, a.map { it.clip!!.file }.distinct().size)

        // -5.92 and -2.05 dB.
        assertEquals(0.5057f, bass.gain, 1e-3f); assertEquals(-1f, bass.pan, 0f); assertEquals(1f, drums.gain, 1e-3f); assertTrue(vocals.muted); assertEquals(1f, vocals.pan, 0f)
        val bus = p.buses.single(); assertEquals("Band", bus.name); assertEquals(0.790f, bus.gain, 1e-3f)
        assertEquals(listOf(bus.slot, bus.slot, null), p.tracks.map { it.output })
        val ids = p.tracks.flatMap { t -> t.regions.flatMap { g -> g.notes.map { it.id } + g.id } + t.id } + bus.id
        assertEquals(ids.size, ids.distinct().size); assertTrue(ids.all { it in 1 until p.nextId })
        assertTrue(r.notes.any { "Lost.wav" in it }); assertTrue(r.notes.any { "90" in it && "91" in it }); assertTrue(r.notes.any { "take folder" in it })
        assertEquals(p, decodeProject(encodeProject(p)))
    }

    @Test fun aZipFileOpens() {
        val zip = File(home, "logic.zip").also { f -> ZipOutputStream(f.outputStream()).use { z -> files.forEach { (path, data) -> z.putNextEntry(ZipEntry(path)); z.write(data); z.closeEntry() } } }
        check(open(zip))
        assertEquals("nothing is left behind", 0, host.cache.list()!!.size)
        val file = audio.list().single(); assertEquals(2.0, audio.seconds(file), 1e-3)
        val b = ByteBuffer.wrap(File(audio.dir, file).readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        fun loud(from: Int) = (from until from + 9600).maxOf { b.getFloat(44 + it * 4) }
        assertEquals(0.5f, loud(9600), 0.01f); assertEquals(0.25f, loud(60_000), 0.01f)
    }

    @Test fun foldersOpen() {
        val all = folder("out")
        check(open(File(all, "Song/Night.logicx")))  // the recordings are beside it
        check(open(File(all, "Song")))
        assertEquals(1, audio.list().size)
    }

    @Test fun whatIsNotAProjectSaysSo() {
        fun trouble(f: File) = runCatching { open(f) }.exceptionOrNull().let { assertTrue("$it", it is LogicFormatException); it!!.message!! }
        assertTrue("neither" in trouble(File(home, "a.zip").apply { writeText("no") }))
        assertTrue("no Logic Pro project" in trouble(File(home, "empty").apply { mkdirs() }))
        val all = folder("bad"); val data = File(all, "Song/Night.logicx/Alternatives/004/ProjectData")
        data.writeText("nothing"); assertTrue("does not know" in trouble(File(all, "Song")))
        // Cut short anywhere, it opens in part or says that it cannot.
        for (i in 0..60) { data.writeBytes(music.copyOf(music.size * i / 60)); runCatching { open(File(all, "Song")) }.exceptionOrNull()?.let { assertTrue("$i: ${it.stackTraceToString()}", it is LogicFormatException) } }
        File(all, "Song/Other.logicx").mkdirs(); assertTrue("several" in trouble(File(all, "Song")))
    }

    @Test fun damageIsSurvived() {
        val sounds = mapOf("Voé.aif" to LogicSound("v.wav", 44100, 2.0)); val random = java.util.Random(1)
        repeat(1500) {
            val d = music.clone(); repeat(1 + random.nextInt(30)) { d[random.nextInt(d.size)] = random.nextInt(256).toByte() }
            try { readLogicSong(d).toProject("x", sounds) } catch (_: LogicFormatException) {}
        }
    }

    @Test fun whatPlaysBeforeBarOneMovesAll() {
        val d = LogicWriter().run {
            item("Song", 400); sequence(44, "Riff", Bar); list(44, note(0, 60, 100, 480)); list(0, tempo(-2 * Bar, 100.0), tempo(0, 140.0)); list(8, marker(0, 1))
            sequence(4, "", 0, starts = -Bar); list(4, midi(0, 1, 44), midi(Bar, 1, 44)); bytes()
        }
        val r = readLogicSong(d).toProject("x", emptyMap()); val p = r.project
        assertEquals(listOf(0.0, 4.0), p.tracks.single().regions.map { it.start }); assertEquals(100, p.bpm); assertEquals(listOf(TempoChange(4.0, 140)), p.tempoChanges)
        assertEquals(4.0, p.markers.single().beat, 0.0); assertTrue("1 bar later" in r.notes[0])
    }

    @Test fun binaryPlistsAreRead() {
        // {"a": [120.0, true, "é"], "b": 300}
        val parts = listOf(byteArrayOf(0xD2.toByte(), 1, 2, 3, 4), byteArrayOf(0x51, 'a'.code.toByte()), byteArrayOf(0x51, 'b'.code.toByte()), byteArrayOf(0xA3.toByte(), 5, 6, 7), byteArrayOf(0x11, 1, 44),
            ByteBuffer.allocate(9).put(0x23).putDouble(120.0).array(), byteArrayOf(9), byteArrayOf(0x61, 0, 0xE9.toByte()))
        val offsets = parts.runningFold(8) { at, p -> at + p.size }
        val tail = ByteBuffer.allocate(32).put(ByteArray(6)).put(1).put(1).putLong(parts.size.toLong()).putLong(0).putLong(offsets.last().toLong()).array()
        val all = parts.fold("bplist00".toByteArray()) { a, p -> a + p } + offsets.dropLast(1).map { it.toByte() }.toByteArray() + tail
        assertEquals(mapOf("a" to listOf(120.0, true, "é"), "b" to 300L), readPlist(all))
        assertNull(readPlist("bplist00".toByteArray() + ByteArray(60) { -1 })); assertNull(readPlist(ByteArray(0)))
    }

    @Test fun cafIsDecoded() {
        val frames = 4800
        val b = ByteBuffer.allocate(8 + 12 + 32 + 12 + 4 + frames * 4).put("caff".toByteArray()).putInt(0x10000).put("desc".toByteArray()).putLong(32).putDouble(48000.0)
            .put("lpcm".toByteArray()).putInt(2).putInt(4).putInt(1).putInt(2).putInt(16).put("data".toByteArray()).putLong(-1).putInt(0).order(ByteOrder.LITTLE_ENDIAN)
        repeat(frames) { b.putShort(16384).putShort(-8192) }
        val out = File(home, "c.wav"); assertTrue(WavFile(out).use { decodeApple(ByteArrayInputStream(b.array()), it) })
        val x = ByteBuffer.wrap(out.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(44 + frames * 8, x.capacity()); assertEquals(0.5f, x.getFloat(44), 0f); assertEquals(-0.25f, x.getFloat(48), 0f)
        assertEquals(48000, soundRate(ByteArrayInputStream(b.array())))
        assertFalse(WavFile(out).use { decodeApple(ByteArrayInputStream("RIFFxxxxWAVE".toByteArray()), it) })
    }

    @Test fun namesSayTheInstrument() {
        val all = mapOf("Bass Drum" to Instrument.Drums, "808 Bass" to Instrument.SynthBass, "Liverpool Bass" to Instrument.Bass, "Lead Gtr" to Instrument.Guitar, "Classic Electric Piano" to Instrument.ElectricPiano, "Studio Strings" to Instrument.Strings, "Hats" to Instrument.Drums, "Inst 3" to Instrument.Piano)
        all.forEach { (n, i) -> assertEquals(n, i, instrumentNamed(n)) }
    }
}
