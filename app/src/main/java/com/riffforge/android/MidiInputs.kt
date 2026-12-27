package com.riffforge.audio

import com.riffforge.model.MidiSource
import com.riffforge.platform.Host
import android.media.midi.MidiDevice
import android.media.midi.MidiDeviceInfo
import android.media.midi.MidiManager
import android.media.midi.MidiReceiver
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** Listens to every connected MIDI keyboard. The callbacks run on MIDI threads. */
class MidiInputs(
    host: Host, private val on: (pitch: Int, velocity: Int) -> Unit, private val off: (pitch: Int) -> Unit, private val wheel: (number: Int, value: Float) -> Unit,
    private val take: (source: MidiSource, value: Int) -> Boolean, private val clock: (status: Int, value: Int, at: Long) -> Unit,
) {
    private class Connection(val device: MidiDevice, val parsers: List<MidiParser>)

    private val manager = host.context.getSystemService(MidiManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val open = HashMap<Int, Connection>()
    private val found = MutableStateFlow(emptyMap<Int, String>())
    /** Names of what is connected, by device id. */
    val devices: StateFlow<Map<Int, String>> get() = found

    private val callback = object : MidiManager.DeviceCallback() {
        override fun onDeviceAdded(info: MidiDeviceInfo) = connect(info)
        override fun onDeviceRemoved(info: MidiDeviceInfo) {
            open.remove(info.id)?.let { c -> c.parsers.forEach { synchronized(it) { it.reset() } }; runCatching { c.device.close() } }
            found.update { it - info.id }
        }
    }

    init {
        @Suppress("DEPRECATION")  // the replacement needs Android 13
        manager?.registerDeviceCallback(callback, main)
        @Suppress("DEPRECATION")
        manager?.devices?.forEach(::connect)
    }

    private fun connect(info: MidiDeviceInfo) {
        // "Output" is from the device's point of view: what it sends.
        if (info.outputPortCount == 0 || info.id in open) return
        manager?.openDevice(info, { device ->
            if (device == null) return@openDevice
            if (info.id in open) { device.close(); return@openDevice }
            val parsers = List(info.outputPortCount) { port ->
                MidiParser(on, off, wheel, take, clock).also { p ->
                    device.openOutputPort(port)?.connect(object : MidiReceiver() {
                        override fun onSend(msg: ByteArray, offset: Int, count: Int, timestamp: Long) = synchronized(p) { p.feed(msg, offset, count, if (timestamp > 0) timestamp else System.nanoTime()) }
                    })
                }
            }
            open[info.id] = Connection(device, parsers)
            found.update { it + (info.id to (info.properties.getString(MidiDeviceInfo.PROPERTY_NAME) ?: "MIDI device")) }
        }, main)
    }

    fun close() {
        manager?.unregisterDeviceCallback(callback)
        open.values.forEach { runCatching { it.device.close() } }
        open.clear()
    }
}
