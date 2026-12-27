package com.riffforge.share

import com.riffforge.model.Project
import com.riffforge.model.unfrozen
import com.riffforge.platform.logError
import com.riffforge.storage.decodeProject
import com.riffforge.storage.encodeProject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** Where a project that has arrived goes. */
enum class Place { Replace, Beside }

/** What sharing is doing, for the screen. */
sealed interface ShareState {
    data object Idle : ShareState
    data class Calling(val peer: String) : ShareState
    /** Both devices show [code]. Once [answered], the other one has yet to. */
    class Check(val peer: String, val code: String, val sending: Boolean, val answered: Boolean, val answer: (Boolean) -> Unit) : ShareState
    /** The project is here already, changed at [here]; the one that comes was at [there]. */
    class Clash(val peer: String, val name: String, val here: Long, val there: Long, val answer: (Place?) -> Unit) : ShareState
    /** [done] is null while it is not known how much there is to do. */
    data class Moving(val peer: String, val sending: Boolean, val done: Float?) : ShareState
    /** [project] is what has arrived. */
    data class Ended(val good: Boolean, val text: String, val project: String? = null) : ShareState
}

/** The projects on this device. Called from other threads. */
interface Desk {
    /** False while something is going on that must not be disturbed. */
    val free: Boolean
    fun find(id: String): Pair<Project, Long>?
    /** Puts a project away, in place of the one with this [id] if there is one, or as a new one. Returns its id. */
    fun place(id: String?, p: Project, modified: Long): String
}

@Serializable private data class Hello(val name: String, val app: String)

/** Whether version [a] is later than [b]. */
internal fun later(a: String, b: String): Boolean {
    val (x, y) = listOf(a, b).map { v -> v.split('.').map { p -> p.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 } }
    for (i in 0 until maxOf(x.size, y.size)) { val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }; if (d != 0) return d > 0 }
    return false
}

/** Sends projects straight to other devices on the same network, and takes theirs. One at a time. */
class Nearby(private val id: String, val name: String, private val system: String, private val app: String, private val shelves: Shelves, private val desk: Desk) : AutoCloseable {
    val state = MutableStateFlow<ShareState>(ShareState.Idle)
    val peers = MutableStateFlow(emptyList<Peer>())
    /** Whether others can find this device. */
    val on = MutableStateFlow(false)
    /** The port others reach this device on. */
    @Volatile var port = 0; private set

    private class Session { @Volatile var channel: Channel? = null; @Volatile var socket: Socket? = null; @Volatile var ended = false; val question = AtomicReference<CompletableFuture<*>?>() }
    private val session = AtomicReference<Session?>()
    private var door: ServerSocket? = null
    private var finder: Finder? = null

    @Synchronized
    fun open() {
        if (door != null) return
        val d = ServerSocket()
        try { d.reuseAddress = true; d.bind(InetSocketAddress(SharePort)) } catch (_: IOException) { d.close(); door = ServerSocket(0) }
        val listening = door ?: d; door = listening; port = listening.localPort
        on.value = true
        try {
            finder = Finder(Beacon(id = id, name = name, system = system, port = port)).also { f ->
                thread(isDaemon = true, name = "share-peers") { kotlinx.coroutines.runBlocking { f.peers.collect { if (finder === f) peers.value = it } } }
            }
        } catch (e: IOException) { logError("Devices cannot be looked for", e) }  // an address can still be typed
        thread(isDaemon = true, name = "share-door") {
            while (!listening.isClosed) {
                val s = try { listening.accept() } catch (_: IOException) { break }
                // Nothing is asked for on this device while it is recording or already sharing.
                val mine = Session().apply { socket = s }
                if (!desk.free || !session.compareAndSet(null, mine)) { thread(isDaemon = true) { Channel.turnAway(s) }; continue }
                run(mine, quiet = true) { receive(mine, s) }
            }
        }
    }

