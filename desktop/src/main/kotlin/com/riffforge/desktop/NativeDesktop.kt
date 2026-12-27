package com.riffforge.platform

import com.riffforge.audio.NativeEngine

/** What only the desktop's engine has. See cpp/desktop_bridge.cpp. */
internal object NativeDesktop {
    init { NativeEngine.isPlaying() }  // it loads the library, which has these too

    external fun devices(input: Boolean): Array<String>
    /** How many inputs the chosen device has. */
    external fun inputs(): Int
    /** Devices by name, or "" for what the system uses. [frames] is the size of a buffer, 0 for the usual. */
    external fun choose(output: String, input: String, frames: Int)
    /** The audio system in use. */
    external fun system(): String

    /** Gives a handle, or 0 if it is not a sound file. [shape] gets the channels and the rate. */
    external fun openSound(path: String, shape: IntArray): Long
    external fun readSound(handle: Long, out: FloatArray): Int
    external fun closeSound(handle: Long)

    // Plug-ins from other makers, each in a program of its own: see audio/Guests.kt.
    external fun guestOpen(name: String, plays: Boolean, offline: Boolean): Long
    external fun guestPut(target: Long, channel: Int, slot: Int, guest: Long)
    external fun guestOwn(guest: Long, knob: Int, value: Float)
    external fun guestLate(guest: Long): Int
    external fun guestClose(guest: Long)
}
