package com.riffforge.audio

import com.riffforge.platform.Host
import android.media.midi.MidiDevice
import android.media.midi.MidiDeviceInfo
import android.media.midi.MidiInputPort
import android.media.midi.MidiManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import com.riffforge.model.Project
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.IOException

/** Finds devices and apps that play MIDI, and plays external MIDI tracks on them, on a thread of its own. */
class MidiOutputs(host: Host) {
    private class Target(val info: MidiDeviceInfo, val port: Int)
    private class Connection(val target: Target, val device: MidiDevice, val port: MidiInputPort)

    private val manager = host.context.getSystemService(MidiManager::class.java)
    private val thread = HandlerThread("midi-out", Process.THREAD_PRIORITY_URGENT_AUDIO).apply { start() }
    private val handler = Handler(thread.looper)
    private val infos = ArrayList<MidiDeviceInfo>()
    private var targets = emptyMap<String, Target>()
    private val open = HashMap<String, Connection>()
    private val opening = HashSet<String>()

    /** Names of what can be played, some of them ports of one device. */
    val devices: StateFlow<List<String>> get() = names
    private val names = MutableStateFlow(emptyList<String>())
    /** Those that are being played. */
    val connected: StateFlow<Set<String>> get() = ready
    private val ready = MutableStateFlow(emptySet<String>())

    private val player = MidiPlayer(object : MidiPort {
        override fun send(device: String, message: ByteArray, at: Long) = attempt(device) { it.send(message, 0, message.size, at) }
        override fun flush(device: String) = attempt(device) { it.flush() }
    })

    private fun attempt(device: String, f: (MidiInputPort) -> Unit) {
        val c = open[device] ?: return
        try { f(c.port) } catch (_: IOException) { close(device) }  // unplugged a moment ago
    }

    init {
        handler.post {
            @Suppress("DEPRECATION")  // the replacement needs Android 13
            manager?.registerDeviceCallback(object : MidiManager.DeviceCallback() {
                override fun onDeviceAdded(info: MidiDeviceInfo) { if (infos.none { it.id == info.id }) { infos += info; list() } }
                override fun onDeviceRemoved(info: MidiDeviceInfo) { infos.removeAll { it.id == info.id }; list() }
            }, handler)
            @Suppress("DEPRECATION")
            manager?.devices?.forEach { d -> if (infos.none { it.id == d.id }) infos += d }
            list()
        }
    }

    private fun list() {
        val found = LinkedHashMap<String, Target>()
        infos.sortedBy { it.id }.forEach { info ->
            val device = info.properties.getString(MidiDeviceInfo.PROPERTY_NAME) ?: "MIDI device"
            // "Input" is from the device's point of view: what it is sent.
            val ports = info.ports.filter { it.type == MidiDeviceInfo.PortInfo.TYPE_INPUT }
            ports.forEach { p ->
                val name = if (ports.size == 1) device else "$device: ${p.name.ifBlank { "Port ${p.portNumber + 1}" }}"
                found[generateSequence(1) { it + 1 }.map { if (it == 1) name else "$name ($it)" }.first { it !in found }] = Target(info, p.portNumber)
            }
        }
        targets = found
        open.keys.filter { n -> found[n].let { it?.info?.id != open[n]!!.target.info.id || it.port != open[n]!!.target.port } }.forEach(::close)
        names.value = found.keys.toList()
        connect()
    }

    /** Opens what the tracks play and closes the rest, so other apps can have it. */
    private fun connect() {
        val wanted = player.devices
        (open.keys - wanted).forEach(::close)
        (wanted - open.keys - opening).forEach { name ->
            val target = targets[name] ?: return@forEach
            opening += name
            manager?.openDevice(target.info, { device ->
                opening -= name
                val port = device?.openInputPort(target.port)
                if (port == null || name !in player.devices || targets[name] !== target) {
                    runCatching { port?.close(); device?.close() }
                    if (targets[name] !== target) connect()
                    return@openDevice
                }
                open[name] = Connection(target, device, port)
                ready.value = open.keys.toSet()
                player.connected(name)
            }, handler)
        }
    }

    private fun close(name: String) {
        open.remove(name)?.let { runCatching { it.port.close() }; runCatching { it.device.close() } }
        ready.value = open.keys.toSet()
    }

    fun update(project: Project) { handler.post { player.update(project); connect() } }
    fun noteOn(track: Long, pitch: Int, velocity: Float) { handler.post { player.noteOn(track, pitch, velocity) } }
    fun noteOff(track: Long, pitch: Int) { handler.post { player.noteOff(track, pitch) } }
    fun wheel(track: Long, number: Int, value: Float) { handler.post { player.wheel(track, number, value) } }
    fun clockTo(names: Set<String>) { handler.post { player.clockTo(names); connect() } }
    fun panic() { handler.post { player.panic() } }

    private var idle = 0
    private val pump = object : Runnable {
        override fun run() {
            val clock = AudioController.clock()
            player.pump(clock, System.nanoTime())
            idle = if (clock?.playing == true) 0 else idle + 1
            if (idle < Patience) handler.postDelayed(this, Every)
        }
    }

    /** Call when playback starts. Follows it until it ends. */
    fun follow() { handler.removeCallbacks(pump); handler.post { idle = 0 }; handler.post(pump) }

    private companion object {
        const val Every = 8L
        /** How many times to look for the song starting, or starting again. */
        const val Patience = 250
    }
}
