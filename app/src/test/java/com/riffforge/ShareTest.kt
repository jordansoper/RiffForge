package com.riffforge

import com.riffforge.model.*
import com.riffforge.share.*
import com.riffforge.storage.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/** Two devices in one: their real connection, encryption and files, through this computer's own network. */
@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [36])
class ShareTest {
    @get:Rule val folder = TemporaryFolder()
    private val devices = ArrayList<Device>()
    @After fun close() = devices.forEach { it.nearby.cancel(); it.nearby.close() }

    private inner class Device(name: String, version: String = "1.0") : Desk {
        val home: File = folder.newFolder(name)
        val store = ProjectStore(home); val audio = AudioLibrary(File(home, "audio")); val captures = CaptureLibrary(File(home, "captures").apply { mkdirs() })
        override var free = true
        override fun find(id: String) = if (store.modified(id) == 0L) null else store.load(id)!! to store.modified(id)
        override fun place(id: String?, p: Project, modified: Long) = (id ?: store.newId()).also { assertTrue(store.save(it, p, modified)) }
        val nearby = Nearby("id-$name", name, "Test", version, Shelves(audio, captures), this)
        val peer get() = Peer("id", "peer", "Test", InetAddress.getLoopbackAddress(), nearby.port)
        val state get() = nearby.state.value
        init { devices += this; nearby.open() }
        fun wav(name: String, seed: Int, frames: Int = 30_000) { val r = java.util.Random(seed.toLong()); WavFile(File(audio.dir, name)).use { it.write(listOf(FloatArray(frames) { r.nextFloat() })) } }
        inline fun <reified T : ShareState> await(): T { val end = System.nanoTime() + 15_000_000_000; while (state !is T) { assertTrue("waiting for ${T::class.simpleName}, at $state", System.nanoTime() < end); Thread.sleep(5) }; return state as T }
        fun end() = await<ShareState.Ended>().also { nearby.cancel() }
    }
    private fun song(vararg files: String) = Project(
        "Song", tracks = listOf(
            Track(1, 0, "Audio", Instrument.Audio, regions = files.mapIndexed { i, f -> Region(10L + i, i * 4.0, 4.0, clip = AudioClip(f)) }),
            Track(2, 1, "Guitar", Instrument.entries.first { it.isStringed }, effects = listOf(EffectSlot(EffectType.Neural, capture = "amp.nam", impulse = "cab.wav"), EffectSlot(EffectType.Convolution, impulse = "cab.wav"))),
        ),
    )
    private fun Device.files() = song("a.wav", "b.wav").also { wav("a.wav", 1); wav("b.wav", 2, 200_000); File(captures.dir, "amp.nam").writeText("{amp}"); File(captures.dir, "cab.wav").writeText("RIFFcab"); File(captures.dir, "rooms").mkdirs(); File(captures.dir, "rooms/cab.wav").writeText("RIFFroom") }
    /** Both users see the same code and agree. */
    private fun agree(from: Device, to: Device) {
        val a = from.await<ShareState.Check>(); val b = to.await<ShareState.Check>()
        assertEquals(a.code, b.code); assertTrue(Regex("\\d{3} \\d{3}").matches(a.code)); assertTrue(a.sending && !b.sending)
        b.answer(true); a.answer(true)
    }

    @Test fun `a project arrives with everything it needs`() {
        val a = Device("Phone"); val b = Device("Laptop"); val p = a.files()
        // Under one of the names there is something else there, and one file is there already under another name.
        b.wav("a.wav", 99); b.wav("mine.wav", 2, 200_000)
        a.nearby.send(b.peer, "p100", p, 5_000_000); agree(a, b)
        val end = b.end(); assertTrue(end.text, end.good); assertEquals("p100", end.project)
        a.end().let { assertTrue(it.text, it.good) }
        val here = b.store.load("p100")!!
        assertEquals(listOf("a (2).wav", "mine.wav"), here.tracks[0].regions.map { it.clip!!.file })
        assertArrayEquals(File(a.audio.dir, "a.wav").readBytes(), File(b.audio.dir, "a (2).wav").readBytes())
        assertEquals("{amp}", File(b.captures.dir, here.tracks[1].effects[0].capture!!).readText())
        assertEquals("RIFFcab", File(b.captures.dir, here.tracks[1].effects[0].impulse!!).readText())
        assertEquals("RIFFroom", File(b.captures.dir, "rooms/" + here.tracks[1].effects[1].impulse!!).readText())
        assertEquals(5_000_000, b.store.modified("p100"))
        assertEquals(listOf("a (2).wav", "a.wav", "mine.wav"), b.audio.dir.list()!!.sorted())
    }

    @Test fun `one sent back can replace the old one, or go beside it`() {
        val a = Device("Phone"); val b = Device("Laptop"); val p = a.files()
        a.nearby.send(b.peer, "p100", p, 1_000_000); agree(a, b); b.end(); a.end()
        // Unchanged, there is nothing to do.
        a.nearby.send(b.peer, "p100", p, 1_000_000); agree(a, b)
        assertTrue("already" in b.end().text); assertTrue("already" in a.end().text)
        for ((place, count) in listOf(Place.Replace to 1, Place.Beside to 2)) {
            val changed = b.store.load("p100")!!.copy(name = "Changed", bpm = 90 + count)
            a.store.save("p100", p, 1_000_000)
            b.nearby.send(a.peer, "p100", changed, 9_000_000); agree(b, a)
            val clash = a.await<ShareState.Clash>(); assertEquals(1_000_000L to 9_000_000L, clash.here to clash.there)
            clash.answer(place); val at = a.end().project!!; b.end()
            assertEquals(count, a.store.list().size); assertEquals(changed, a.store.load(at)); assertEquals(place == Place.Replace, at == "p100")
            assertEquals("the same files are not kept twice", 2, a.audio.list().size)
        }
    }