    /** Stops being found. What is on its way goes on. */
    @Synchronized
    override fun close() {
        door?.close(); door = null
        finder?.close(); finder = null
        on.value = false; peers.value = emptyList()
    }

    fun send(to: Peer, projectId: String, p: Project, modified: Long) = send(to.name, to.address, to.port, projectId, p, modified)

    /** To an address the user typed, as 192.168.1.20 or 192.168.1.20:47823. */
    fun send(address: String, projectId: String, p: Project, modified: Long) {
        val parts = address.trim().split(':'); val port = if (parts.size > 1) parts[1].toIntOrNull() else SharePort
        val bytes = parts[0].split('.').map { it.toIntOrNull()?.takeIf { n -> n in 0..255 } }
        if (parts.size > 2 || port == null || port !in 1..65535 || bytes.size != 4 || null in bytes) { state.value = ShareState.Ended(false, "That is not an address. It looks like 192.168.1.20."); return }
        send(parts[0], InetAddress.getByAddress(ByteArray(4) { bytes[it]!!.toByte() }), port, projectId, p, modified)
    }

    private fun send(name: String, address: InetAddress, port: Int, projectId: String, p: Project, modified: Long) {
        val mine = Session()
        if (!session.compareAndSet(null, mine)) return
        state.value = ShareState.Calling(name)
        run(mine) {
            val s = Socket().also { mine.socket = it }
            try { s.connect(InetSocketAddress(address, port), 6000) } catch (e: IOException) {
                s.close(); throw ShareException("$name did not answer. Check that RiffForge is open there with sharing turned on, that both are on the same network, and that no firewall blocks it.")
            }
            give(mine, s, projectId, p, modified)
        }
    }

    /** Ends what is going on, or puts away its result. */
    fun cancel() {
        val s = session.get()
        if (s == null) { state.value = ShareState.Idle; return }
        s.ended = true
        s.question.get()?.cancel(true)
        s.channel?.close(); thread(isDaemon = true) { runCatching { s.socket?.close() } }
    }

    private fun run(s: Session, quiet: Boolean = false, f: () -> ShareState) = thread(isDaemon = true, name = "share") {
        val end = try { f() } catch (e: Throwable) {
            when {
                s.ended -> ShareState.Idle
                // Someone knocked and left: nothing the user should hear about.
                quiet && s.channel == null -> ShareState.Idle
                e is ShareException -> ShareState.Ended(false, e.message!!)
                e is SocketTimeoutException -> ShareState.Ended(false, "The other device stopped answering.")
                e is EOFException || e is java.net.SocketException -> ShareState.Ended(false, "The connection was lost, or the other device cancelled.")
                else -> { logError("Sharing failed", e); ShareState.Ended(false, "The project could not be shared. ${e.message.orEmpty()}".trim()) }
            }
        }
        s.channel?.close(); runCatching { s.socket?.close() }
        session.set(null)
        state.value = end
    }

    // --- The talk ------------------------------------------------------------------------------------------------

    private fun give(s: Session, socket: Socket, projectId: String, p: Project, modified: Long): ShareState {
        val c = Channel.open(socket, true).also { s.channel = it }
        c.output.say(Hail, json.encodeToString(Hello.serializer(), Hello(name, app)))
        val peer = plain(c.input.hear(Hail).let { json.decodeFromString(Hello.serializer(), it).name })
        // Nothing of the project leaves before both have agreed.
        var accepted = false
        ask<Boolean>(s, c, { a -> ShareState.Check(peer, c.code, true, false, a) }) { accepted = heardAnswer(c, peer) }.let { if (!it) { c.output.say(No, ""); c.leave(); return ShareState.Idle } }
        state.value = ShareState.Check(peer, c.code, true, true) {}
        val end = System.nanoTime() + Patience
        while (!accepted) { if (c.hasNews(250)) accepted = heardAnswer(c, peer) else if (System.nanoTime() > end) throw ShareException("$peer did not accept in time.") }

        state.value = ShareState.Moving(peer, true, null)
        val sent = p.unfrozen(); val items = shelves.pack(sent)
        c.output.say(Here, json.encodeToString(Offer.serializer(), Offer(projectId, modified, app, encodeProject(sent), items)))
        c.patience((Patience / 1_000_000).toInt() + 60_000)  // it may have to ask what to replace
        val wanted = c.input.hear(Need).split(',').filter { it.isNotEmpty() }.map { items[it.toInt()] }
        val meter = Meter(peer, true, wanted.sumOf { it.size })
        val buffer = ByteArray(1 shl 16)
        wanted.forEach { i ->
            shelves.file(i.shelf, i.name).inputStream().use { f ->
                var left = i.size
                while (left > 0) {
                    val n = f.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                    if (n < 0) throw ShareException("${i.name} changed while it was being sent.")
                    c.output.write(buffer, 0, n); left -= n; meter.add(n)
                }
            }
        }
        c.output.flush()
        val same = c.input.hear(Done) == "same"
        return ShareState.Ended(true, if (same) "$peer already has this version of “${p.name}”." else "“${p.name}” is on $peer.")
    }

