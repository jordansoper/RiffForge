package com.riffforge.audio

import com.riffforge.model.*
import com.riffforge.platform.PluginPrograms
import com.riffforge.platform.logError
import com.riffforge.storage.FoundPlugin
import com.riffforge.storage.Nowhere
import com.riffforge.storage.PluginList
import com.riffforge.storage.PluginShelf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** A parameter as a running plug-in has it. Values go from 0 to 1. [text] is what the plug-in calls the value. */
data class GuestParam(val id: String, val name: String, val group: String, val value: Double, val default: Double, val steps: Int, val text: String)

/**
 * One plug-in in a program of its own, so that when it fails the song plays on. They talk by a line at a time, as
 * desktop/cpp/guest/main.cpp has it. Sound goes by shared memory, to which [handle] is the engine's end.
 */
private class GuestProgram(what: Hosted, path: String, title: String, offline: Boolean, private val hear: (List<String>) -> Unit) {
    val handle: Long
    private val process: Process
    private val out = LinkedBlockingQueue<String>()
    @Volatile private var over = false

    init {
        val wire = PluginPrograms.wire("rf" + Random.nextLong(Long.MAX_VALUE).toString(36))
        handle = PluginPrograms.open(wire, what.plays, offline)
        if (handle == 0L) throw IOException("There is no memory to share with it.")
        process = try {
            PluginPrograms.program("run", what.format.key, path, what.id, wire, title).redirectError(ProcessBuilder.Redirect.to(Nowhere)).start()
        } catch (e: IOException) { PluginPrograms.close(handle); throw e }
        // A plug-in that hangs does not read either, and must not stop anyone who tells it something.
        Thread {
            try { process.outputStream.bufferedWriter(Charsets.UTF_8).use { w -> while (true) { val line = out.take(); if (line == Quit) break; w.write(line); w.write("\n"); if (out.isEmpty()) w.flush() } } } catch (_: IOException) {}
            if (!process.waitFor(3, TimeUnit.SECONDS)) process.destroyForcibly()
        }.apply { isDaemon = true; name = "plug-in, to"; start() }
        Thread {
            try { process.inputStream.bufferedReader(Charsets.UTF_8).forEachLine { hear(it.split('\t')) } } catch (_: IOException) {}
            if (!over) hear(listOf(Gone))
            out.put(Quit)
        }.apply { isDaemon = true; name = "plug-in, from"; start() }
    }

    val alive get() = process.isAlive
    fun say(vararg words: String) { if (!over) out.put(words.joinToString("\t")) }
    /** Once no engine uses it. */
    fun end() { if (over) return; over = true; out.put("quit"); out.put(Quit); PluginPrograms.close(handle) }
    fun kill() { process.destroyForcibly() }

    companion object { const val Quit = "\u0000"; const val Gone = "gone" }
}

/** The plug-ins from other makers of the project that is open. All of it is for the main thread. */
object Guests {
    enum class Status { Starting, Running, Missing, Stopped }

    /** Whether this device can run any. */
    val here get() = PluginPrograms.file != null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    // --- Which there are -------------------------------------------------------------------------------------------

    private var shelf: PluginShelf? = null
    val list: StateFlow<PluginList> get() = lists
    private val lists = MutableStateFlow(PluginList())
    /** The file that is being looked into. */
    val scanning: StateFlow<String?> get() = scans
    private val scans = MutableStateFlow<String?>(null)

    fun begin(files: File) { if (shelf != null || !here) return; shelf = PluginShelf(File(files, "plugins.json")).also { lists.value = it.load() } }

    fun scan(all: Boolean = false) {
        val s = shelf ?: return
        if (scans.value != null) return
        scans.value = ""
        scope.launch {
            try {
                val new = withContext(Dispatchers.IO) { s.scan(lists.value, all) { scans.value = it }.also(s::save) }
                lists.value = new
            } finally { scans.value = null }
            retry()
        }
    }
    fun setFolders(f: List<String>) { lists.update { it.copy(folders = f) }; scan() }
    /** Some makers gave several plug-ins the same id, so the name helps to choose. It may have changed since. */
    private fun find(h: Hosted): FoundPlugin? = lists.value.files.flatMap { it.found }.filter { it.format == h.format && it.id == h.id && (it.format == PluginFormat.Au || File(it.path).exists()) }.let { l -> l.find { it.name == h.name } ?: l.firstOrNull() }

    // --- Those that play -------------------------------------------------------------------------------------------

    data class Key(val channel: Long, val type: EffectType)