    @Test fun `nothing is sent unless both agree`() {
        val a = Device("Phone"); val b = Device("Laptop"); val p = a.files()
        a.nearby.send(b.peer, "p1", p, 1); b.await<ShareState.Check>().answer(false)
        assertEquals("Laptop declined.", a.end().text); assertTrue(b.store.list().isEmpty())
        Thread.sleep(300)
        a.nearby.send(b.peer, "p1", p, 1); b.await<ShareState.Check>().answer(true); a.await<ShareState.Check>().answer(false)
        assertEquals("Phone cancelled.", b.end().text); assertTrue(b.store.list().isEmpty())
        Thread.sleep(300)
        // The sender leaves while the other user is still looking.
        a.nearby.send(b.peer, "p1", p, 1); b.await<ShareState.Check>(); a.nearby.cancel()
        assertFalse(b.end().good); assertTrue(b.audio.list().isEmpty())
    }

    @Test fun `a transfer cut short leaves nothing behind`() {
        val a = Device("Phone"); val b = Device("Laptop"); a.wav("a.wav", 1, 12_000_000)
        a.nearby.send(b.peer, "p1", song("a.wav"), 1); agree(a, b)
        while ((b.state as? ShareState.Moving)?.done.let { it == null || it < 0.05f }) { assertFalse("${b.state}", b.state is ShareState.Ended); Thread.sleep(1) }
        a.nearby.cancel()
        assertFalse(b.end().good); assertTrue(b.store.list().isEmpty()); assertEquals(0, b.audio.dir.list()!!.size)
    }

    @Test fun `an older app does not take what it might not understand`() {
        val a = Device("Phone", "1.2"); val b = Device("Laptop", "1.1.9")
        a.nearby.send(b.peer, "p1", song(), 1); agree(a, b)
        assertTrue("newer" in b.end().text); assertTrue("older" in a.end().text); assertTrue(b.store.list().isEmpty())
        assertTrue(later("0.11.0", "0.10.3")); assertFalse(later("0.10.3", "0.10.3")); assertFalse(later("0.10", "0.10.1"))
    }

    @Test fun `a device that is busy or recording is left alone`() {
        val a = Device("Phone"); val b = Device("Laptop"); b.free = false
        a.nearby.send(b.peer, "p1", song(), 1)
        assertTrue("busy" in a.end().text); assertEquals(ShareState.Idle, b.state)
        a.nearby.send("not an address", "p1", song(), 1); assertFalse(a.end().good)
        b.free = true; a.nearby.send("127.0.0.1:${b.nearby.port}", "p1", song(), 1); agree(a, b); assertTrue(a.end().good); b.end()
    }

    @Test fun `hostile names stay inside the library`() {
        val b = Device("Laptop"); val shelves = Shelves(b.audio, b.captures)
        for (n in listOf("../../evil.wav", "..\\evil.wav", "/etc/x", "", "...wav", "x.exe")) {
            val i = Item(Shelf.Audio, n, 0, ""); val put = shelves.put(i, shelves.part(i))
            assertTrue(put, put.endsWith(".wav") && File(b.audio.dir, put).canonicalFile.parentFile == b.audio.dir.canonicalFile)
        }
    }

    @Test fun `someone in between shows, and what is changed is refused`() {
        // A listener that joins the two callers by itself: each side then has another code.
        val door = ServerSocket(0, 1, InetAddress.getLoopbackAddress()); val far = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val codes = arrayOfNulls<String>(4)
        val jobs = listOf(
            thread { codes[0] = Channel.open(Socket(door.inetAddress, door.localPort), true).code },
            thread { codes[1] = Channel.open(door.accept(), false).code },
            thread { codes[2] = Channel.open(Socket(far.inetAddress, far.localPort), true).code },
            thread { codes[3] = Channel.open(far.accept(), false).code },
        )
        jobs.forEach { it.join(10_000) }
        assertEquals(codes[0], codes[1]); assertEquals(codes[2], codes[3]); assertNotEquals(codes[0], codes[2])

        // A wire that turns over one bit, once the hands are shaken.
        val near = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) {
            val x = near.accept(); val y = Socket(far.inetAddress, far.localPort)
            fun pipe(from: InputStream, to: java.io.OutputStream, spoil: Int) = thread(isDaemon = true) { runCatching { var at = 0; while (true) { val b = from.read(); if (b < 0) break; to.write(if (at++ == spoil) b xor 1 else b); to.flush() } } }
            pipe(x.getInputStream(), y.getOutputStream(), 17 + 32 + 1 + 91 + 32 + 6); pipe(y.getInputStream(), x.getOutputStream(), -1)
        }
        var failed: Throwable? = null
        val reader = thread { failed = runCatching { Channel.open(far.accept(), false).input.readUTF() }.exceptionOrNull() }
        val c = Channel.open(Socket(near.inetAddress, near.localPort), true); c.output.writeUTF("hello there"); c.output.flush()
        reader.join(10_000); assertTrue("$failed", failed is ShareException)
    }

    @Test fun `devices find each other, and see each other leave`() {
        val a = Device("Phone"); val b = Device("Laptop")
        fun until(what: String, f: () -> Boolean) { val end = System.nanoTime() + 10_000_000_000; while (!f()) { assertTrue(what, System.nanoTime() < end); Thread.sleep(20) } }
        until("found") { a.nearby.peers.value.any { it.name == "Laptop" && it.port == b.nearby.port } && b.nearby.peers.value.any { it.name == "Phone" } }
        assertTrue(a.nearby.peers.value.none { it.name == "Phone" })
        b.nearby.close(); until("gone") { a.nearby.peers.value.none { it.name == "Laptop" } }
    }
}
