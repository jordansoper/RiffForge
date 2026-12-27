package com.riffforge.audio

import com.riffforge.model.Project
import com.riffforge.model.MidiSource
import com.riffforge.platform.Host
import com.riffforge.platform.logError
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import javax.sound.midi.MidiDevice
import javax.sound.midi.MidiMessage
import javax.sound.midi.MidiSystem
import javax.sound.midi.Receiver
import javax.sound.midi.Sequencer
import javax.sound.midi.ShortMessage
import javax.sound.midi.Synthesizer

/** Everything plugged in, by a name of its own. Java's built-in synthesizer and sequencer are left out. */
private fun ports(fits: (MidiDevice) -> Boolean): Map<String, MidiDevice.Info> {
    val found = LinkedHashMap<String, MidiDevice.Info>()
    MidiSystem.getMidiDeviceInfo().forEach { info ->
        val d = runCatching { MidiSystem.getMidiDevice(info) }.getOrNull() ?: return@forEach
        if (d is Sequencer || d is Synthesizer || !fits(d)) return@forEach
        // On Linux and macOS the name can be a bare number, and the description is what people know it by.
        val name = info.description.takeIf { it.isNotBlank() && !it.startsWith("No details") && !it.startsWith("External MIDI") } ?: info.name
        found[generateSequence(1) { it + 1 }.map { if (it == 1) name else "$name ($it)" }.first { it !in found }] = info
    }
    return found
}

private fun worker(name: String) = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, name).apply { isDaemon = true; priority = Thread.MAX_PRIORITY } }

private const val LookEvery = 3L

/** Listens to every connected MIDI keyboard. The callbacks run on MIDI threads. */
class MidiInputs(
    host: Host, private val on: (pitch: Int, velocity: Int) -> Unit, private val off: (pitch: Int) -> Unit, private val wheel: (number: Int, value: Float) -> Unit,
    private val take: (source: MidiSource, value: Int) -> Boolean, private val clock: (status: Int, value: Int, at: Long) -> Unit,
) {
    private class Connection(val id: Int, val device: MidiDevice, val parser: MidiParser)

    private val open = HashMap<String, Connection>()
    private val found = MutableStateFlow(emptyMap<Int, String>())
    /** Names of what is connected, by a number. */
    val devices: StateFlow<Map<Int, String>> get() = found
    private var next = 0
    private val worker = worker("midi-in").apply { scheduleWithFixedDelay({ runCatching(::look).onFailure { logError("MIDI inputs", it) } }, 0, LookEvery, TimeUnit.SECONDS) }

    private fun look() {
        val here = ports { it.maxTransmitters != 0 }
        (open.keys - here.keys).forEach { n -> open.remove(n)?.let { c -> synchronized(c.parser) { c.parser.reset() }; runCatching { c.device.close() } } }
        (here.keys - open.keys).forEach { n ->
            runCatching {
                val d = MidiSystem.getMidiDevice(here.getValue(n)); val p = MidiParser(on, off, wheel, take, clock)
                d.open()
                d.transmitter.receiver = object : Receiver {
                    override fun send(m: MidiMessage, time: Long) = synchronized(p) { p.feed(m.message, 0, m.length) }
                    override fun close() {}
                }
                open[n] = Connection(next++, d, p)
            }  // busy in another program: tried again next time
        }
        found.value = open.entries.associate { it.value.id to it.key }
    }

    fun close() { worker.shutdownNow(); open.values.forEach { runCatching { it.device.close() } }; open.clear() }
}

/** Finds devices and programs that play MIDI, and plays external MIDI tracks on them, on a thread of its own. */
class MidiOutputs(host: Host) {
    private class Connection(val device: MidiDevice, val receiver: Receiver) { val waiting = ArrayList<ScheduledFuture<*>>() }

    private val worker = worker("midi-out")
    private var here = emptyMap<String, MidiDevice.Info>()
    private val open = HashMap<String, Connection>()

