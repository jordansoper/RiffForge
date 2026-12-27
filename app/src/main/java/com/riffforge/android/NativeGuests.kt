package com.riffforge.platform

/** What only RiffForge-fex has of the engine: see jni/guests_jni.cpp. */
internal object NativeGuests {
    external fun open(path: String, plays: Boolean, offline: Boolean): Long
    external fun put(target: Long, channel: Int, slot: Int, guest: Long)
    external fun own(guest: Long, knob: Int, value: Float)
    external fun late(guest: Long): Int
    external fun latency(guest: Long): Int
    external fun ready(guest: Long): Boolean
    external fun close(guest: Long)

    external fun benchStart(plays: Long, effect: Long): Long
    external fun benchRead(bench: Long): DoubleArray
    external fun benchStop(bench: Long)
}
