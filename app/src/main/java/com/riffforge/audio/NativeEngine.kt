package com.riffforge.audio

import java.nio.ByteBuffer

/** Raw JNI surface. Signatures are checked at load time against cpp/jni/jni_bridge.cpp. */
internal object NativeEngine {
    init {
        com.riffforge.platform.loadEngine()
    }

    // Stream lifecycle: may block for tens of milliseconds, keep off the main thread.
    external fun start(): Boolean
    external fun stop()
    external fun readStats(out: DoubleArray)

    // Queued events: false means the queue was full and the event was dropped.
    external fun noteOn(track: Int, note: Int, velocity: Float, articulation: Int, technique: FloatArray): Boolean
    external fun noteOff(track: Int, note: Int): Boolean
    external fun allNotesOff(): Boolean
    /** See Lane in cpp/core/Arrangement.h: 0 is pitch bend in semitones, 1 the mod wheel, 2 expression and 3 pressure, from 0 to 1. */
    external fun setArp(track: Int, packed: Int)
    external fun reduction(channel: Int, fx: Int): Float
    /** What a tuner, a loudness meter or a pitch correction has found: see FxRack::reading in cpp/core/Fx.h. */
    external fun reading(channel: Int, fx: Int, i: Int): Float
    /** Chooses the channel to look at, or -1 for none. */
    external fun watchSpectrum(channel: Int)
    /** Fills [out] with levels in dB at equal steps, by ear, from 20 Hz to 20 kHz. */
    external fun spectrum(out: FloatArray)
    external fun setWheel(track: Int, wheel: Int, value: Float)
    /** Input is captured from [recordFrom] until [recordTo], in beats, or until playback stops. Round a cycle it runs on. */
    external fun play(position: Double, countIn: Double, record: Boolean, recordFrom: Double, recordTo: Double): Boolean
    /** Captures input from one beat to another while the song plays on. While that is under way, only changes where it ends. */
    external fun record(from: Double, to: Double): Boolean
    /** How fast time goes in the song, for following another device. */
    external fun setRate(rate: Double)
    external fun stopTransport(): Boolean
    external fun seek(position: Double): Boolean

    // Calls that describe a song take a target: 0 for the live engine, or a handle from createOffline.

    /**
     * [times] holds start/end pairs; [info] packs track << 16 | pitch << 8 | articulation; [techniques] holds one
     * Technique.encode record per note. [song] is laid out by Project.encodeSong and refers to [files] by index.
     */
    external fun setArrangement(target: Long, times: DoubleArray, info: IntArray, velocities: FloatArray, techniques: FloatArray, song: DoubleArray, files: Array<String>)

    // Atomic parameters.
    external fun setBpm(target: Long, bpm: Double)
    external fun setTimeSignature(target: Long, numerator: Int, denominator: Int)
    external fun setMetronome(on: Boolean)
    external fun setClick(level: Float, sound: Int, division: Int, accent: Boolean)
    external fun setLoop(on: Boolean, start: Double, end: Double)
    external fun setMasterGain(target: Long, gain: Float)
    external fun setInstrument(target: Long, track: Int, instrument: Int)
    external fun setTrackMix(target: Long, channel: Int, gain: Float, pan: Float, mute: Boolean, solo: Boolean)
    /** Sends below 0 are taken before the fader. */
    external fun setRouting(target: Long, track: Int, bus: Int, sends: FloatArray)
    external fun setFxChain(target: Long, channel: Int, chain: Long)
    external fun setFxParam(target: Long, channel: Int, fx: Int, param: Int, value: Float)
    external fun fxRanges(out: FloatArray)
    /** Every SynthParam in turn. */
    external fun setSynth(target: Long, track: Int, values: FloatArray)
    /** How a piece of a kit plays: from which kit, -1 for its own, and which piece of it. [values] has every DrumParam in turn, or is null for as it comes. */
    external fun setDrum(target: Long, track: Int, note: Int, kit: Int, piece: Int, mute: Boolean, values: FloatArray?)
    external fun synthRanges(out: FloatArray)
    /** One cycle of a wavetable at [position], 0 to 1. */
    external fun wavetable(table: Int, position: Float, out: FloatArray)

    // Slow. Those returning a String give an error message, or null if all went well.

    /** [kind]: 0 amp capture, 1 cabinet impulse. An empty path unloads. */
    external fun loadNeural(target: Long, channel: Int, kind: Int, path: String): String?
    /** Decodes a pack of recordings from a direct buffer. The instrument is synthesised until then. */
    external fun loadInstrument(instrument: Int, pack: ByteBuffer): String?
    /** Gets a WAV file ready for arrangements to use. A long one is read while it plays, unless [notes] play it. */
    external fun loadSample(path: String, notes: Boolean): String?
    /** Lets go of a long file that [renderFlex], [transients] or [pitches] had to have in memory. */
    external fun endStudy()
    external fun dropSample(path: String)
    /** Seconds, then the peak of each hundredth of a second. Null if the file is not loaded. */
    external fun waveform(path: String): FloatArray?

    /** Works out the audio of FlexPlan.encode from a loaded file, and holds it as [name]. Gives "" if [cancelFlex] stopped it. */
    external fun renderFlex(path: String, name: String, plan: DoubleArray): String?
    external fun cancelFlex()
    /** Seconds at which hits begin, and the pitch and level of every hundredth of a second. Null if the file is not loaded. */
    external fun transients(path: String): DoubleArray?
    external fun pitches(path: String): FloatArray?

    external fun setInput(on: Boolean, channels: Int): Boolean
    /** A negative [input] ends it; with [pair] the next one is its right side. */
    external fun setMonitor(track: Int, input: Int, pair: Boolean)
    external fun startRecording(paths: Array<String>, inputs: IntArray): String?
    external fun finishRecording(): String?

    external fun createOffline(): Long
    external fun destroyOffline(handle: Long)
    /** Writes the mix to [path], unless that is empty, and each of [channels] after its fader to a file of its own, giving their [peaks]. */
    external fun renderOffline(handle: Long, path: String, start: Double, seconds: Double, tail: Boolean, bits: Int, channels: IntArray, files: Array<String>, peaks: FloatArray): String?
    external fun offlineProgress(handle: Long): Float
    external fun cancelOffline(handle: Long)

    external fun isPlaying(): Boolean
    external fun position(): Double
    /** Milliseconds by which plug-ins hold back all that the song plays, on top of the device's latency. */
    external fun lateness(): Double
    /** Playing, beat, first beat to play, jumps, laps, and when that beat is heard by System.nanoTime. False while no stream runs. */
    external fun readClock(out: DoubleArray): Boolean
    external fun takePeaks(out: FloatArray)
}