    /** One that the project has, and all there is to show of it. */
    class Live internal constructor(internal val key: Key, internal var slot: Int, internal var hosted: Hosted) {
        val name get() = hosted.name
        val status: StateFlow<Status> get() = state
        internal val state = MutableStateFlow(Status.Starting)
        /** Why it does not run. */
        val why: StateFlow<String?> get() = reason
        internal val reason = MutableStateFlow<String?>(null)
        val params: StateFlow<List<GuestParam>> get() = all
        internal val all = MutableStateFlow(emptyList<GuestParam>())
        /** Whether it has a window of its own. */
        val page: StateFlow<Boolean> get() = paged
        internal val paged = MutableStateFlow(false)
        /** In frames. */
        val latency: StateFlow<Int> get() = late
        internal val late = MutableStateFlow(0)
        internal var link: Any? = null                       // to its program
        internal var hanging: List<GuestParam>? = null       // while they are being listed
        internal var told = emptyList<HostedKnob?>()         // what its knobs turn, as it knows it
        internal val turned = HashMap<Int, Float>()          // where they are, as it knows it
        internal var known: String? = null                   // its settings, as last given or said
        internal var saving: Job? = null
        @Volatile internal var asked = 0                     // for its settings
        @Volatile internal var said = 0
        @Volatile internal var fresh: String? = null         // what it said, on its way to [known]
        fun param(id: String?) = all.value.find { it.id == id }
        internal fun put(id: String, value: Double, text: String?) = all.update { l -> l.map { if (it.id == id) it.copy(value = value, text = text ?: it.text) else it } }
    }
    private val Live.guest get() = link as GuestProgram?

    /** Those of the project that is open. */
    val live: StateFlow<Map<Key, Live>> get() = lives
    private val lives = MutableStateFlow(emptyMap<Key, Live>())
    private var rate = 48000
    private var project: Project? = null

    /** Something changed in a plug-in, not in the project. Gets the plug-in as it was in the project, and as it is now, with nothing to undo. */
    var onKeep: (Key, (EffectSlot) -> EffectSlot) -> Unit = { _, _ -> }
    var onTrouble: (String) -> Unit = {}

    /** The engine runs at another rate. */
    fun runAt(r: Int) { if (r <= 0 || r == rate) return; rate = r; lives.value.values.forEach { it.guest?.say("start", "$rate", "0") } }

    /** Starts, sets and stops them as [p] has it, which has no frozen tracks. */
    internal fun sync(p: Project) {
        project = p
        if (!here) return
        val wanted = LinkedHashMap<Key, Pair<Int, EffectSlot>>()
        for (t in p.channels) for (e in t.effects) if (e.hosted != null) wanted[Key(t.id, e.type)] = t.slot to e
        if (wanted.isEmpty() && lives.value.isEmpty()) return
        lives.value.values.filter { it.key !in wanted }.forEach(::drop)
        for ((k, w) in wanted) {
            val (slot, e) = w; val h = e.hosted!!
            var l = lives.value[k]
            // One that is as it was first added cannot be made so again otherwise.
            if (l != null && (!l.hosted.same(h) || h.state == null && l.hosted.state != null)) { drop(l); l = null }
            if (l == null) start(k, slot, e) else set(l, slot, e)
        }
    }

    private fun start(k: Key, slot: Int, e: EffectSlot) {
        val h = e.hosted!!; val l = Live(k, slot, h)
        lives.update { it + (k to l) }
        run(l, e)
    }

    private fun run(l: Live, e: EffectSlot) {
        val h = e.hosted!!; l.hosted = h
        val file = find(h)
        if (file == null) {
            l.state.value = Status.Missing
            if (!lists.value.scanned) scan()
            return
        }
        l.state.value = Status.Starting; l.reason.value = null
        l.told = emptyList(); l.turned.clear(); l.known = h.state; l.hanging = null
        val channel = project?.channels?.find { it.id == l.key.channel }?.name
        try {
            var me: GuestProgram? = null
            me = GuestProgram(h, file.path, h.name + (channel?.let { " – $it" } ?: ""), false) { w ->
                if (w[0] == "state" && w.size > 2) { l.fresh = w[2]; l.said = w[1].toIntOrNull() ?: 0 }
                scope.launch { if (l.guest === me && me != null) hear(l, w) }
            }
            l.link = me
        } catch (x: IOException) { logError("A plug-in did not start", x); l.state.value = Status.Stopped; l.reason.value = x.message; return }
        h.state?.let { l.guest?.say("restore", it) }
        l.guest?.say("start", "$rate", "0"); l.guest?.say("params")
        set(l, l.slot, e)
        PluginPrograms.put(0, l.slot, l.key.type.ordinal - EffectType.Guest1.ordinal, l.guest!!.handle)
    }