    val devices: StateFlow<List<String>> get() = names
    private val names = MutableStateFlow(emptyList<String>())
    /** Those that are being played. */
    val connected: StateFlow<Set<String>> get() = ready
    private val ready = MutableStateFlow(emptySet<String>())

    // Java's drivers send at once whatever moment they are given, so the waiting is done here.
    private val player = MidiPlayer(object : MidiPort {
        override fun send(device: String, message: ByteArray, at: Long) {
            val c = open[device] ?: return
            val m = when (message.size) { 1 -> ShortMessage(message[0].toInt() and 0xFF); 2 -> short(message, 0); else -> short(message, message[2].toInt()) }
            val wait = at - System.nanoTime()
            if (at == 0L || wait <= 0) give(device, c, m)
            else { c.waiting.removeAll { it.isDone }; c.waiting += worker.schedule({ give(device, c, m) }, wait, TimeUnit.NANOSECONDS) }
        }
        override fun flush(device: String) { open[device]?.waiting?.run { forEach { it.cancel(false) }; clear() } }
    })
    private fun short(b: ByteArray, last: Int) = ShortMessage(b[0].toInt() and 0xFF, b[1].toInt(), last)
    private fun give(name: String, c: Connection, m: ShortMessage) { runCatching { c.receiver.send(m, -1) }.onFailure { close(name) } }

    init { worker.scheduleWithFixedDelay({ runCatching(::look).onFailure { logError("MIDI outputs", it) } }, 0, LookEvery, TimeUnit.SECONDS) }

    private fun look() {
        // Enumerating takes a while, and must not hold up notes that are due.
        if (open.isNotEmpty() && AudioController.clock()?.playing == true) return
        here = ports { it.maxReceivers != 0 }
        (open.keys - here.keys).forEach(::close)
        names.value = here.keys.toList()
        connect()
    }

    /** Opens what the tracks play and closes the rest, so other programs can have it. */
    private fun connect() {
        (open.keys - player.devices).forEach(::close)
        (player.devices - open.keys).forEach { name ->
            val info = here[name] ?: return@forEach
            runCatching { val d = MidiSystem.getMidiDevice(info); d.open(); open[name] = Connection(d, d.receiver); ready.value = open.keys.toSet(); player.connected(name) }
        }
    }

    private fun close(name: String) {
        open.remove(name)?.let { c -> c.waiting.forEach { it.cancel(false) }; runCatching { c.device.close() } }
        ready.value = open.keys.toSet()
    }

    private fun run(f: () -> Unit) { worker.execute { runCatching(f).onFailure { logError("MIDI output", it) } } }
    fun update(project: Project) = run { player.update(project); connect() }
    fun noteOn(track: Long, pitch: Int, velocity: Float) = run { player.noteOn(track, pitch, velocity) }
    fun noteOff(track: Long, pitch: Int) = run { player.noteOff(track, pitch) }
    fun wheel(track: Long, number: Int, value: Float) = run { player.wheel(track, number, value) }
    fun clockTo(names: Set<String>) = run { player.clockTo(names); connect() }
    fun panic() = run { player.panic() }

    private var pumping: ScheduledFuture<*>? = null
    private var idle = 0

    /** Call when playback starts. Follows it until it ends. */
    fun follow() = run {
        pumping?.cancel(false); idle = 0
        pumping = worker.scheduleWithFixedDelay({
            runCatching {
                val clock = AudioController.clock()
                player.pump(clock, System.nanoTime())
                idle = if (clock?.playing == true) 0 else idle + 1
                if (idle >= Patience) pumping?.cancel(false)
            }.onFailure { logError("MIDI output", it) }
        }, 0, Every, TimeUnit.MILLISECONDS)
    }

    private companion object {
        const val Every = 8L
        /** How many times to look for the song starting, or starting again. */
        const val Patience = 250
    }
}
