package com.riffforge

import com.riffforge.model.*
import com.riffforge.storage.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class StorageTest {
    @get:Rule val folder = TemporaryFolder()

    private fun resample(from: Int, to: Int, hz: Double, seconds: Double): FloatArray {
        val x = FloatArray((from * seconds).toInt()) { sin(2 * PI * hz * it / from).toFloat() }
        val r = Resampler(from, to); val random = java.util.Random(1)
        var at = 0; val out = ArrayList<Float>()
        while (at < x.size) { val n = minOf(x.size - at, 1 + random.nextInt(4000)); r.process(x.copyOfRange(at, at + n), n).forEach { out += it }; at += n }
        r.finish().forEach { out += it }
        return out.toFloatArray()
    }

    @Test fun `resampling keeps pitch, level, timing and length`() {
        for ((from, to) in listOf(44100 to 48000, 96000 to 48000, 22050 to 48000)) {
            val y = resample(from, to, 1000.0, 0.5)
            assertEquals(to * 0.5, y.size.toDouble(), 2.0)
            for (i in 2000 until y.size - 2000) assertEquals("$from at $i", sin(2 * PI * 1000 * i / to), y[i].toDouble(), 2e-3)
        }
    }

    @Test fun `resampling down does not alias`() {
        val y = resample(96000, 48000, 30000.0, 0.2)
        assertTrue(y.drop(1000).dropLast(1000).maxOf { abs(it) } < 2e-3)
    }

    @Test fun `wav header describes the data`() {
        val f = folder.newFile()
        WavFile(f).use { it.write(listOf(floatArrayOf(0.5f, -1f), floatArrayOf(0f, 1f))); it.write(listOf(floatArrayOf(0.25f), floatArrayOf(2f))) }
        val b = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(44 + 24, b.capacity()); assertEquals(24, b.getInt(40)); assertEquals(b.capacity() - 8, b.getInt(4))
        assertEquals(listOf(3, 2), listOf(b.getShort(20).toInt(), b.getShort(22).toInt())); assertEquals(LibraryRate, b.getInt(24))
        assertEquals(listOf(0.5f, 0f, -1f, 1f, 0.25f, 2f), List(6) { b.getFloat(44 + 4 * it) })
    }

    @Test fun `decoded sound is split into channels`() {
        val b = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).apply { listOf(16384, -32768, 0, 8192, 1, 2).forEach { putShort(it.toShort()) }; flip() }
        val (l, r) = pcm(b, 3, 2)  // 16-bit, three channels
        assertArrayEquals(floatArrayOf(0.5f, 0.25f), l, 1e-6f); assertArrayEquals(floatArrayOf(-1f, 1 / 32768f), r, 1e-6f)
    }

    @Test fun `file names are made safe`() {
        assertEquals("a_b_c", safeName("a/b:c", "x")); assertEquals("x", safeName("..", "x")); assertEquals("x", safeName(null, "x"))
    }

    @Test fun `a project from before 0_5 is still there`() {
        val home = folder.newFolder()
        File(home, "project.json").writeText(encodeProject(Project(name = "Old one").addTrack(Instrument.Guitar)))
        val store = ProjectStore(home)
        assertEquals(listOf("Old one"), store.list().map { it.name })
        assertEquals(store.list()[0].id, store.current)
        assertFalse(File(home, "project.json").exists())
        assertEquals(store.current, ProjectStore(home).current)
    }

    @Test fun `new project ids are free`() {
        val store = ProjectStore(folder.newFolder()); val id = store.newId()
        assertNull(store.current); assertNull(store.load(id))
    }

    @Test fun `projects that were set aside for no reason come back`() {
        val home = folder.newFolder(); val sound = Project(name = "Mine").addTrack(Instrument.Guitar)
        val dir = File(home, "projects").apply { mkdirs() }; File(dir, "p1.json").writeText(encodeProject(Project())); File(home, "current-project").writeText("p1")
        File(home, "project-unreadable-1.json").writeText(encodeProject(sound)); File(home, "project-unreadable-2.json").writeText("{nonsense")
        val store = ProjectStore(home)
        assertEquals(1, store.restored); assertEquals(sound, decodeProject(File(dir, "${store.current}.json").readText())); assertEquals(2, store.list().size)
        assertFalse(File(home, "project-unreadable-1.json").exists()); assertTrue(File(home, "project-unreadable-2.json").exists())
        assertEquals(0, ProjectStore(home).restored)
        // Work begun since stays open.
        File(home, "project-unreadable-3.json").writeText(encodeProject(sound)); val open = store.current
        assertEquals(open, ProjectStore(home).current)
    }
}
