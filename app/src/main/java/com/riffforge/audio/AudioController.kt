package com.riffforge.audio

import com.riffforge.model.EffectSlot
import com.riffforge.model.Click
import com.riffforge.model.AudioInput
import com.riffforge.model.withFrozen
import com.riffforge.model.sources
import com.riffforge.model.SynthParam
import com.riffforge.model.Articulation
import com.riffforge.model.silenced
import com.riffforge.model.EffectType
import com.riffforge.model.Instrument
import com.riffforge.model.MasterSlot
import com.riffforge.model.material
import com.riffforge.model.mixed
import com.riffforge.model.Project
import com.riffforge.model.Technique
import com.riffforge.model.Track
import com.riffforge.model.FlexPlan
import com.riffforge.model.Heard
import com.riffforge.model.Piece
import com.riffforge.model.pieces
import com.riffforge.model.audioFiles
import com.riffforge.model.sampleFiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReferenceArray

data class StreamStats(
    val sampleRate: Int,
    val framesPerBurst: Int,
    val bufferFrames: Int,
    val xRuns: Int,
    val exclusive: Boolean,
    val lowLatency: Boolean,
    val mmap: Boolean,
    val latencyMs: Double?,
    /** Recent peak share of the callback deadline spent rendering, 0 to 1. */
    val load: Double,
    val input: Boolean,
    val inputLatencyMs: Double?,
    /** How often audio was not there in time, as storage was too slow. */
    val starved: Int = 0,
)

data class ParamRange(val min: Float, val max: Float, val default: Float)

/** Typed facade over [NativeEngine]. Process-scoped, like the engine itself. */
object AudioController {
    private const val ParamsPerEffect = 16
    /** One per mixer channel, and a second for the master, which is stereo. */
    const val MeterCount = MasterSlot + 2