    private fun heardAnswer(c: Channel, peer: String): Boolean { c.input.hear(Yes, declined = "$peer declined."); return true }

    private fun receive(s: Session, socket: Socket): ShareState {
        val c = Channel.open(socket, false)
        c.output.say(Hail, json.encodeToString(Hello.serializer(), Hello(name, app)))
        val peer = plain(c.input.hear(Hail).let { json.decodeFromString(Hello.serializer(), it).name })
        s.channel = c
        val gone = "$peer cancelled."
        if (!ask<Boolean>(s, c, { a -> ShareState.Check(peer, c.code, false, false, a) }) { c.input.hear(0, declined = gone) }) { c.output.say(No, ""); c.leave(); return ShareState.Idle }
        c.output.say(Yes, "")
        state.value = ShareState.Check(peer, c.code, false, true) {}
        c.patience((Patience / 1_000_000).toInt() + 120_000)  // the other user has to agree, and its files to be read
        val offer = json.decodeFromString(Offer.serializer(), c.input.hear(Here, declined = gone))
        c.patience(30_000)
        state.value = ShareState.Moving(peer, false, null)
        fun refuse(here: String, there: String): Nothing { c.output.say(No, there); c.leave(); throw ShareException(here) }
        if (later(offer.app, app)) refuse("$peer has RiffForge ${offer.app}, which is newer than $app here. Update this device first.", "$name has an older RiffForge ($app). Update it first.")
        val sent = try { decodeProject(offer.project) } catch (e: Exception) { logError("A shared project is unreadable", e); refuse("The project from $peer could not be read.", "$name could not read the project.") }
        if (offer.items.any { it.size < 0 || it.size > MaxFile } || offer.items.size > 10_000) refuse("The project from $peer is too large.", "The project is too large for $name.")

        val names = HashMap<Pair<Shelf, String>, String>()
        val missing = offer.items.withIndex().filter { (_, i) -> shelves.same(i)?.also { names[i.shelf to i.name] = it } == null }
        val total = missing.sumOf { it.value.size }
        if (total > shelves.space - Spare) refuse("There is not enough space here for “${sent.name}”. It needs ${megabytes(total)}.", "$name has not enough space. The project needs ${megabytes(total)}.")
        val here = if (isProjectId(offer.id)) desk.find(offer.id) else null
        if (here != null && missing.isEmpty() && here.first == sent.withFiles(names)) {
            c.output.say(Need, ""); c.output.say(Done, "same")
            return ShareState.Ended(true, "“${sent.name}” is already here, just as it is on $peer.", offer.id)
        }
        val place = if (here == null) Place.Replace else ask<Place?>(s, c, { a -> ShareState.Clash(peer, sent.name, here.second, offer.modified, a) }) { c.input.hear(0, declined = gone) }
        if (place == null) { c.output.say(No, ""); c.leave(); return ShareState.Idle }

        c.output.say(Need, missing.joinToString(",") { "${it.index}" })
        val meter = Meter(peer, false, total); val buffer = ByteArray(1 shl 16)
        val parts = ArrayList<Pair<Item, File>>(); val put = ArrayList<File>()
        try {
            missing.forEach { (_, i) ->
                val part = shelves.part(i); parts += i to part
                val sum = java.security.MessageDigest.getInstance("SHA-256")
                part.outputStream().use { f ->
                    var left = i.size
                    while (left > 0) {
                        val n = c.input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                        f.write(buffer, 0, n); sum.update(buffer, 0, n); left -= n; meter.add(n)
                    }
                }
                if (sum.digest().hex() != i.sha) throw ShareException("${i.name} was damaged on the way.")
            }
            // Only now, with everything here, does anything take its place.
            parts.forEach { (i, part) -> names[i.shelf to i.name] = shelves.put(i, part).also { put += shelves.file(i.shelf, it) } }
            val at = desk.place(offer.id.takeIf { place == Place.Replace && isProjectId(it) }, sent.withFiles(names), offer.modified)
            put.clear()
            runCatching { c.output.say(Done, "") }  // it is here even if the other side does not hear of it
            return ShareState.Ended(true, "“${sent.name}” has arrived from $peer.", at)
        } finally { parts.forEach { it.second.delete() }; put.forEach { it.delete() } }
    }