    /** Tells it what differs. */
    private fun set(l: Live, slot: Int, e: EffectSlot) {
        val h = e.hosted!!; val was = l.hosted; l.hosted = h
        val g = l.guest ?: return
        if (l.slot != slot) { PluginPrograms.put(0, l.slot, l.place, 0); l.slot = slot; PluginPrograms.put(0, slot, l.place, g.handle) }
        if (h.state != null && h.state !== was.state && h.state != l.known) { l.known = h.state; l.turned.clear(); g.say("restore", h.state) }
        if (h.knobs != l.told) {
            for (i in 0 until HostedKnobs) if (h.knobs.getOrNull(i)?.id != l.told.getOrNull(i)?.id) l.turned -= i
            l.told = h.knobs
            // It counts them, so one that turns nothing turns what no plug-in has.
            g.say(*(listOf("knobs") + h.knobs.map { it?.id ?: "$NoParam" }).toTypedArray())
        }
        h.knobs.forEachIndexed { i, k ->
            val v = e.values[i]
            if (k == null || v == null || v < 0f) { l.turned -= i; return@forEachIndexed }
            if (l.turned[i] == v) return@forEachIndexed
            l.turned[i] = v
            // It hears of this now, playing or not. The engine need not tell it again.
            PluginPrograms.own(g.handle, i, v)
            g.say("set", k.id, "$v")
            l.put(k.id, v.toDouble(), null)
            saveSoon(l)
        }
    }
    private val Live.place get() = key.type.ordinal - EffectType.Guest1.ordinal

    private fun leave(l: Live) {
        l.saving?.cancel(); l.saving = null
        val g = l.guest ?: return
        PluginPrograms.put(0, l.slot, l.place, 0)
        l.link = null
        g.end()
    }
    private fun drop(l: Live) { leave(l); lives.update { it - l.key } }

    private fun slotOf(l: Live) = project?.channels?.find { it.id == l.key.channel }?.slotOf(l.key.type)?.takeIf { l.hosted.same(it.hosted) }

    /** After it stopped, or when it hangs. */
    fun restart(l: Live) { l.guest?.kill(); leave(l); l.all.value = emptyList(); slotOf(l)?.let { run(l, it) } }
    private fun retry() { lives.value.values.filter { it.state.value == Status.Missing }.forEach { restart(it) } }

    private fun hear(l: Live, w: List<String>) {
        fun at(i: Int) = w.getOrNull(i).orEmpty()
        when (w[0]) {
            "ready" -> { l.state.value = Status.Running; l.late.value = at(1).toIntOrNull() ?: 0; l.paged.value = PluginPrograms.windows && at(2) == "1"; if (l.known == null) saveSoon(l) }
            "latency" -> l.late.value = at(1).toIntOrNull() ?: 0
            "params" -> l.hanging = emptyList()
            "param" -> l.hanging = l.hanging.orEmpty() + GuestParam(at(1), at(2), at(3), at(4).toDoubleOrNull() ?: 0.0, at(5).toDoubleOrNull() ?: 0.0, at(6).toIntOrNull() ?: 0, at(7))
            "end" -> {
                val all = l.hanging.orEmpty(); l.hanging = null
                l.all.value = all
                if (l.hosted.knobs.isEmpty() && all.isNotEmpty()) {
                    val first = all.take(HostedKnobs).map { it.knob }
                    onKeep(l.key) { e -> e.hosted!!.let { h -> if (h.knobs.isEmpty()) e.copy(hosted = h.copy(knobs = first)) else e } }
                }
            }
            "text" -> l.put(at(1), at(2).toDoubleOrNull() ?: return, at(3))
            "changed" -> {
                val v = at(2).toDoubleOrNull() ?: return
                l.put(at(1), v, at(3))
                val i = l.told.indexOfFirst { it?.id == at(1) }; val was = l.turned[i]
                if (was != null) {
                    val now = v.toFloat().coerceIn(0f, 1f)
                    l.guest?.let { PluginPrograms.own(it.handle, i, now) }
                    l.turned[i] = now
                    onKeep(l.key) { e -> if (e.values[i] == was) e.copy(values = e.values + (i to now)) else e }
                }
                saveSoon(l)
            }
            "dirty" -> saveSoon(l)
            "state" -> learn(l)
            "error" -> l.reason.value = at(1)
            GuestProgram.Gone -> {
                val ran = l.state.value == Status.Running
                leave(l); l.state.value = Status.Stopped
                if (ran) l.reason.value = null
                onTrouble(if (ran) "${l.name} stopped working. The song plays on without it." else "${l.name} could not be started. ${l.reason.value.orEmpty()}".trim())
            }
        }
    }