    // One thread at a time keeps start/stop in the order the lifecycle issued them, and the
    // scope outlives any ViewModel so a final stop() is never cancelled.
    @OptIn(ExperimentalCoroutinesApi::class)
    private val streamDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + streamDispatcher)

    private val ranges: List<ParamRange> by lazy {
        val raw = FloatArray(EffectType.entries.size * ParamsPerEffect * 3)
        NativeEngine.fxRanges(raw)
        raw.toList().chunked(3) { ParamRange(it[0], it[1], it[2]) }
    }

    fun range(type: EffectType, param: Int) = ranges[type.ordinal * ParamsPerEffect + param]

    private val synthRanges: List<ParamRange> by lazy {
        val raw = FloatArray(SynthParam.entries.size * 3)
        NativeEngine.synthRanges(raw)
        raw.toList().chunked(3) { ParamRange(it[0], it[1], it[2]) }
    }

    fun range(param: SynthParam) = synthRanges[param.ordinal]
    fun wavetable(table: Int, position: Float, out: FloatArray) = NativeEngine.wavetable(table, position, out)

    fun start() { scope.launch { NativeEngine.start() } }

    fun stop() {
        NativeEngine.stopTransport()
        scope.launch { NativeEngine.stop() }
    }

    /** Other devices to play. Null until [connectMidi]. */
    var midi: MidiOutputs? = null; private set
    fun connectMidi(host: com.riffforge.platform.Host) { if (midi == null) midi = MidiOutputs(host) }
    private fun external(slot: Int) = sent?.tracks?.find { it.slot == slot && it.instrument == Instrument.ExternalMidi }?.id

    /** Null while no stream is open. */
    fun clock(): SongClock? {
        val v = DoubleArray(6)
        return if (!NativeEngine.readClock(v)) null else SongClock(v[0] != 0.0, v[1], v[2], v[3].toInt(), v[4].toInt(), v[5].toLong())
    }

    fun noteOn(slot: Int, pitch: Int, velocity: Float, articulation: Articulation, technique: Technique = Technique()) {
        external(slot)?.let { midi?.noteOn(it, pitch, velocity); return }
        NativeEngine.noteOn(slot, pitch, velocity, articulation.ordinal, technique.encode())
    }

    fun noteOff(slot: Int, pitch: Int) {
        external(slot)?.let { midi?.noteOff(it, pitch); return }
        NativeEngine.noteOff(slot, pitch)
    }
    /** Moves a wheel or pedal, as numbered in model/Curves.kt. It overrides the song's until playback next starts. */
    fun wheel(slot: Int, number: Int, value: Float, bendRange: Int) {
        external(slot)?.let { midi?.wheel(it, number, value); return }
        val which = com.riffforge.model.PlayedWheels.indexOf(number)
        if (which >= 0) NativeEngine.setWheel(slot, which, if (number == com.riffforge.model.BendWheel) value * bendRange else value)
    }
    fun play(from: Double, countIn: Double = 0.0) { NativeEngine.play(from, countIn, false, from, Double.MAX_VALUE); midi?.follow() }
    fun stopTransport() { NativeEngine.stopTransport() }
    fun seek(to: Double) { NativeEngine.seek(to) }
    fun setMetronome(on: Boolean) = NativeEngine.setMetronome(on)
    fun setClick(c: Click) = NativeEngine.setClick(c.level, c.sound.ordinal, c.division, c.accent)

    val isPlaying: Boolean get() = NativeEngine.isPlaying()
    val position: Double get() = NativeEngine.position()
    /** Milliseconds by which plug-ins hold back all that the song plays, on top of the device's latency. */
    val lateness: Double get() = NativeEngine.lateness()
    fun takePeaks(out: FloatArray) = NativeEngine.takePeaks(out)

    /** How far an effect that levels is turning a channel down, in dB. */
    fun reduction(slot: Int, type: EffectType) = NativeEngine.reduction(slot, type.ordinal)
    /** What a plug-in that listens has found, up to four numbers. */
    fun readings(slot: Int, type: EffectType, out: FloatArray) { for (i in out.indices) out[i] = NativeEngine.reading(slot, type.ordinal, i) }
    fun watchSpectrum(slot: Int?) = NativeEngine.watchSpectrum(slot ?: -1)
    fun spectrum(out: FloatArray) = NativeEngine.spectrum(out)

    private val live = EngineLink(0)

    /** The project as last sent, with its stacks worked in. */
    @Volatile private var sent: Project? = null

    /** Sends the engine only what differs from the last version of the project. */
    fun sync(project: Project) {
        val old = sent; val new = project.withFrozen().mixed()
        sent = new
        midi?.update(played(new))
        sendLoop(new)
        live.sendControls(old, new) { slot, effects -> NeuralFile.entries.forEach { want(slot, it, effects.file(it)) } }
        Guests.sync(new)
        val played = new.tracks.flatMapTo(HashSet()) { it.sources }
        if (!requested.containsAll(played)) { requested += played; scope.launch(loader) { loadInstruments(played)?.let { packError.value = it } } }
        // Those of frozen tracks too: they are still drawn.
        val files = project.audioFiles(); val notes = new.sampleFiles()
        if (files != wantedFiles || notes != wantedNotes) { wantedFiles = files; wantedNotes = notes; loadAudio() }
        if (old != null && live.sameArrangement(old, new)) return
        current = new
        send()
    }

    /** Engine channels, and between which beats. */
    @Volatile private var hushed = emptyMap<Int, Pair<Double, Double>>()
    private fun played(p: Project) = (performance?.invoke(p) ?: p).let { q -> hushed.entries.fold(q) { r, (slot, span) -> r.silenced(slot, span.first, span.second) } }

    /** Writes cells that were launched into the song on its way to the engine. */
    @Volatile private var performance: ((Project) -> Project)? = null
    fun perform(f: ((Project) -> Project)?) {
        if (f == null && performance == null) return
        performance = f
        val p = sent ?: return
        // First: the cycle must not turn back before what was launched.
        sendLoop(p)
        send()
        midi?.update(played(p))
    }

    private var loop: Triple<Boolean, Double, Double>? = null
    private fun sendLoop(p: Project) {
        val now = Triple(p.loopOn && performance == null, p.loopStart, p.loopEnd)
        if (now != loop) { loop = now; NativeEngine.setLoop(now.first, now.second, now.third) }
    }

    /** Leaves out what channels have between two beats. It can still be played live: it is being recorded over. */
    fun hush(new: Map<Int, Pair<Double, Double>>) {
        if (new == hushed) return
        hushed = new
        send()
        sent?.let { midi?.update(played(it)) }
    }

    // --- Instruments ---------------------------------------------------------------------

    /** Maps a file of assets/instruments. Set before the first [sync]. */
    lateinit var openPack: (String) -> ByteBuffer
    /** Why an instrument is not playing its recordings. */
    val instrumentError: StateFlow<String?> get() = packError
    private val packError = MutableStateFlow<String?>(null)
    private val requested = HashSet<Instrument>()  // main thread only
    /** Instruments whose recordings are in memory. */
    val ready: StateFlow<Set<Instrument>> get() = loadedInstruments
    private val loadedInstruments = MutableStateFlow(emptySet<Instrument>())

    /** Slow the first time an instrument is used; it then stays in memory. Returns an error message or null. */
    @Synchronized private fun loadInstruments(wanted: Collection<Instrument>): String? {
        for (i in wanted.toSet() - loadedInstruments.value) {
            val pack = i.pack ?: continue
            val error = try { NativeEngine.loadInstrument(i.ordinal, openPack(pack)) } catch (e: IOException) { e.message.orEmpty() }
            if (error != null) return "The ${i.label} recordings could not be loaded. $error"
            loadedInstruments.update { it + i }
        }
        return null
    }

    // --- Audio files ---------------------------------------------------------------------

    /** Where the audio library keeps its files. Set before the first [sync]. */
    lateinit var audioDir: File
    @Volatile private var current: Project? = null
    @Volatile private var wantedFiles = emptySet<String>()
    @Volatile private var wantedNotes = emptySet<String>()
    private val loadedFiles = HashSet<String>()  // these two are touched only on [loader]
    private val loadedNotes = HashSet<String>()

    /** What is in memory: its length in seconds, then the peak of each hundredth of a second. */
    val waveforms: StateFlow<Map<String, FloatArray>> get() = waves
    private val waves = MutableStateFlow(emptyMap<String, FloatArray>())
    val audioErrors: StateFlow<Map<String, String>> get() = fileErrors
    private val fileErrors = MutableStateFlow(emptyMap<String, String>())

    private fun loadAudio() = scope.launch(loader) {
        val wanted = wantedFiles + besides; val notes = wantedNotes
        (loadedFiles - wanted).forEach { NativeEngine.dropSample(File(audioDir, it).path); loadedFiles -= it; loadedNotes -= it }
        var added = false
        (wanted - loadedFiles + (notes - loadedNotes)).forEach { name ->
            val file = File(audioDir, name)
            val error = if (file.exists()) NativeEngine.loadSample(file.path, name in notes) else "$name is missing."
            if (error == null) { loadedFiles += name; if (name in notes) loadedNotes += name; added = true }
            fileErrors.update { if (error == null) it - name else it + (name to error) }
            if (name !in waves.value) NativeEngine.waveform(file.path)?.let { w -> waves.update { it + (name to w) } }
        }
        waves.update { w -> w.filterKeys { it in loadedFiles } }
        // The arrangement skipped what had not loaded when it was sent.
        if (added) scope.launch(Dispatchers.Main) { send(); renderFlex() }
    }

    // --- Flex --------------------------------------------------------------------------------

    @OptIn(ExperimentalCoroutinesApi::class)
    private val flexer = Dispatchers.Default.limitedParallelism(1)
    /** Whether audio is being worked out. Until it is ready, what was heard before is played. */
    val flexing: StateFlow<Boolean> get() = flexes
    private val flexes = MutableStateFlow(false)
    private val rendered = ConcurrentHashMap.newKeySet<String>()
    private val latest = HashMap<Long, String>()  // by piece; main thread only
    @Volatile private var plans = emptyMap<String, FlexPlan>()
    @Volatile private var kept = emptySet<String>()
    /** What an export is using. */
    @Volatile private var pinned = emptySet<String>()
    @Volatile private var rendering: String? = null

    /** Those of cells too, so that they are ready when they are launched. */
    private fun Project.pieces() = tracks.flatMap { t -> t.material.flatMap { it.pieces(tempo) } }
    private fun Project.flexPlans() = pieces().mapNotNull { it.plan }.distinctBy { it.name }
    private fun into(p: Project, piece: Piece) = p.tempo.seconds(piece.start) - p.tempo.seconds(piece.origin)

    /** Sends the arrangement with whatever audio is ready, and sees to the rest. */
    private fun send() {
        val p = current ?: return
        val heard = played(p)
        live.sendArrangement(heard, audioDir) { piece, plan ->
            if (plan.name in rendered) latest[piece.id] = plan.name
            latest[piece.id]?.takeIf { it in rendered }?.let { it to into(p, piece) }
        }
        val pieces = ((if (heard === p) emptyList() else heard.pieces()) + p.pieces()).filter { it.plan != null }
        latest.keys.retainAll(pieces.mapTo(HashSet()) { it.id })
        val old = plans
        plans = pieces.associate { it.plan!!.name to it.plan }
        kept = plans.keys + latest.values
        rendering?.let { if (it !in plans) NativeEngine.cancelFlex() }
        if (old.keys != plans.keys) renderFlex() else if (rendered.any { it !in kept }) renderFlex()
    }

    /** Whether all that was last sent can be heard: recordings are in memory, and audio has been worked out. */
    fun prepared(): Boolean {
        val p = sent ?: return true
        return p.tracks.all { t -> t.sources.all { it.pack == null || it in ready.value } } && (wantedFiles + wantedNotes).all { it in waves.value || it in fileErrors.value } && plans.values.all { it.name in rendered || it.file in fileErrors.value }
    }

    private fun renderFlex() = scope.launch(flexer) {
        val failed = HashSet<String>()
        while (true) {
            // Edits may have come since, and files may still be loading: loading one asks again.
            val next = plans.values.firstOrNull { it.name !in rendered && it.name !in failed && it.file in waves.value } ?: break
            flexes.value = true
            rendering = next.name
            val error = NativeEngine.renderFlex(File(audioDir, next.file).path, next.name, next.encode())
            if (error == null) { rendered += next.name; withContext(Dispatchers.Main) { send() } }
            else if (error != "") { failed += next.name; fileErrors.update { it + (next.file to error) } }
        }
        NativeEngine.endStudy()
        rendering = null
        flexes.value = false
        synchronized(rendered) { rendered.filter { it !in kept && it !in pinned }.forEach { rendered -= it; NativeEngine.dropSample(it) } }
    }

    /** What is known of a file's hits and pitches. Slow the first time. Null if the file has not loaded. */
    suspend fun listen(file: String): Heard? = withContext(flexer) {
        ears[file] ?: File(audioDir, file).path.let { path ->
            val hits = NativeEngine.transients(path); val pitch = NativeEngine.pitches(path)
            NativeEngine.endStudy()
            if (hits == null || pitch == null) null else Heard(hits, pitch).also { it.notes; ears[file] = it }
        }
    }
    /** As [listen], for a file that no project need use yet. */
    suspend fun learn(file: String): Heard? {
        withContext(loader) {
            val path = File(audioDir, file).path
            // Unless something comes to use it, it is dropped the next time files are loaded.
            if (file !in loadedFiles && NativeEngine.loadSample(path, false) == null) {
                loadedFiles += file
                NativeEngine.waveform(path)?.let { w -> waves.update { it + (file to w) } }
            }
        }
        return listen(file)
    }
    private val ears = HashMap<String, Heard>()  // touched only on [flexer]

    // --- Input and recording --------------------------------------------------------------

    private var listening = emptySet<Int>()  // touched only on [streamDispatcher]
    /** Opens so many [channels] of the microphone or interface, playing them through the engine channels in [monitors]. Needs the permission. */
    suspend fun setInput(on: Boolean, monitors: Map<Int, AudioInput>, channels: Int): Boolean = withContext(streamDispatcher) {
        (listening - monitors.keys).forEach { NativeEngine.setMonitor(it, -1, false) }
        monitors.forEach { (slot, i) -> NativeEngine.setMonitor(slot, i.first, i.stereo) }
        listening = monitors.keys.toSet()
        NativeEngine.setInput(on, channels)
    }

    /** Plays from [from], and writes inputs to [files] from [begin] until [end] or until playback stops. Returns an error message, or null once it is running. */
    suspend fun startRecording(files: Map<File, AudioInput>, channels: Int, from: Double, countIn: Double, begin: Double = from, end: Double = Double.MAX_VALUE): String? = withContext(streamDispatcher) {
        if (!NativeEngine.setInput(true, channels)) return@withContext "No audio input is available."
        NativeEngine.startRecording(files.keys.map { it.path }.toTypedArray(), files.values.map { it.first or if (it.stereo) 256 else 0 }.toIntArray()) ?: null.also { NativeEngine.play(from, countIn, true, begin, end); midi?.follow() }
    }

    /**
     * Writes inputs to [files] while the song plays on. [span] says from which beat until which, once everything is ready
     * for it; if the song does not play yet, it starts there after [countIn]. Returns an error message, or null once it is on its way.
     */
    suspend fun recordAlong(files: Map<File, AudioInput>, channels: Int, countIn: Double, span: () -> Pair<Double, Double>): String? = withContext(streamDispatcher) {
        if (!NativeEngine.setInput(true, channels)) return@withContext "No audio input is available."
        val error = NativeEngine.startRecording(files.keys.map { it.path }.toTypedArray(), files.values.map { it.first or if (it.stereo) 256 else 0 }.toIntArray())
        if (error != null) return@withContext error
        val playing = isPlaying; val (from, to) = span()
        if (playing) NativeEngine.record(from, to) else { NativeEngine.play(from, countIn, true, from, to); midi?.follow() }
        null
    }
    /** Changes where that ends, or with a beat before it began takes it back. */
    fun recordUntil(beat: Double) { NativeEngine.record(0.0, beat) }
    /** After its end. The song plays on. */
    suspend fun endRecordAlong(): String? = withContext(streamDispatcher) { NativeEngine.finishRecording() }

    fun setRate(rate: Double) = NativeEngine.setRate(rate)
    /** Files to have in memory besides those of the project. */
    @Volatile private var besides = emptySet<String>()
    @Synchronized fun alsoLoad(file: String) { besides = besides + file; loadAudio() }
    @Synchronized fun letGo(file: String) { besides = besides - file; loadAudio() }
    fun isLoaded(file: String) = file in waves.value

    suspend fun finishRecording(): String? = withContext(streamDispatcher) { NativeEngine.stopTransport(); NativeEngine.finishRecording() }

    // --- Export ------------------------------------------------------------------------------

    /** Renders a project to WAV files with an engine of its own, faster than real time on most devices. */
    class Export {
        private var handle = 0L
        private var cancelled = false

        val progress: Float @Synchronized get() = if (handle == 0L) 0f else NativeEngine.offlineProgress(handle)
        @Synchronized fun cancel() { cancelled = true; if (handle != 0L) NativeEngine.cancelOffline(handle) }

        /**
         * [from] and [to] are beats. Writes the mix to [file], and the engine channels [slots] by themselves to [stems], whose
         * peaks go to [peaks]. Slow. Returns an error message or null.
         */
        fun run(song: Project, file: File?, from: Double, to: Double, tail: Boolean, bits: Int, slots: List<Int> = emptyList(), stems: List<File> = emptyList(), peaks: FloatArray = FloatArray(slots.size)): String? {
            val project = song.withFrozen().mixed().let { p -> p.copy(tracks = p.tracks.map { it.copy(cells = emptyList()) }) }
            val h = NativeEngine.createOffline()
            if (h == 0L) return "There is not enough memory."
            synchronized(this) { handle = h; if (cancelled) NativeEngine.cancelOffline(h) }
            val guests = Guests.Offstage(h)
            try {
                val link = EngineLink(h)
                var error: String? = null
                link.sendControls(null, project) { slot, effects ->
                    NeuralFile.entries.forEach { kind ->
                        effects.file(kind)?.let { name -> NativeEngine.loadNeural(h, slot, kind.ordinal, kind.at(captureDir, name).path)?.let { error = "$name: $it" } }
                    }
                }
                val notes = project.sampleFiles()
                project.audioFiles().forEach { name -> NativeEngine.loadSample(File(audioDir, name).path, name in notes)?.let { error = "$name: $it" } }
                if (error == null) error = loadInstruments(project.tracks.flatMap { it.sources })
                if (error == null) error = guests.start(project)
                if (error != null) return error
                val plans = project.flexPlans()
                synchronized(rendered) { pinned = plans.mapTo(HashSet()) { it.name } }
                plans.forEach { plan ->
                    do {
                        if (synchronized(this) { cancelled }) return "Cancelled."
                        error = NativeEngine.renderFlex(File(audioDir, plan.file).path, plan.name, plan.encode())
                    } while (error == "")  // stopped by an edit meanwhile
                    if (error != null) return "${plan.file}: $error"
                }
                link.sendArrangement(project, audioDir) { p, plan -> plan.name to into(project, p) }
                error = NativeEngine.renderOffline(
                    h, file?.path.orEmpty(), from, project.tempo.seconds(to) - project.tempo.seconds(from), tail, bits,
                    slots.toIntArray(), Array(stems.size) { stems[it].path }, peaks,
                )
                return error ?: guests.trouble()
            } finally {
                synchronized(this) { handle = 0L }
                guests.end()
                pinned = emptySet()
                NativeEngine.destroyOffline(h)
            }
        }
    }

    // --- Neural captures ---------------------------------------------------------------

    /** Shared with NeuralUnit::Kind in cpp/core/Neural.h. */
    enum class NeuralFile { Capture, Impulse, Space }

    /** Where capture file names resolve. Set before the first [sync]. */
    lateinit var captureDir: File
    /** Why a track's file is not playing, by engine channel. */
    val neuralErrors: StateFlow<Map<Pair<Int, NeuralFile>, String>> get() = errors
    private val errors = MutableStateFlow(emptyMap<Pair<Int, NeuralFile>, String>())
    private val wanted = AtomicReferenceArray<String?>((MasterSlot + 1) * NeuralFile.entries.size)
    @OptIn(ExperimentalCoroutinesApi::class)
    private val loader = Dispatchers.Default.limitedParallelism(1)

    private fun want(slot: Int, kind: NeuralFile, name: String?) {
        val i = slot * NeuralFile.entries.size + kind.ordinal
        if (wanted.getAndSet(i, name) == name) return
        scope.launch(loader) {
            if (wanted.get(i) != name) return@launch  // superseded while queued
            val file = name?.let { kind.at(captureDir, it) }
            val error = if (file != null && !file.exists()) "$name is missing. Import it again."
                else NativeEngine.loadNeural(0, slot, kind.ordinal, file?.path.orEmpty())
            if (error != null) NativeEngine.loadNeural(0, slot, kind.ordinal, "")  // not the previous amp by surprise
            errors.update { if (error == null) it - (slot to kind) else it + ((slot to kind) to error) }
        }
    }

    /** Null while no stream is open. */
    suspend fun stats(): StreamStats? = withContext(streamDispatcher) {
        val v = DoubleArray(13)
        NativeEngine.readStats(v)
        if (v[0] == 0.0) null else StreamStats(
            sampleRate = v[0].toInt(),
            framesPerBurst = v[1].toInt(),
            bufferFrames = v[2].toInt(),
            xRuns = v[3].toInt(),
            exclusive = v[4] != 0.0,
            lowLatency = v[5] != 0.0,
            mmap = v[6] != 0.0,
            latencyMs = v[7].takeIf { it >= 0 },
            load = v[8],
            input = v[9] != 0.0,
            inputLatencyMs = v[10].takeIf { it >= 0 },
            starved = v[11].toInt(),
        )
    }
}

/** Rooms have a folder of their own, as cabinets are WAV files too. */
fun AudioController.NeuralFile.at(captures: File, name: String) = File(if (this == AudioController.NeuralFile.Space) File(captures, "rooms") else captures, name)

/** The file of a kind that a chain plays. */
fun List<EffectSlot>.file(kind: AudioController.NeuralFile): String? = firstNotNullOfOrNull { e ->
    when (kind) { AudioController.NeuralFile.Capture -> e.capture; AudioController.NeuralFile.Impulse -> e.cabinet; AudioController.NeuralFile.Space -> e.room }
}