    /** Shows a question and waits for the user, and for what the other side may say meanwhile. */
    private fun <T> ask(s: Session, c: Channel, show: ((T) -> Unit) -> ShareState, onNews: () -> Unit): T {
        val answer = CompletableFuture<T>(); s.question.set(answer)
        state.value = show { answer.complete(it) }
        val end = System.nanoTime() + Patience; var news = false
        while (!answer.isDone) {
            if (s.ended) throw EOFException()
            // After its answer the other side has no more to say, but may still leave.
            if (c.hasNews(if (news) 1 else 200)) { onNews(); news = true }
            if (System.nanoTime() > end) throw ShareException("Nobody answered in time.")
        }
        s.question.set(null)
        return try { answer.get(0, TimeUnit.SECONDS) } catch (_: java.util.concurrent.CancellationException) { throw EOFException() }
    }

    private inner class Meter(val peer: String, val sending: Boolean, val total: Long) {
        private var done = 0L; private var shown = -1
        init { add(0) }
        fun add(n: Int) {
            done += n
            val percent = if (total == 0L) 100 else (done * 100 / total).toInt()
            if (percent != shown) { shown = percent; state.value = ShareState.Moving(peer, sending, percent / 100f) }
        }
    }

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
        const val Hail = 1; const val Yes = 2; const val No = 3; const val Here = 4; const val Need = 5; const val Done = 6
        const val Patience = 180_000_000_000L
        const val MaxText = 64 shl 20
        const val MaxFile = 2L shl 30
        const val Spare = 64L shl 20

        fun megabytes(n: Long) = "${(n + (1 shl 20) - 1) shr 20} MB"

        fun DataOutputStream.say(type: Int, text: String) { val b = text.encodeToByteArray(); writeByte(type); writeInt(b.size); write(b); flush() }
        /** Reads a message that must be of this [type], or a refusal, which is thrown. */
        fun DataInputStream.hear(type: Int, declined: String = "The other device declined."): String {
            val t = readUnsignedByte(); val size = readInt()
            if (size !in 0..MaxText) throw ShareException("What arrived was damaged.")
            // In parts, so that a false size costs no memory.
            val text = java.io.ByteArrayOutputStream().also { o -> val b = ByteArray(1 shl 16); var left = size; while (left > 0) { val n = read(b, 0, minOf(b.size, left)); o.write(b, 0, n); left -= n } }.toByteArray().decodeToString()
            if (t == No) throw ShareException(text.filter { !it.isISOControl() }.take(200).ifEmpty { declined })
            if (t != type) throw ShareException("The other device gave an answer that makes no sense.")
            return text
        }
    }
}