    /** Puts settings that it said into the project. */
    private fun learn(l: Live) {
        val new = l.fresh ?: return; l.fresh = null
        val was = l.known
        if (new == was) return
        l.known = new
        // What can be undone has them too, or undoing something else would take them back.
        onKeep(l.key) { e -> e.hosted!!.let { h -> if (h.state == was) e.copy(hosted = h.copy(state = new)) else e } }
    }
    private fun saveSoon(l: Live) { l.saving?.cancel(); l.saving = scope.launch { delay(500); l.saving = null; ask(l) } }
    private fun ask(l: Live) { l.guest?.say("save", "${++l.asked}") }

    /** Has the project know all that they were set to, before it is put away. */
    fun catchUp(most: Long = 1000) {
        val all = lives.value.values.filter { it.saving != null && it.guest?.alive == true && it.state.value == Status.Running }
        all.forEach { it.saving?.cancel(); it.saving = null; ask(it) }
        val end = System.nanoTime() + most * 1_000_000
        while (all.any { it.said < it.asked && it.guest?.alive == true } && System.nanoTime() < end) Thread.sleep(5)
        all.forEach(::learn)
    }

    /** Turns a parameter that no knob of the song's does. */
    fun turn(l: Live, id: String, value: Float) { l.put(id, value.toDouble(), null); l.guest?.say("set", id, "$value"); saveSoon(l) }
    fun openPage(l: Live) { l.guest?.say("open") }
    /** For tests: what a plug-in that fails does. */
    internal fun crash(l: Live) { l.guest?.say("die") }
    /** Blocks that did not come in time. */
    fun missed(l: Live) = l.guest?.let { PluginPrograms.late(it.handle) } ?: 0

    private const val NoParam = 0xFFFFFFFFL
    val GuestParam.knob get() = HostedKnob(id, name, steps)

    // --- For exporting ---------------------------------------------------------------------------------------------

    /** Plug-ins that play a song for engine [target], which waits for them. */
    internal class Offstage(private val target: Long) {
        private class One(val name: String, val channel: Int, val place: Int, val program: GuestProgram, val heard: LinkedBlockingQueue<List<String>>)
        private val all = ArrayList<One>()

        /** Slow. Gives an error message or null. One that is not on this device is left out, as it is when the song is played. */
        fun start(p: Project): String? {
            if (!here) return null
            for (t in p.channels) for (e in t.effects) {
                val h = e.hosted ?: continue; val file = find(h) ?: continue
                val heard = LinkedBlockingQueue<List<String>>()
                val g = try { GuestProgram(h, file.path, h.name, true) { heard.put(it) } } catch (x: IOException) { return "${h.name} could not be started. ${x.message.orEmpty()}" }
                all += One(h.name, t.slot, e.type.ordinal - EffectType.Guest1.ordinal, g, heard)
                h.state?.let { g.say("restore", it) }
                g.say(*(listOf("knobs") + h.knobs.map { it?.id ?: "$NoParam" }).toTypedArray())
                g.say("start", "$ExportRate", "1")
            }
            for (o in all) {
                var why = ""; val end = System.nanoTime() + 60_000_000_000L
                while (true) {
                    val w = o.heard.poll(maxOf(1, end - System.nanoTime()), TimeUnit.NANOSECONDS) ?: return "${o.name} took too long to start."
                    if (w[0] == "ready") break
                    if (w[0] == "error") why = w.getOrNull(1).orEmpty()
                    if (w[0] == GuestProgram.Gone) return "${o.name} could not be started. $why".trim()
                }
                PluginPrograms.put(target, o.channel, o.place, o.program.handle)
            }
            return null
        }
        /** Whether one of them failed meanwhile. */
        fun trouble(): String? = all.find { !it.program.alive || PluginPrograms.late(it.program.handle) > 0 }?.let { "${it.name} stopped working, so nothing was exported. Try again, or turn it off." }
        fun end() { all.forEach { PluginPrograms.put(target, it.channel, it.place, 0); it.program.end() }; all.clear() }
    }
    private const val ExportRate = 48000
}
