package com.riffforge.ui

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.riffforge.audio.AudioController
import com.riffforge.audio.AudioController.NeuralFile
import com.riffforge.audio.Guests
import com.riffforge.audio.Inputs
import com.riffforge.audio.MidiInputs
import com.riffforge.audio.StreamStats
import com.riffforge.model.*
import com.riffforge.platform.FileRef
import com.riffforge.platform.Host
import com.riffforge.platform.logError
import com.riffforge.share.Desk
import com.riffforge.share.Nearby
import com.riffforge.share.ProjectEnding
import com.riffforge.share.Copies
import com.riffforge.share.ProjectFile
import com.riffforge.share.isProjectId
import com.riffforge.share.Peer
import com.riffforge.share.ShareException
import com.riffforge.share.Shelves
import com.riffforge.storage.AudioLibrary
import com.riffforge.storage.CaptureInfo
import com.riffforge.storage.FoundPlugin
import com.riffforge.storage.BeatLibrary
import com.riffforge.storage.CaptureLibrary
import com.riffforge.storage.ChordLibrary
import com.riffforge.storage.ChordShelf
import com.riffforge.storage.SavedProgression
import com.riffforge.storage.ProjectEntry
import com.riffforge.storage.ProjectStore
import com.riffforge.storage.SavedChain
import com.riffforge.storage.SettingsFile
import com.riffforge.storage.Version
import com.riffforge.storage.SavedSettings
import com.riffforge.storage.SavedSound
import com.riffforge.storage.SavedTuning
import com.riffforge.storage.SoundShelf
import com.riffforge.storage.SoundShelfFile
import com.riffforge.storage.LoopShelf
import com.riffforge.storage.LoopShelfFile
import com.riffforge.storage.portable
import com.riffforge.storage.SavedPatch
import com.riffforge.storage.FeelLibrary
import com.riffforge.storage.SynthLibrary
import com.riffforge.storage.TuningLibrary
import com.riffforge.storage.readUpTo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class Pane(val label: String) { Roll("Editor"), Chords("Chords"), Tab("Tab"), Play("Play"), Mixer("Mixer"), Plugins("Plug-ins") }
/** [string] counts from the lowest; [beat] is song time. */
data class TabCursor(val string: Int, val beat: Double)
enum class Tool { Draw, Select, Erase }
enum class Snap(val label: String, val beats: Double) {
    Quarter("1/4", 1.0), Eighth("1/8", 0.5), EighthT("1/8 T", 1.0 / 3), Sixteenth("1/16", 0.25),
    SixteenthT("1/16 T", 1.0 / 6), ThirtySecond("1/32", 0.125), Off("Off", 0.0)
}

/**
 * What the engine is doing right now, sampled once per display frame. Read it inside draw
 * lambdas so that playback redraws without recomposing.
 */
class LiveState : Playhead {
    override var beat by mutableDoubleStateOf(0.0); private set
    override var playing by mutableStateOf(false); private set
    var meterTick by mutableIntStateOf(0); private set
    /** How often playback has gone back to the start of the cycle. */
    var laps = 0; private set
    val levels = FloatArray(AudioController.MeterCount)
    private val raw = FloatArray(AudioController.MeterCount)
    /** The plug-in whose meter is on the screen, as slot and type, and what it shows. */
    var watched: Pair<Int, EffectType>? = null
    var reduction by mutableFloatStateOf(0f); private set
    /** What the watched plug-in has found: see FxRack::reading in cpp/core/Fx.h. */
    var readings by mutableStateOf(listOf(0f, 0f, 0f, 0f)); private set
    private val found = FloatArray(4)
    /** The channel whose spectrum is on the screen. */
    var looking: Int? = null
        set(slot) { if (field != slot) { field = slot; AudioController.watchSpectrum(slot); spectrum.fill(-120f) } }
    val spectrum = FloatArray(120) { -120f }
    private val fresh = FloatArray(120)
    /** Adds up what is being looked at, while there is one. */
    var heard: SpectrumMean? = null
    var spectrumTick by mutableIntStateOf(0); private set

    fun poll() {
        playing = AudioController.isPlaying
        val now = AudioController.position
        if (playing && now < beat - 0.01) laps++
        beat = now
        AudioController.takePeaks(raw)
        var moved = false
        for (i in raw.indices) {
            val v = max(raw[i], levels[i] * 0.9f).let { if (it < 1e-4f) 0f else it }
            if (v != levels[i]) { levels[i] = v; moved = true }
        }
        if (moved) meterTick++
        reduction = watched?.let { (slot, type) -> max(AudioController.reduction(slot, type), reduction * 0.85f).let { if (it < 0.05f) 0f else it } } ?: 0f
        watched?.takeIf { it.second.listens }?.let { (slot, type) -> AudioController.readings(slot, type, found); readings = found.toList() }
        if (looking != null) {
            AudioController.spectrum(fresh)
            heard?.add(fresh)
            // Up at once, down slowly, so that the eye can follow.
            for (i in fresh.indices) spectrum[i] = max(fresh[i], spectrum[i] - 0.9f)
            spectrumTick++
        }
    }
}

class DawViewModel(private val host: Host) : ViewModel() {
    private val store = ProjectStore(host.files)
    val captures = CaptureLibrary(File(host.files, "captures"))
    val audio = AudioLibrary(File(host.files, "audio"))
    val live = LiveState()

    private var projectId = store.current ?: store.newId()
    var project by mutableStateOf(withFiles(store.load(projectId) ?: Project())); private set
    /** Without its file a frozen track has to be worked out again. */
    private fun withFiles(p: Project) = p.unfreeze(p.tracks.filter { t -> t.frozen?.let { !File(audio.dir, it.file).isFile } == true }.map { it.id })
    var projects by mutableStateOf(emptyList<ProjectEntry>()); private set
    /** Something to tell the user once. */
    var message by mutableStateOf<String?>(null)
    var trackId by mutableStateOf(project.tracks.firstOrNull()?.id); private set
    var regionId by mutableStateOf(project.tracks.firstOrNull()?.regions?.firstOrNull()?.id); private set
    var notes by mutableStateOf(emptySet<Long>())
    var effect by mutableStateOf<EffectType?>(null)
    /** On the plug-ins page, the arpeggiator rather than [effect]. */
    var arpOpen by mutableStateOf(false)
    /** Whether the plug-ins page shows a synthesizer's or sampler's own settings, if the track has them. */
    var patchOpen by mutableStateOf(true)
    /** What was just deleted, while it is offered back. */
    class Deleted(val name: String)
    var deleted by mutableStateOf<Deleted?>(null)
    private fun delete(name: String, f: (Project) -> Project) { val before = project; edit { f(it) }; if (project !== before) deleted = Deleted(name) }

    var pane by mutableStateOf(Pane.Roll)
    /** Folded, there is room for the tracks or for [pane]. */
    var tracksShown by mutableStateOf(true)
    fun openPlugins() { pane = Pane.Plugins; tracksShown = false }
    var tool by mutableStateOf(Tool.Draw)
    var snap by mutableStateOf(Snap.Sixteenth)
    /** What new notes get. The selection, if any, has its own. */
    var articulation by mutableStateOf(Articulation.Open)
    var expression by mutableStateOf(Expression())
    val newExpression get() = if (track?.instrument?.isStringed == true) expression.written else Expression()
    private val favouritesFile = SettingsFile(File(host.files, "techniques.json"), FavouriteSkills.serializer(), FavouriteSkills())
    /** The techniques with a button of their own, in every project. */
    var favourites by mutableStateOf(favouritesFile.load()); private set
    fun toggleFavourite(s: Skill) { favourites = favourites.toggled(s); if (!favouritesFile.save(favourites)) message = "This could not be saved." }
    var metronome by mutableStateOf(true); private set
    var countIn by mutableStateOf(true)
    private val clickFile = SettingsFile(File(host.files, "click.json"), Click.serializer(), Click())
    /** How the metronome sounds, in every project. */
    var click by mutableStateOf(clickFile.load()); private set
    /** Shared by the piano roll and tab, so switching between them keeps your place. */
    var editorView: TimeViewport? = null
    /** Where the next typed fret goes. */
    var tabCursor by mutableStateOf(TabCursor(0, 0.0))
    var powerChord by mutableStateOf(false)
    /** An instrument with strings is played on keys instead of a fretboard. */
    var playKeys by mutableStateOf(false)
    private var recordingNow by mutableStateOf(false)
    var recording: Boolean get() = recordingNow; private set(on) { recordingNow = on; clickNow() }
    /** True between asking for an audio take and it starting or being saved. */
    var busy by mutableStateOf(false); private set
    /** The audio track whose input is heard, if any. */
    var monitored by mutableStateOf(emptySet<Long>()); private set
    /** Shows each track's automation over its lane, and the mixer channels too. */
    var automating by mutableStateOf(false)
    /** Shows the chord track. */
    var showChords by mutableStateOf(project.chords.isNotEmpty())
    val automationTargets = mutableStateMapOf<Long, Pair<EffectType?, Int>>()
    /** The rows of the arrangement. With automation showing, buses and the master have rows too. */
    /** The line of the track list that is being dragged, and which line it would stand above. */
    var drop by mutableStateOf<Pair<Long, Int>?>(null)
    val lines: List<Line> by derivedStateOf {
        project.lines() + if (automating) (project.freeBuses + project.master).map { Line(null, it) } else emptyList()
    }
    var stats by mutableStateOf<StreamStats?>(null); private set
    var clipboard by mutableStateOf(emptyList<Note>()); private set

    private val undo = ArrayDeque<Project>()
    private val redo = ArrayDeque<Project>()
    var canUndo by mutableStateOf(false); private set
    var canRedo by mutableStateOf(false); private set
    private var lastKey: String? = null
    private var lastEditAt = 0L
    private var saveJob: Job? = null
    /** What MIDI controllers move, and other MIDI settings. */
    val learn = MidiLearn(this, viewModelScope, MidiSetupFile(File(host.files, "midi.json")))
    val clockIn = ClockIn(this, viewModelScope)
    fun setMidi(f: (MidiSetup) -> MidiSetup) { learn.change(f); applyMidi() }
    private fun applyMidi() { AudioController.midi?.clockTo(learn.setup.clockTo); clockIn.enable(learn.setup.followClock) }
    private var synced = false

    val track get() = project.track(trackId)
    val region get() = project.regionOf(regionId)
    /** The selected note the technique buttons describe. */
    val shownNote get() = if (notes.isEmpty()) null else region?.notes?.firstOrNull { it.id in notes }

    init {
        AudioController.connectMidi(host)
        learn.refresh(); applyMidi()
        AudioController.captureDir = captures.dir
        AudioController.audioDir = audio.dir
        AudioController.openPack = host::pack
        Guests.begin(host.files); Guests.onKeep = ::keepGuest; Guests.onTrouble = { message = it }
        viewModelScope.launch { AudioController.instrumentError.collect { if (it != null) message = it } }
        store.current = projectId
        if (store.restored > 0) message = if (store.restored == 1) "A project that version 0.6 could not open is back in Projects." else "${store.restored} projects that version 0.6 could not open are back in Projects."
        AudioController.setClick(click); AudioController.setMetronome(metronome && !click.onlyRecording)
        // Starter captures must be on disk before a project can refer to them.
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                // Files of tracks that have been unfrozen since stayed, in case that was undone.
                store.unused(audio.frozen() - project.audioFiles()).forEach { File(audio.dir, it).delete() }
                runCatching { captures.installStarters(host) }.onFailure { logError("Could not install starter captures", it) }
            }
            synced = true
            AudioController.sync(project)
        }
        viewModelScope.launch {
            while (true) {
                stats = AudioController.stats()
                stats?.latencyMs?.let { latencyMs = it }
                stats?.let { Guests.runAt(it.sampleRate) }
                delay(1000)
            }
        }
    }

    // --- Editing ---------------------------------------------------------------------

    /** Applies an undoable change. Rapid edits sharing a [key], like a fader drag, undo as one step. */
    fun edit(key: String? = null, f: (Project) -> Project) {
        val old = project
        val edited = f(old)
        if (edited == old) return
        val fresh = edited.refreshed(old)
        val new = fresh.thawed(old)
        if (new !== fresh) fresh.tracks.filter { it.frozen != null && new.track(it.id)?.frozen == null }.let { l -> message = "${if (l.size == 1) l[0].name else "${l.size} tracks"} changed, so ${if (l.size == 1) "it is" else "they are"} no longer frozen." }
        if (old.regionOf(regionId)?.generated == true && new.regionOf(regionId)?.generated == false) message = "This is now a MIDI region. Undo brings the ${if (region?.session != null) "session player" else if (region?.motion != null) "chords" else "pattern"} back."
        val now = System.currentTimeMillis()
        if (key == null || key != lastKey || now - lastEditAt > 1500) {
            undo.addLast(old)
            if (undo.size > 100) undo.removeFirst()
        }
        redo.clear()
        lastKey = key; lastEditAt = now
        apply(new)
    }

    fun undo() { undo.removeLastOrNull()?.let { redo.addLast(project); lastKey = null; apply(it) } }
    fun redo() { redo.removeLastOrNull()?.let { undo.addLast(project); lastKey = null; apply(it) } }

    private fun apply(wanted: Project) {
        val old = project
        // Undo may bring back a player from before the recording it follows had been listened to.
        val new = wanted.withHeard(known).let { if (it === wanted) it else it.refreshed(wanted).thawed(wanted) }
        project = new
        deleted = null
        if (new.midi !== old.midi) learn.refresh()
        unlatch { new.track(it.id)?.arping?.latch != true }
        if (synced) AudioController.sync(ridden())
        refollow(old)
        canUndo = undo.isNotEmpty(); canRedo = redo.isNotEmpty()
        if (new.track(trackId) == null) trackId = new.tracks.firstOrNull()?.id
        if (new.regionOf(regionId) == null) regionId = null
        picked?.let { p -> val left = p.filterTo(HashSet()) { new.regionOf(it) != null }; if (left.size < p.size) picked = left }
        val alive = region?.notes?.map { it.id }?.toSet().orEmpty()
        if (!alive.containsAll(notes)) notes = notes intersect alive
        fun listens(id: Long) = new.track(id)?.let { it.instrument == Instrument.Audio && it.frozen == null } == true
        if (!monitored.all(::listens)) monitored = monitored.filterTo(HashSet(), ::listens)
        if (!armed.all(::listens)) armed = armed.filterTo(HashSet(), ::listens)
        refreshInput()
        saveSoon()
        hearRiffs()
    }
    private fun saveSoon() { saveJob?.cancel(); val id = projectId; val p = project; saveJob = viewModelScope.launch(Dispatchers.IO) { delay(800); store.save(id, p) } }

    fun saveNow() {
        Guests.catchUp()
        val p = project
        saveJob?.cancel()
        store.save(projectId, p)
    }

    // --- Projects -----------------------------------------------------------------------

    fun listProjects() { saveNow(); viewModelScope.launch { projects = withContext(Dispatchers.IO) { store.list() }; copyOut() } }
    val currentProjectId get() = projectId

    private fun show(id: String, p: Project) {
        val old = project
        projectId = id
        store.current = id
        undo.clear(); redo.clear(); lastKey = null
        canUndo = false; canRedo = false
        notes = emptySet(); effect = null; clipboard = emptyList()
        forgetPlayed()
        automationTargets.clear(); rides.clear(); riding.clear(); wheels.clear(); moved.clear()
        showChords = p.chords.isNotEmpty()
        hushed(); drums = BeatDesk()
        cellClipboard = null; regionClipboard = emptyList(); regionDialog = null; noteDialog = null; picked = null
        endTry()
        armed = emptySet(); monitor(null)
        project = withFiles(p); learn.refresh(); desk = newDesk(); ghostOf = null
        trackId = p.tracks.firstOrNull()?.id
        regionId = p.tracks.firstOrNull()?.regions?.firstOrNull()?.id
        editorView?.scroll = 0.0
        tabCursor = TabCursor(0, 0.0)
        if (synced) AudioController.sync(project)
        AudioController.seek(0.0)
        hearRiffs()
    }

    fun openProject(id: String) {
        if (id == projectId || busy) return
        stop(); saveNow()
        val p = store.load(id)
        if (p == null) message = "This project could not be opened." else show(id, p)
        listProjects()
    }

    /** Shows the sound browser for the selected track. */
    var browsing by mutableStateOf(false)
    /** Shows the New Track dialog. An empty project has nothing else to offer, so it opens there. */
    var addingTrack by mutableStateOf(project.tracks.isEmpty())
    /** The stack that the New Track dialog puts its tracks in, if any. */
    var addingInto by mutableStateOf<Long?>(null)

    fun newProject(p: Project = Project()) {
        if (busy) return
        stop(); saveNow()
        show(store.newId(), p)
        addingTrack = p.tracks.isEmpty()
        saveNow(); listProjects()
    }

    fun newDemo() = newProject(demoProject())
    /** One that is not open keeps its place in the list, which goes by when each was last changed. */
    fun renameProject(name: String, id: String = projectId) {
        if (id == projectId) edit { it.copy(name = name) }
        else {
            val modified = store.modified(id); val p = store.load(id)
            if (p == null || !store.save(id, p.copy(name = name), modified)) message = "This project could not be renamed."
        }
        listProjects()
    }
    fun duplicateProject() = newProject(project.copy(name = "${project.name} copy"))

    /** Also deletes recordings and imported audio that nothing else uses. */
    fun deleteProject(id: String) {
        if (busy) return
        if (id == projectId) stop()
        saveJob?.cancel()
        viewModelScope.launch {
            val next = withContext(Dispatchers.IO) {
                val unused = store.delete(id); copies?.forget(id); unused.forEach { File(audio.dir, it).delete() }
                store.list()
            }
            if (id == projectId) {
                val other = next.firstNotNullOfOrNull { e -> store.load(e.id)?.let { e.id to it } }
                if (other != null) show(other.first, other.second) else { show(store.newId(), Project()); saveNow() }
            }
            projects = withContext(Dispatchers.IO) { store.list() }
        }
    }

    // --- Versions ------------------------------------------------------------------------------

    /** Versions of the project that is open, newest first. */
    var versions by mutableStateOf(emptyList<Version>()); private set
    fun listVersions() { val id = projectId; viewModelScope.launch { versions = withContext(Dispatchers.IO) { store.versions(id) } } }
    fun saveVersion(name: String) {
        saveNow(); val id = projectId; val p = project
        viewModelScope.launch { if (!withContext(Dispatchers.IO) { store.saveVersion(id, p, name) }) message = "The version could not be saved."; listVersions() }
    }
    fun deleteVersion(v: Version) { val id = projectId; viewModelScope.launch { withContext(Dispatchers.IO) { store.deleteVersion(id, v.at) }; listVersions() } }
    /** Makes the project what it was. What it is now becomes a version itself. */
    fun goBackTo(v: Version) {
        if (busy) return
        stop()
        if (busy) { message = "The recording is being saved. Try again in a moment."; return }
        val old = store.version(projectId, v.at) ?: run { message = "This version could not be read."; return }
        saveNow()
        if (!store.saveVersion(projectId, project, "Before going back")) { message = "What there is now could not be kept, so nothing was changed."; return }
        show(projectId, old.copy(name = project.name)); saveNow()
        message = "The project is as it was. What you had is in Versions."
    }
    fun openVersion(v: Version, name: String) { val p = store.version(projectId, v.at); if (p == null) message = "This version could not be read." else newProject(p.copy(name = name)) }

    // --- Templates, and projects as files --------------------------------------------------

    var templates by mutableStateOf(emptyList<ProjectEntry>()); private set
    fun listTemplates() { viewModelScope.launch { templates = withContext(Dispatchers.IO) { store.templates() } } }
    fun saveTemplate(name: String, regions: Boolean) {
        val p = project.asTemplate(name, regions)
        viewModelScope.launch { message = if (withContext(Dispatchers.IO) { store.saveTemplate(p.unfrozen()) }) "“$name” is now a template." else "The template could not be saved."; listTemplates() }
    }
    fun newFromTemplate(id: String) { val p = store.template(id); if (p == null) message = "This template could not be read." else newProject(p) }
    fun deleteTemplate(id: String) {
        viewModelScope.launch { withContext(Dispatchers.IO) { store.deleteTemplate(id).forEach { File(audio.dir, it).delete() } }; listTemplates() }
    }

    /** What is being done with a project file. */
    var filing by mutableStateOf<String?>(null); private set
    private val shelves = Shelves(audio, captures)
    val projectFileName get() = project.name.fileName() + ProjectEnding

    fun saveProjectFile(ref: FileRef) {
        if (filing != null) return
        saveNow()
        val p = project; val id = projectId; val modified = store.modified(id)
        filing = "Saving “${p.name}”"
        viewModelScope.launch {
            message = withContext(Dispatchers.IO) {
                try { ProjectFile.write(host.write(ref), id, p, modified, host.version, shelves); "“${p.name}” is saved as a file." } catch (e: Exception) {
                    logError("A project file could not be written", e); runCatching { host.delete(ref) }
                    "The file could not be saved. ${e.message.orEmpty()}".trim()
                }
            }
            filing = null
        }
    }

    /** Adds a project from a file, beside any that is here already, and opens it. */
    fun openProjectFile(ref: FileRef) {
        if (filing != null || busy) return
        filing = "Opening the project"
        viewModelScope.launch {
            var id: String? = null
            withContext(Dispatchers.IO) {
                try {
                    val u = ProjectFile.read(host.read(ref), host.version, shelves)
                    val at = u.id.takeIf { isProjectId(it) && store.modified(it) == 0L } ?: store.newId()
                    if (!store.save(at, u.project, u.modified)) throw IOException("There may be no space left.")
                    id = at
                } catch (e: Exception) { logError("A project file could not be read", e); message = (e as? ShareException)?.message ?: "The file could not be opened. ${e.message.orEmpty()}".trim() }
            }
            filing = null
            id?.let { openProject(it) }
        }
    }

    // --- Sharing with other devices ------------------------------------------------------

    private val shareDesk = object : Desk {
        override val free get() = !recording && !performing && !busy && export == null
        override fun find(id: String): Pair<Project, Long>? = runBlocking(Dispatchers.Main) {
            if (id == projectId) { saveNow(); project to store.modified(id) } else if (store.modified(id) == 0L) null else withContext(Dispatchers.IO) { store.load(id) }?.let { it to store.modified(id) }
        }
        override fun place(id: String?, p: Project, modified: Long): String = runBlocking(Dispatchers.Main) {
            val at = id ?: store.newId(); val open = at == projectId
            if (open) { if (!free) throw ShareException("The project is in use here. Stop recording and send it again."); stop(); saveJob?.cancel() }
            val gone = withContext(Dispatchers.IO) {
                val old = if (store.modified(at) == 0L) emptySet() else store.load(at)?.audioFiles().orEmpty()
                // Whatever comes from elsewhere, what was here is still to be had.
                if (store.modified(at) != 0L) store.load(at)?.takeIf { it != p && it.tracks.isNotEmpty() }?.let { store.saveVersion(at, it, "Before it came from another device") }
                if (!store.save(at, p, modified)) throw ShareException("The project could not be saved here.")
                store.unused(old)
            }
            if (open) { saveJob?.cancel(); show(at, p) }
            withContext(Dispatchers.IO) { gone.forEach { File(audio.dir, it).delete() }; projects = store.list() }
            at
        }
    }

    // --- Copies outside the app ----------------------------------------------------------

    /** Null where uninstalling the app leaves its projects alone. */
    private val copies = host.outside?.let { Copies(File(host.files, "copies.json"), it, shelves, host.version) }
    val copiesIn get() = copies?.where
    /** How the copies are: being made, all there, or what is wrong. */
    var copying by mutableStateOf(false); private set
    var copyTrouble by mutableStateOf<String?>(null); private set
    /** Goes on after the screen is closed, for as long as Android lets it. */
    private val copier = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var copyAgain = false

    /** Copies every project that has changed since it last was. Those with no tracks have nothing to lose. */
    fun copyOut() {
        val copies = copies ?: return
        if (copying) { copyAgain = true; return }
        copying = true
        copier.launch {
            do {
                copyAgain = false
                copyTrouble = withContext(Dispatchers.IO) {
                    var trouble: String? = null
                    store.list().forEach { e ->
                        try { copies.keep(e.id, store.modified(e.id)) { store.peek(e.id)?.takeIf { it.tracks.isNotEmpty() } } }
                        catch (x: Exception) { logError("A project could not be copied", x); trouble = "“${e.name}” could not be copied to ${copies.where}. ${(x as? ShareException)?.message.orEmpty()}".trim() }
                    }
                    trouble
                }
            } while (copyAgain)
            copying = false
        }
    }

    /** Brings back the projects in a folder, unless they are here and as new. What a newer one replaces becomes a version. */
    fun restoreFrom(tree: FileRef) {
        if (filing != null || busy) return
        filing = "Restoring projects"
        viewModelScope.launch {
            saveNow()
            message = withContext(Dispatchers.IO) {
                try {
                    val found = host.projectsIn(tree).map { ref -> ref to runCatching { ProjectFile.about(host.read(ref)) }.getOrNull() }
                    var back = 0; var bad = found.count { it.second == null }
                    // A folder may have several copies of a project, from before and after the app was installed again.
                    val newest = found.filter { it.second != null }.groupBy { it.second!!.first }.values.map { l -> l.sortedByDescending { it.second!!.second } }
                    for (l in newest) {
                        val (id, at) = l[0].second!!
                        if (isProjectId(id) && store.modified(id) >= at) continue
                        try { val u = ProjectFile.read(host.read(l[0].first), host.version, shelves); shareDesk.place(id.takeIf(::isProjectId), u.project, u.modified); back++ }
                        catch (e: Exception) { logError("A project could not be restored", e); bad++ }
                    }
                    listOfNotNull(
                        if (found.isEmpty()) "There are no project files in this folder." else if (back == 0 && bad == 0) "The projects in this folder are here already." else null,
                        if (back > 0) "$back project${if (back == 1) " is" else "s are"} back in Projects." else null,
                        if (bad > 0) "$bad file${if (bad == 1) "" else "s"} could not be read." else null,
                    ).joinToString(" ")
                } catch (e: Exception) { logError("A folder could not be read", e); "The folder could not be read." }
            }
            filing = null
            listProjects()
        }
    }

    val nearby = Nearby(java.util.UUID.randomUUID().toString(), host.deviceName, host.system, host.version, shelves, shareDesk)
    private var multicast: AutoCloseable? = null
    /** Whether the user has turned sharing on. It then is on whenever the app is open. */
    var shares by mutableStateOf(host.settings.flag("nearby", false)); private set
    /** Shows the devices to send this project to. */
    var sharing by mutableStateOf(false)

    fun share(on: Boolean) { shares = on; host.settings.put("nearby", on); if (on) meet() else part() }
    /** Becomes visible to other devices, if the user wants that. */
    fun meet() {
        if (!shares || !host.mayUseNetwork || multicast != null) return
        multicast = host.hearEveryone()
        viewModelScope.launch(Dispatchers.IO) { runCatching { nearby.open() }.onFailure { logError("Sharing could not start", it) } }
    }
    fun part() { multicast?.close(); multicast = null; thread(isDaemon = true) { nearby.close() } }

    fun sendTo(peer: Peer?, address: String = "") {
        saveNow()
        val modified = store.modified(projectId)
        if (peer != null) nearby.send(peer, projectId, project, modified) else nearby.send(address, projectId, project, modified)
    }

    fun importMidiFile(ref: FileRef) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = host.read(ref).use { it.readUpTo(MaxMidiBytes + 1) }
                    if (bytes.size > MaxMidiBytes) throw IOException("The file is too large.")
                    importMidi(bytes, host.name(ref)?.substringBeforeLast('.')?.take(60) ?: "Imported MIDI")
                }
            }
            result.onSuccess { r ->
                newProject(r.project)
                message = if (r.skippedTracks > 0) "Imported ${r.project.tracks.size} tracks. ${r.skippedTracks} more did not fit." else "Imported ${r.project.tracks.size} tracks as a new project."
            }.onFailure { message = it.message ?: "The MIDI file could not be imported." }
        }
    }

    // --- Selection ----------------------------------------------------------------------

    fun selectTrack(id: Long) {
        if (id == trackId) return
        trackId = id
        effect = null
        notes = emptySet()
        regionId = track?.regions?.let { rs -> (rs.find { live.beat >= it.start && live.beat < it.end } ?: rs.firstOrNull())?.id }
    }

    fun selectRegion(id: Long?) {
        cellAt = 0.0
        project.tracks.find { t -> t.material.any { it.id == id } }?.let { selectTrack(it.id) }
        if (regionId != id) notes = emptySet()
        regionId = id
    }

    // --- Tracks and regions ----------------------------------------------------------------

    /** [chords] writes a chord track along the first region, for players that need one. */
    fun addTracks(
        count: Int, i: Instrument, name: String?, effects: List<EffectSlot>, tuning: Tuning, output: Int?,
        kind: RegionKind = RegionKind.Midi, chords: Pair<Progression, Int>? = null, midiOut: MidiOut = MidiOut(), into: Long? = null,
    ) {
        val before = project.tracks.size; val old = project.tracks.map { it.id }.toSet()
        edit { p ->
            val with = (1..count).fold(p) { q, _ -> q.addTrack(i, name, effects, tuning.name, output) }.let { q -> if (chords == null) q else q.writeProgression(chords.first, chords.second, 0, 8) }
            with.tracks.drop(before).fold(with) { q, t ->
                val set = q.updateTrack(t.id) { it.copy(regionKind = kind, midiOut = midiOut, customTuning = tuning.takeIf { i.isStringed && it !in t.tunings }) }
                if (kind == RegionKind.Midi) set else set.addRegion(t.id, 0, kind)
            }.let { q -> if (q.stack(into) == null) q else q.tracks.drop(before).fold(q.updateStack(into!!) { it.copy(open = true) }) { r, t -> r.moveToStack(t.id, into) } }
        }
        if (chords != null) showChords = true
        project.tracks.firstOrNull { it.id !in old }?.let { selectTrack(it.id); regionId = it.regions.firstOrNull()?.id }
        if (kind != RegionKind.Midi) pane = Pane.Roll else if (effects.isNotEmpty() || i.isPatched || i == Instrument.ExternalMidi || i == Instrument.Plugin) pane = Pane.Plugins
        if (i == Instrument.Plugin && Guests.here) pluginList = true
    }

    // --- The player's own sounds, chains and settings, and favourites -----------------------------------

    private val keptFile = SoundShelfFile(File(host.files, "sounds.json"))
    var kept by mutableStateOf(keptFile.load()); private set
    private fun keepAll(s: SoundShelf) { kept = s; if (!keptFile.save(s)) message = "This could not be saved." }

    /** [key] is the name of a sound, after [SoundShelf.Own] if it is the player's. */
    fun toggleFavourite(key: String) = keepAll(kept.copy(favourites = if (key in kept.favourites) kept.favourites - key else kept.favourites + key))
    /** Saves an instrument with its plug-ins. Like the others here, it replaces one of the same name. */
    fun saveSound(name: String, t: Track) = keepAll(kept.copy(sounds = (kept.sounds.filterNot { it.name.equals(name, true) } + SavedSound(name, t.instrument, t.effects.map { it.portable() }, t.synth)).sortedBy { it.name.lowercase() }))
    fun forgetSound(s: SavedSound) = keepAll(kept.copy(sounds = kept.sounds - s, favourites = kept.favourites - (SoundShelf.Own + s.name)))
    fun saveChain(name: String, t: Track) = keepAll(kept.copy(chains = (kept.chains.filterNot { it.name.equals(name, true) } + SavedChain(name, t.effects.map { it.portable() })).sortedBy { it.name.lowercase() }))
    fun forgetChain(c: SavedChain) = keepAll(kept.copy(chains = kept.chains - c))
    fun saveSettings(name: String, slot: EffectSlot) = keepAll(kept.copy(settings = (kept.settings.filterNot { it.slot.sameKind(slot) && it.name.equals(name, true) } + SavedSettings(name, slot.portable().copy(bypassed = false))).sortedBy { it.name.lowercase() }))
    fun forgetSettings(s: SavedSettings) = keepAll(kept.copy(settings = kept.settings - s))

    // --- Loops ------------------------------------------------------------------------------------

    private val loopFile = LoopShelfFile(File(host.files, "loops.json"))
    var loopShelf by mutableStateOf(loopFile.load()); private set
    private fun keepLoops(s: LoopShelf) { loopShelf = s; if (!loopFile.save(s)) message = "Your loops could not be saved." }
    fun markLoop(key: String) = keepLoops(loopShelf.copy(favourites = if (key in loopShelf.favourites) loopShelf.favourites - key else loopShelf.favourites + key))
    /** Replaces one of the same name. */
    fun saveLoop(l: SongLoop) { keepLoops(loopShelf.copy(loops = (loopShelf.loops.filterNot { it.name.equals(l.name, true) } + l).sortedBy { it.name.lowercase() })); message = "${l.name} is in the loop library, under My loops." }
    fun forgetLoop(l: SongLoop) { if (tried == l) endTry(); keepLoops(loopShelf.copy(loops = loopShelf.loops - l, favourites = loopShelf.favourites - (LoopShelf.Own + l.name))) }

    /** Open, and where a loop would go. */
    var loops by mutableStateOf<LoopDesk?>(null)
    fun closeLoops() { endTry(); loops = null }

    /** The loop that is being tried out. */
    var tried by mutableStateOf<SongLoop?>(null); private set
    private var triedAlone = false
    /** Where it begins, and where the playhead was. */
    private var triedAt = 0.0
    private var triedFrom = 0.0
    private var tryJob: Job? = null
    /** Plays a loop over and over: with the song if that is playing, and else by itself. The same one again, or null, ends it. */
    fun tryLoop(l: SongLoop?) {
        if (l == null || l == tried) { endTry(); return }
        if (recording || performing || cellTake != null || jam != null) { message = "Stop the song to hear loops."; return }
        if (tried == null) { triedAlone = !live.playing; triedFrom = max(0.0, live.beat); triedAt = project.bars.down(triedFrom) }
        if (!triedAlone && project.tracks.size >= MaxTracks) { message = "Stop the song to hear loops: all its tracks are in use."; return }
        hushed(); demo?.cancel(); tryJob?.cancel()
        tried = l
        if (triedAlone) AudioController.stopTransport()
        AudioController.sync(ridden())
        if (triedAlone) tryJob = viewModelScope.launch {
            withTimeoutOrNull(8000) { while (!AudioController.prepared()) delay(20) }
            AudioController.play(triedAt)
        }
    }
    fun endTry() {
        if (tried == null) return
        tryJob?.cancel(); tried = null
        if (triedAlone) { AudioController.stopTransport(); AudioController.seek(triedFrom) }
        triedAlone = false
        if (synced) AudioController.sync(ridden())
    }
    /** The bar that a loop goes into. */
    private val loopBar get() = project.bars.down(if (triedAlone) triedFrom else max(0.0, live.beat))

    fun putLoop(l: SongLoop, times: Int, on: Long?) {
        val at = loopBar; val was = project.key
        endTry()
        if (on == null && project.tracks.size >= MaxTracks) { message = "There is no room for another track."; return }
        edit { it.addLoop(l, at, times, on) }
        val t = (if (on == null) project.tracks.last() else project.track(on)) ?: return
        selectTrack(t.id)
        t.regions.filter { abs(it.start - at) < 1e-6 }.maxByOrNull { it.id }?.let { selectRegion(it.id) }
        keyFromLoop(was)
    }
    fun loopToCell(l: SongLoop, track: Long, scene: Long) { val was = project.key; endTry(); edit { it.loopToCell(l, track, scene) }; openCell(track, scene); keyFromLoop(was) }
    private fun keyFromLoop(was: SongKey?) { val k = project.key; if (was == null && k != null) { desk.key = k.root; desk.scale = k.scale; message = "The song is in ${k.name} now. Loops follow its key." } }
    fun saveLoopOf(id: Long, name: String, style: String, follow: Boolean) { project.loopOf(id, name, style, follow)?.let(::saveLoop) }
    /** How long a file of the audio library is. */
    fun measure(file: String, use: (Double) -> Unit) { viewModelScope.launch { use(secondsOf(file)) } }

    // --- Tunings -------------------------------------------------------------------------------

    private val tuningLibrary = TuningLibrary(File(host.files, "tunings.json"))
    /** Made by the player, for any project. */
    var tunings by mutableStateOf(tuningLibrary.load()); private set
    fun saveTuning(bass: Boolean, t: Tuning) = keepTunings(tunings.filterNot { it.bass == bass && it.tuning.name.equals(t.name, true) } + SavedTuning(bass, t))
    fun forgetTuning(bass: Boolean, t: Tuning) = keepTunings(tunings - SavedTuning(bass, t))
    private fun keepTunings(all: List<SavedTuning>) { tunings = all; if (!tuningLibrary.save(all)) message = "Your tunings could not be saved." }

    private val synthLibrary = SynthLibrary(File(host.files, "synths.json"))
    /** Synthesizer patches made by the player, for any project. */
    var patches by mutableStateOf(synthLibrary.load()); private set
    fun savePatch(name: String, t: Track) = keepPatches((patches.filterNot { it.name.equals(name, true) } + SavedPatch(name, t.synth)).sortedBy { it.name.lowercase() })
    fun forgetPatch(p: SavedPatch) = keepPatches(patches - p)
    private fun keepPatches(all: List<SavedPatch>) { patches = all; if (!synthLibrary.save(all)) message = "Your patches could not be saved." }
    fun usePatch(t: Track, values: Map<SynthParam, Float>) { edit { it.setSynth(t.id, values) }; demonstrate() }

    // --- Chords ------------------------------------------------------------------------------------

    /** What is being put together on the chords page. */
    var desk by mutableStateOf(newDesk()); private set
    private fun newDesk() = ChordDesk().apply { project.key?.let { key = it.root; scale = it.scale } }
    fun setKey(k: SongKey?) { edit { it.withKey(k) }; if (k != null) { desk.key = k.root; desk.scale = k.scale } }
    private val chordLibrary = ChordLibrary(File(host.files, "chords.json"))
    /** Chords, patterns and progressions made by the player, for any project. */
    var shelf by mutableStateOf(chordLibrary.load()); private set
    private fun keepShelf(all: ChordShelf) { shelf = all; if (!chordLibrary.save(all)) message = "Your chords could not be saved." }
    fun saveShape(s: ChordShape) = keepShelf(shelf.copy(shapes = (shelf.shapes.filterNot { it.name.equals(s.name, true) } + s).sortedBy { it.name.lowercase() }))
    fun forgetShape(s: ChordShape) = keepShelf(shelf.copy(shapes = shelf.shapes - s))
    fun savePattern(p: ChordPattern) = keepShelf(shelf.copy(patterns = (shelf.patterns.filterNot { it.name.equals(p.name, true) } + p).sortedBy { it.name.lowercase() }))
    fun forgetPattern(p: ChordPattern) = keepShelf(shelf.copy(patterns = shelf.patterns.filterNot { it.name == p.name }))
    fun saveProgression(p: SavedProgression) = keepShelf(shelf.copy(progressions = (shelf.progressions.filterNot { it.name.equals(p.name, true) } + p).sortedBy { it.name.lowercase() }))
    fun forgetProgression(p: SavedProgression) = keepShelf(shelf.copy(progressions = shelf.progressions - p))

    private var hearJob: Job? = null
    /** In nanoseconds. Tests have their own. */
    internal var clock: () -> Long = System::nanoTime
    /** Whether [hear] is playing. */
    var hearing by mutableStateOf(false); private set
    /** What [hear] has down, and how many times: a channel and its keys. */
    private var hearSlot = -1
    private val hearDown = HashMap<Int, Int>()
    /** When beat 0 of what is heard was, and how many milliseconds a beat lasted. */
    private var hearFrom = 0L
    private var hearBeat = 500.0

    /**
     * Plays notes, given from beat 0, on a track at the tempo of the song. Whatever was being heard this way stops.
     * With [loop] they start again every so many beats. With [carryOn] they take over from what is heard now, at the same place.
     */
    fun hear(t: Track, played: List<Note>, loop: Double = 0.0, carryOn: Boolean = false) {
        val now = clock()
        var at = if (carryOn && hearing) (now - hearFrom) / 1e6 / hearBeat else 0.0
        if (loop > 0) at %= loop
        hearJob?.cancel()
        if (played.isNotEmpty() && !carryOn && resting(t)) { hushed(); return }
        if (at <= 0 || hearSlot != t.slot || played.isEmpty()) hushed()
        if (played.isEmpty()) return
        val beat = 60000.0 / project.tempo.bpm(max(0.0, live.beat))
        hearing = true; hearSlot = t.slot; hearBeat = beat; hearFrom = now - (at * beat * 1e6).toLong()
        fun strike(n: Note) { AudioController.noteOn(t.slot, n.pitch, n.velocity, n.articulation, n.liveTechnique()) }
        // Notes that would be sounding by now: those that are down already are left alone.
        val held = played.filter { it.start < at && it.end > at }.groupBy { it.pitch }
        (hearDown.keys - held.keys).forEach { AudioController.noteOff(t.slot, it) }
        held.forEach { (pitch, l) -> if (pitch !in hearDown) strike(l.last()) }
        hearDown.clear(); held.forEach { (pitch, l) -> hearDown[pitch] = l.size }

        val turns = (played.map { Triple(it.end, false, it) } + played.map { Triple(it.start, true, it) }).sortedWith(compareBy({ it.first }, { it.second }))
        val from = hearFrom
        hearJob = viewModelScope.launch {
            var round = 0
            do {
                for ((moment, on, n) in turns) {
                    if (round == 0 && moment < at) continue
                    val left = ((round * loop + moment) * beat - (clock() - from) / 1e6).toLong()
                    if (left > 0) delay(left)
                    if (on) { hearDown[n.pitch] = (hearDown[n.pitch] ?: 0) + 1; strike(n) }
                    else hearDown[n.pitch]?.let { k -> if (k > 1) hearDown[n.pitch] = k - 1 else { hearDown -= n.pitch; AudioController.noteOff(t.slot, n.pitch) } }
                }
                round++
                if (loop > 0) delay(1)
            } while (loop > 0)
            hushed()
        }
    }
    fun hushed() {
        hearJob?.cancel(); hearJob = null; hearing = false
        hearDown.keys.forEach { AudioController.noteOff(hearSlot, it) }; hearDown.clear()
    }

    /** Puts what is on the chords page into the song. */
    fun putChords(steps: List<ChordStep>, bar: Int, times: Int, on: Collection<Long>, motion: Motion) {
        if (steps.isEmpty()) return
        val from = project.bars.barStart(bar)
        edit { it.putChords(steps, bar, times, on, motion) }
        showChords = true
        project.tracks.firstOrNull { it.id in on }?.let { t -> t.regions.find { it.motion != null && abs(it.start - from) < 1e-6 }?.let { selectRegion(it.id) } }
    }

    // --- Beats and fills ---------------------------------------------------------------------------

    /** What is chosen on the beats page. */
    var drums by mutableStateOf(BeatDesk()); private set
    private val beatLibrary = BeatLibrary(File(host.files, "beats.json"))
    /** Beats and fills made by the player, for any project. */
    var kitBag by mutableStateOf(beatLibrary.load()); private set
    private fun keepBag(all: List<DrumLoop>) { kitBag = all; if (!beatLibrary.save(all)) message = "Your beats could not be saved." }
    fun saveGroove(g: DrumLoop) = keepBag((kitBag.filterNot { it.name.equals(g.name, true) && it.fill == g.fill } + g).sortedBy { it.name.lowercase() })
    fun forgetGroove(g: DrumLoop) = keepBag(kitBag - g)

    fun putDrums(on: Collection<Long>, part: DrumRun, bar: Int) {
        val n = project.barsIn(part.meter, bar, part.bars)
        val from = project.bars.barStart(bar)
        edit { it.putDrums(on, part.copy(bars = n), bar) }
        if (n < part.bars) message = "Stopped after $n bars, where the time signature changes."
        project.tracks.firstOrNull { it.id in on }?.regions?.find { abs(it.start - from) < 1e-6 }?.let { selectRegion(it.id) }
    }
    fun putFill(on: Collection<Long>, fill: DrumLoop, bar: Int) = edit { it.putFill(on, fill, bar) }

    /** Sounds one note, on the selected track unless told otherwise. */
    fun preview(pitch: Int, on: Track? = track) { on?.takeIf { it.instrument.hasNotes }?.let { audition(it, listOf(Note(0, 0.0, 1.0, pitch))) } }

    /** Puts a sound on the selected track and plays a little of it. */
    fun useSound(s: Sound) {
        val t = track ?: return
        edit { it.useSound(t.id, s) }
        effect = null
        demonstrate()
    }

    /** Whether the drum pads show what they play and how, rather than filling the pane. */
    var padEditing by mutableStateOf(false)
    /** Which pad that is about. */
    var pad by mutableIntStateOf(0)
    var padClip by mutableStateOf<DrumSound?>(null)
    fun openPads(t: Track, index: Int = 0) { selectTrack(t.id); pad = index; padEditing = true; pane = Pane.Play; tracksShown = false }

    private var demo: Job? = null
    private suspend fun loaded(t: Track) = withTimeoutOrNull(8000) { AudioController.ready.first { ready -> t.sources.all { it.pack == null || it in ready } } } != null
    /** Lets a drum be heard after a change to it, once its recording is in memory. */
    fun hearDrum(trackId: Long, note: Int) {
        demo?.cancel()
        demo = viewModelScope.launch {
            val t = project.track(trackId) ?: return@launch
            if (loaded(t)) { AudioController.noteOn(t.slot, note, 0.85f, Articulation.Open); AudioController.noteOff(t.slot, note) }
        }
    }
    /** Plays a few notes on the selected track once its recordings are in memory, unless the song is running. */
    private fun demonstrate() {
        demo?.cancel()
        val t = track ?: return
        if (live.playing) return
        demo = viewModelScope.launch {
            if (!loaded(t)) return@launch
            coroutineScope {
                t.instrument.demonstration().forEach { n ->
                    launch {
                        delay((n.start * 1000).toLong())
                        AudioController.noteOn(t.slot, n.pitch, n.velocity, n.articulation)
                        try { delay((n.length * 1000).toLong()) } finally { AudioController.noteOff(t.slot, n.pitch) }
                    }
                }
            }
        }
    }

    fun addStack(ids: Set<Long>, kind: StackKind, name: String? = null) = edit { it.addStack(ids, kind, name) ?: it }
    /** Only a view of the project, so not something to undo. */
    fun toggleStack(s: Stack) = apply(project.updateStack(s.id) { it.copy(open = !it.open) })
    fun convertStack(s: Stack, kind: StackKind) {
        if (project.convertStack(s.id, kind) == null) message = "All $MaxBuses buses are in use, so there is none for a summing stack."
        else edit { it.convertStack(s.id, kind) ?: it }
    }
    /** For a folder. The fader of a summing stack is its bus's. */
    fun setStackGain(s: Stack, g: Float) = project.sum(s).let { b ->
        if (b != null) setControl(b, null to VolumeParam, g, "gain${b.id}") else if (!learn.on) edit("gain${s.id}") { p -> p.updateStack(s.id) { it.copy(gain = g) } }
    }

    /** Moves a plug-in to another channel, or copies it there. */
    fun putEffect(from: Track, type: EffectType, to: Track, move: Boolean) {
        val before = project
        edit { it.putEffect(from.id, type, to.id, move) }
        if (project !== before && message == null) message = "${from.labelOf(type)} is ${if (move) "now" else "also"} on ${to.name}."
    }

    fun setGroupGain(g: ChannelGroup, to: Float) { if (!learn.on) edit("group${g.id}") { p -> p.updateGroup(g.id) { it.copy(gain = to) } } }
    /** Buttons that a controller can press as well. While learning, a touch only says which. */
    fun press(t: MidiTarget) {
        if (learn.choose(t)) return
        val p = project; val track = p.track(t.id)
        when (t.does) {
            MidiDoes.Mute -> track?.let { x -> edit { it.setMuted(x.id, !x.muted) } }
            MidiDoes.Solo -> track?.let { x -> edit { it.setSoloed(x.id, !x.soloed) } }
            MidiDoes.Arm -> track?.let { arm(it.id) }
            MidiDoes.StackMute -> p.stack(t.id)?.let { s -> val sum = p.sum(s); edit { q -> if (sum != null) q.setMuted(sum.id, !sum.muted) else q.updateStack(s.id) { it.copy(muted = !it.muted) } } }
            MidiDoes.StackSolo -> edit { q -> q.updateStack(t.id) { it.copy(soloed = !it.soloed) } }
            MidiDoes.GroupMute -> edit { q -> q.updateGroup(t.id) { it.copy(muted = !it.muted) } }
            MidiDoes.GroupSolo -> edit { q -> q.updateGroup(t.id) { it.copy(soloed = !it.soloed) } }
            MidiDoes.Cell -> track?.let { x -> x.cell(t.number.toLong()).let { c -> if (cellTake?.at(x.id, t.number.toLong()) == true) endCellTake() else if (c != null) tapCell(x.id, c) else stopCells(x.id) } }
            MidiDoes.Scene -> launchScene(t.number.toLong())
            MidiDoes.StopTrack -> stopCells(t.id)
            MidiDoes.StopCells -> stopAllCells()
            MidiDoes.Play -> togglePlay()
            MidiDoes.Stop -> stop()
            MidiDoes.Record -> toggleRecord()
            MidiDoes.ToStart -> toStart()
            MidiDoes.Cycle -> edit { it.copy(loopOn = !it.loopOn) }
            MidiDoes.Click -> toggleMetronome()
            MidiDoes.Perform -> togglePerforming()
            MidiDoes.Keep -> keepPlayed()
            MidiDoes.Control, MidiDoes.StackGain, MidiDoes.GroupGain -> {}
        }
    }

    fun duplicateTrack(id: Long) = edit { it.duplicateTrack(id) }
    fun deleteTrack(id: Long) { project.track(id)?.let { t -> delete(t.name) { it.deleteTrack(id) } } }

    // --- Regions ----------------------------------------------------------------------------

    private fun Region.cutBy(at: Double) = at > start + MinNoteLength && at < end - MinNoteLength
    val canSplit get() = cell == null && chosenRegions.any { it.second.cutBy(live.beat) }
    /** Every chosen region that the playhead is in, on the snap grid unless that would miss one or there is audio. */
    fun splitRegion() {
        if (cell != null) return
        val now = live.beat; val cut = chosenRegions.map { it.second }.filter { it.cutBy(now) }
        if (cut.isEmpty()) { message = "Move the playhead into a selected region to split it."; return }
        val at = snap(now, if (cut.any { it.isAudio }) 0.0 else snap.beats).takeIf { on -> cut.all { it.cutBy(on) } } ?: now
        keepingPicked { edit { cut.fold(it) { p, r -> p.splitRegion(r.id, at) } } }
    }
    /** Regions made meanwhile are selected too, while several are. */
    private fun keepingPicked(f: () -> Unit) {
        val old = project.tracks.flatMap { t -> t.regions.map { it.id } }.toSet(); f()
        picked?.let { p -> pickThese(p + project.tracks.flatMap { t -> t.regions.map { it.id } }.filter { it !in old }) }
    }

    /** The scissors of the track list: from now on touching a region cuts it there. */
    var scissors by mutableStateOf(false); private set
    fun toggleScissors() {
        if (scissors) { stopCutting(); return }
        tracksShown = true; automating = false; picked = null
        if (gridShown) showGrid(false)
        scissors = true
    }
    fun stopCutting() { scissors = false; cutEqually = false }
    /** Whether they cut a region into equal parts, as they do with Alt held. */
    var cutEqually by mutableStateOf(false)
    /** Where a cut near [beat] goes: on the [grid], or exactly there in a region too short for it. Null if it would miss. */
    fun aim(r: Region, beat: Double, grid: Double): Double? = snap(beat, grid).takeIf { r.cutBy(it) } ?: beat.takeIf { r.length <= grid + MinNoteLength && r.cutBy(it) }
    /** Cuts a region on a beat, or into equal parts of which the first ends there. */
    fun cutAt(id: Long, at: Double, equal: Boolean) {
        val r = project.regionOf(id) ?: return
        if (equal && r.cuts(at - r.start).isEmpty()) { message = "That would be more than $MaxPieces pieces."; return }
        edit { if (equal) it.divideRegion(id, at - r.start) else it.splitRegion(id, at) }
        selectRegion(id)
    }

    private val merging get() = chosenRegions.groupBy({ it.first.id }, { it.second }).filterValues { it.size > 1 }
    val canMerge get() = cell == null && merging.isNotEmpty()
    /** Makes one region of those chosen on each track. Audio that does not carry straight on is mixed into a new recording; the old ones stay in the library. */
    fun mergeRegions() {
        if (export != null || cell != null) return
        // One alone takes in the next.
        if (chosen.size == 1 && project.joinable(chosen[0]) != null) { joinRegion(); return }
        Guests.catchUp(); val p = project; val groups = merging
        if (groups.isEmpty()) { message = "Select two or more regions on the same track to merge them."; return }
        var skipped = 0
        val done = ArrayList<(Project) -> Project>(); val merged = ArrayList<Region>(); val render = ArrayList<Pair<Long, List<Region>>>()
        for ((t, all) in groups) {
            if (!all[0].isAudio) { done += { it.mergeNotes(all.map { r -> r.id }) }; merged += all; continue }
            // A recording cannot be partly muted, so what is muted among the rest stays as it is.
            val heard = if (all.all { it.muted }) all else all.filter { !it.muted }
            skipped += all.size - heard.size
            if (heard.size < 2) continue
            merged += heard
            if (p.mergeCuts(heard.map { it.id }) != null) done += { q -> q.mergeCuts(heard.map { it.id }) ?: q } else render += t to heard
        }
        fun finish() {
            // The project may have been edited while the audio was mixed.
            if (merged.any { project.regionOf(it.id) != p.regionOf(it.id) }) { message = "The regions were changed meanwhile, so they were not merged."; return }
            if (done.isNotEmpty()) edit { now -> done.fold(now) { q, f -> f(q) } }
            if (picked != null) pickThese(picked!!.filter { project.regionOf(it) != null }.toSet()) else if (project.regionOf(regionId) == null) selectRegion(merged.firstOrNull()?.id)
            if (skipped > 0) message = if (skipped == 1) "A muted recording was left as it is." else "$skipped muted recordings were left as they are."
        }
        if (render.isEmpty()) { finish(); return }
        stop()
        val job = AudioController.Export()
        export = job
        viewModelScope.launch {
            var error: String? = null
            for ((id, regions) in render) {
                val t = p.track(id)!!; val ids = regions.map { it.id }; val span = p.spanOf(ids)!!; val part = File(audio.dir, "merge.part")
                val file = withContext(Dispatchers.Default) {
                    try {
                        error = job.run(p.toBounce(id, ids, false), null, span.start, span.endInclusive, false, 32, listOf(t.slot), listOf(part), FloatArray(1))
                        if (error != null) null else audio.newFile("${regions[0].name ?: t.name} merged").takeIf { part.renameTo(it) }?.name.also { if (it == null) error = "The file could not be saved." }
                    } finally { part.delete() }
                } ?: break
                done += { it.mergedAudio(ids, file) }
            }
            export = null
            if (error != null) message = error else finish()
        }
    }
    fun joinRegion() { regionId?.let { id -> edit { it.joinRegion(id) } } }
    // --- Whole regions, one or several ---------------------------------------------------------------------

    /** While several regions are being selected, those that are. Null otherwise. */
    var picked by mutableStateOf<Set<Long>?>(null); private set
    /** What the region menu works on: everything that is selected. */
    val chosen: List<Long> get() = picked?.takeIf { it.isNotEmpty() }?.let { p -> project.placed(p).map { it.second.id } } ?: listOfNotNull(regionId)
    val chosenRegions get() = project.placed(chosen)
    fun startPicking() { scissors = false; picked = setOfNotNull(regionId.takeIf { cell == null }) }
    fun stopPicking() { picked = null }
    /** The pointer of the track list: from now on touches select regions, where otherwise they move and open them. */
    fun togglePointer() {
        if (picked != null) { stopPicking(); return }
        tracksShown = true; automating = false; scissors = false
        if (gridShown) showGrid(false)
        selectRegion(null)
        picked = emptySet()
    }
    fun pickThese(ids: Set<Long>) { picked = ids; if (regionId !in ids) selectRegion(ids.lastOrNull()) }
    /** Selects a region along with the others, or [off] if it already is. */
    fun pick(id: Long, off: Boolean = true) {
        val now = picked ?: return
        picked = if (id !in now) now + id else if (off) now - id else now
        selectRegion(if (id in picked!!) id else picked!!.lastOrNull())
    }
    fun pickTrack() { val t = track ?: return; picked = picked.orEmpty() + t.regions.map { it.id } }
    fun pickAll() { picked = project.tracks.flatMap { t -> t.regions.map { it.id } }.toSet() }
    private val chosenName get() = if (chosen.size == 1) "a region of ${project.placed(chosen)[0].first.name}" else "${chosen.size} regions"

    /** The dialog that is open about what is [chosen]. */
    var regionDialog by mutableStateOf<RegionDialog?>(null)
    private fun each(key: String? = null, f: (Project, Long) -> Project) { val ids = chosen; edit(key) { p -> ids.fold(p, f) } }
    private fun eachWithNotes(f: (Project, Long) -> Project) { val ids = chosenRegions.filter { !it.second.isAudio }.map { it.second.id }; edit { p -> ids.fold(p, f) } }
    private fun Project.allNotes(id: Long) = regionOf(id)!!.notes.map { it.id }.toSet()

    /** Copied regions, for this project. */
    var regionClipboard by mutableStateOf(emptyList<CopiedRegion>()); private set
    fun copyRegion() { regionClipboard = project.copied(chosen); message = "${if (chosen.size == 1) "Region" else "${chosen.size} regions"} copied. Hold an empty place on a track to paste." }
    fun cutRegion() { val ids = chosen; copyRegion(); message = message?.replace("copied", "cut"); edit { it.deleteRegions(ids) } }
    fun canPasteRegion(t: Track?) = t != null && regionClipboard.any { c -> project.tracks.getOrNull(project.tracks.indexOfFirst { it.id == t.id } + c.below)?.fits(c.region) == true }
    fun pasteRegion(t: Track, at: Double) {
        if (!canPasteRegion(t)) return
        val old = project.tracks.flatMap { t -> t.regions.map { it.id } }.toSet(); val before = old.size
        edit { it.pasteRegions(t.id, regionClipboard, at) }
        val left = regionClipboard.size - (project.tracks.sumOf { it.regions.size } - before)
        if (left > 0) message = "$left of the regions had no track here that can play them."
        showNewest(t.id)
        if (picked != null) pickThese(project.tracks.flatMap { t -> t.regions.map { it.id } }.toSet() - old)
    }
    fun repeatRegions(times: Int) { val ids = chosen; edit { it.repeatRegions(ids, times) } }
    fun repeatToEnd() {
        val ids = chosen; val before = project
        edit { it.repeatToEnd(ids) }
        if (project === before) message = "There is nothing to fill: the song ends here, or another region follows."
    }
    fun duplicateRegion() = repeatRegions(1)
    fun deleteRegion() {
        val ids = chosen; val cell = cell != null
        delete(if (cell) "a cell" else chosenName) { it.deleteRegions(ids) }
    }
    fun muteRegions(on: Boolean) = each { p, id -> p.updateRegion(id) { it.copy(muted = on) } }
    fun colorRegions(color: Int?) = each { p, id -> p.updateRegion(id) { it.copy(color = color) } }
    /** By the name of its track a region goes back to having none of its own. */
    fun nameRegions(name: String) { val at = project.placed(chosen).associate { (t, r) -> r.id to t.name }; each { p, id -> p.updateRegion(id) { it.copy(name = name.takeIf { n -> n != at[id] }) } } }
    /** By how many semitones everything chosen can be moved. Kits and audio stay out of it. */
    private val movable get() = chosenRegions.filter { (t, r) -> !t.instrument.isKit && !r.transposable.isEmpty() }.map { it.second }
    val transposable: IntRange get() = movable.map { it.transposable }.let { l -> if (l.isEmpty()) IntRange.EMPTY else l.maxOf { it.first }..l.minOf { it.last } }
    fun transposeRegions(semitones: Int) { val ids = movable.map { it.id }; edit { p -> ids.fold(p) { q, id -> q.transposeRegion(id, semitones) } } }
    fun quantizeRegions(grid: Double) = eachWithNotes { p, id -> p.quantize(id, p.allNotes(id), grid) }
    fun humanizeRegions(milliseconds: Int, velocity: Float) = eachWithNotes { p, id -> p.humanize(id, p.allNotes(id), milliseconds / 1000.0 * p.tempo.bpm(p.regionOf(id)!!.start) / 60, velocity) }
    /** Those of kits and recordings stay as they are. */
    fun fitRegionsToKey() { val ids = movable.map { it.id }; edit { p -> ids.fold(p) { q, id -> q.fitToKey(id, q.allNotes(id)) } } }
    fun scaleVelocity(by: Float) = eachWithNotes { p, id -> p.scaleVelocity(id, by) }
    /** Lasting [by] times as long. */
    fun stretchRegions(by: Double) {
        val ids = chosen; val before = project
        each { p, id -> p.stretchRegion(id, by) }
        val stuck = ids.count { project.regionOf(it)?.length == before.regionOf(it)?.length }
        if (stuck > 0) message = if (ids.size == 1) "This region cannot go any ${if (by > 1) "slower" else "faster"}." else "$stuck of the regions cannot go any ${if (by > 1) "slower" else "faster"}."
    }
    fun cycleRegions() { project.spanOf(chosen)?.let { s -> edit { it.copy(loopOn = true, loopStart = s.start, loopEnd = s.endInclusive) } } }
    fun moveRegions(ids: Collection<Long>, by: Double) = edit { it.shiftRegions(ids, by) }

    private val feelLibrary = FeelLibrary(File(host.files, "grooves.json"))
    /** Feels taken from regions, for any project. */
    var feels by mutableStateOf(feelLibrary.load()); private set
    private fun keepFeels(all: List<Feel>) { feels = all; if (!feelLibrary.save(all)) message = "Your grooves could not be saved." }
    fun forgetFeel(f: Feel) = keepFeels(feels - f)
    /** What is played in a region. For a recording it has to be listened to first. */
    private suspend fun played(p: Project, r: Region) = r.clip?.let { c -> AudioController.listen(c.file)?.let { r.played(p.tempo, it) } } ?: r.played()
    fun takeFeel(r: Region, name: String, grid: Double) {
        val p = project
        viewModelScope.launch {
            val f = p.feelOf(name, r, played(p, r), grid)
            if (f == null) message = "Nothing was found in this region to take a groove from."
            else { keepFeels((feels.filterNot { it.name.equals(name, true) } + f).sortedBy { it.name.lowercase() }); message = "“$name” is with your grooves. Select other regions to give it to them." }
        }
    }
    /** Gives the chosen regions a feel. */
    fun giveFeel(f: Feel, timing: Double, force: Float) {
        val all = chosenRegions.map { it.second }; val p = project
        viewModelScope.launch {
            val heard = all.mapNotNull { it.clip?.file }.distinct().associateWith { AudioController.listen(it) }
            if (heard.values.any { it == null }) message = "A recording could not be listened to, so it stays as it is."
            // One that was edited meanwhile stays as it is.
            edit { now -> all.filter { now.regionOf(it.id) == p.regionOf(it.id) }.fold(now) { q, r ->
                val c = r.clip
                if (c == null) (if (r.isAudio) q else q.giveFeel(r.id, f, timing, force))
                else heard[c.file]?.let { h -> r.piece()!!.let { x -> q.giveFeel(r.id, f, h.struck(x.source(p.tempo, r.start), x.source(p.tempo, r.end)), timing) } } ?: q
            } }
        }
    }

    /** What was heard in recordings that session players follow, by file. A file never changes. */
    private val known = HashMap<String, List<HeardHit>>()
    /** Files that could not be read this time. */
    val unknowable = mutableStateListOf<String>()
    private var studying: Job? = null
    /** Listens to the recordings that session players follow, and has them play again once it is known what is in them. Nothing to undo: it was not the user who changed it. */
    private fun hearRiffs() {
        if (studying?.isActive == true || project.unheard().isEmpty()) return
        studying = viewModelScope.launch {
            while (true) {
                val file = project.unheard().firstOrNull { it !in known && it !in unknowable } ?: break
                val heard = AudioController.learn(file)
                if (heard == null) { unknowable += file; message = "A recording could not be listened to, so the session player goes by its own feel."; continue }
                known[file] = withContext(Dispatchers.Default) { heard.attacks() }
                apply(project)
            }
        }
    }
    /** Adds a drummer who plays along with the region that is selected. */
    fun drumsForRegion() {
        val id = regionId ?: return; val before = project.tracks.flatMap { t -> t.regions.map { it.id } }.toSet()
        val made = project.drumsFor(id)
        if (made == null) { message = "There is no room for another track."; return }
        edit { made }
        project.tracks.firstOrNull { t -> t.regions.any { it.id !in before } }?.let { t -> picked = null; selectTrack(t.id); regionId = t.regions.first { it.id !in before }.id }
    }

    // --- Sections of the song ---

    /** The bar whose section is being asked about. */
    var sectioning by mutableStateOf<Int?>(null)
    fun changeBars(f: (Project) -> Project) { stop(); edit(f = f) }
    fun deleteBars(name: String, from: Int, to: Int) { stop(); delete(name) { it.deleteBars(from, to) } }

    /** Cuts each chosen recording by what [f] makes of it. */
    fun cutRecordings(f: Project.(Region) -> Project) {
        val ids = chosenRegions.filter { it.second.clip != null }.map { it.second.id }
        keepingPicked { edit { ids.fold(it) { p, id -> p.regionOf(id)?.let { r -> p.f(r) } ?: p } } }
        if (project.regionOf(regionId) == null) selectRegion(ids.firstOrNull { project.regionOf(it) != null })
    }

    /** Recordings are written backwards to new files first; the old ones stay. */
    fun reverseRegions() {
        val ids = chosen; val p = project
        val used = ids.flatMap { p.filesOf(it).entries }.groupBy({ it.key }, { it.value }).mapValues { it.value.max() }
        if (used.isEmpty()) { edit { ids.fold(it) { q, id -> q.reverseRegion(id) } }; return }
        if (busy) return
        busy = true
        viewModelScope.launch {
            val made = withContext(Dispatchers.IO) { runCatching { used.mapValues { (file, last) ->
                // A region may go on past the end of its file, and so has to begin with that silence.
                val seconds = secondsOf(file); val pad = (last - seconds).takeIf { it > 0.005 } ?: 0.0
                Backwards(audio.reversed(file, pad), seconds + pad)
            } } }
            busy = false
            // It may have been edited meanwhile, but not to play other files or more of them.
            made.onSuccess { files -> edit { now -> ids.filter { id -> now.regionOf(id) == p.regionOf(id) }.fold(now) { q, id -> q.reverseRegion(id, files) } } }
                .onFailure { message = "The recording could not be reversed. ${it.message.orEmpty()}" }
        }
    }

    /** Renders what is chosen into recordings, one for each track, on new tracks below. */
    fun bounce(plugins: Boolean, then: Bounced) {
        Guests.catchUp()
        if (export != null) return
        val p = project
        val jobs = chosenRegions.filter { it.first.instrument.hasAudio }.groupBy({ it.first }, { it.second })
        if (jobs.isEmpty()) return
        if (p.tracks.size + jobs.size > MaxTracks) { message = "There is not enough room: a project holds up to $MaxTracks tracks."; return }
        stop()
        val job = AudioController.Export()
        export = job
        viewModelScope.launch {
            val done = ArrayList<(Project) -> Project?>(); var error: String? = null; var silent = 0
            for ((t, regions) in jobs) {
                val ids = regions.map { it.id }; val span = p.spanOf(ids)!!; val name = "${regions.singleOrNull()?.name ?: t.name} bounce"
                val part = File(audio.dir, "bounce.part"); val peak = FloatArray(1)
                val file = withContext(Dispatchers.Default) {
                    try {
                        error = job.run(p.toBounce(t.id, ids, plugins), null, span.start, span.endInclusive, true, 32, listOf(t.slot), listOf(part), peak)
                        if (error != null || peak[0] <= 1e-5f) null else audio.newFile(name).takeIf { part.renameTo(it) }?.name.also { if (it == null) error = "The file could not be saved." }
                    } finally { part.delete() }
                }
                if (error != null) break
                if (file == null) { silent++; continue }
                // The last half second is the silence by which the end was known.
                val seconds = max(p.tempo.seconds(span.endInclusive) - p.tempo.seconds(span.start), secondsOf(file) - 0.5)
                done += { it.bounced(t.id, ids, file, span.start, seconds, plugins, then) }
            }
            export = null
            if (error != null) { message = error; return@launch }
            val before = project.tracks.map { it.id }
            var full = false
            edit { now -> done.fold(now) { q, f -> f(q) ?: q.also { full = true } } }
            project.tracks.lastOrNull { it.id !in before }?.let { t -> picked = null; selectTrack(t.id); regionId = t.regions.firstOrNull()?.id }
            message = if (full) "Not everything could be placed: the track is gone, or there is no room for another." else if (silent > 0) "${if (done.isEmpty()) "Nothing was bounced: there" else "$silent left out: there"} is no sound in it." else if (done.size == 1) "Bounced to a new track." else "Bounced to ${done.size} new tracks."
        }
    }

    /** Whether a track is frozen, and so cannot be played or recorded on, which this says. */
    private fun resting(t: Track?): Boolean {
        val it = project.track(t?.id)?.takeIf { it.frozen != null } ?: return false
        message = "${it.name} is frozen. Unfreeze it to play or record on it."
        return true
    }

    /** Renders tracks, plug-ins and all, into files that they play from until something about them is changed. */
    fun freeze(ids: Collection<Long>) {
        Guests.catchUp()
        if (export != null || busy) return
        val p = project
        val jobs = ids.mapNotNull { p.track(it) }.filter { it.frozen == null && it.toFreeze().isNotEmpty() }
        if (jobs.isEmpty()) { message = "There is nothing to freeze: no regions that play."; return }
        stop()
        val job = AudioController.Export()
        export = job
        viewModelScope.launch {
            val done = ArrayList<Pair<Track, Frozen>>(); var error: String? = null
            for (t in jobs) {
                val regions = t.toFreeze().map { it.id }; val span = p.spanOf(regions)!!; val part = File(audio.dir, "freeze.part")
                val file = withContext(Dispatchers.Default) {
                    try {
                        error = job.run(p.toBounce(t.id, regions, true), null, span.start, span.endInclusive, true, 32, listOf(t.slot), listOf(part), FloatArray(1))
                        if (error != null) null else audio.newFrozen().takeIf { part.renameTo(it) }?.name.also { if (it == null) error = "The file could not be saved." }
                    } finally { part.delete() }
                } ?: break
                done += t to Frozen(file, span.start, secondsOf(file))
            }
            export = null
            // What was finished before an error or a change of mind is good.
            val good = done.filter { (t, _) -> project.soundsAs(p, t.id) }
            if (good.isNotEmpty()) edit { now -> good.fold(now) { q, (t, f) -> q.freeze(t.id, f) } }
            message = error ?: if (good.size < done.size) "What was changed meanwhile was not frozen." else if (good.size == 1) "${good[0].first.name} is frozen: it plays from a file." else "${good.size} tracks are frozen: they play from files."
        }
    }
    fun unfreeze(ids: Collection<Long>) = edit { it.unfreeze(ids) }

    fun exportRegions(ref: FileRef, bits: Int) = project.spanOf(chosen)?.let { s -> exportAudio(ref, project.only(chosen), s.start, s.endInclusive, true, bits) }
    fun exportRegionsMidi(ref: FileRef, done: (String) -> Unit) = exportMidi(ref, false, project.excerpt(chosen), done)

    fun deleteScene(s: Scene) = delete(s.name) { it.deleteScene(s.id) }
    fun deleteStack(s: Stack) = delete("${s.name} and its tracks") { it.deleteStack(s.id) }

    // --- Arpeggiator --------------------------------------------------------------------------------------

    fun setArp(t: Track, key: String? = null, f: (Arpeggiator) -> Arpeggiator) = setTrack(key, t.id) { it.copy(arp = f(it.arp ?: Arpeggiator())) }
    fun writeArpeggio(id: Long) {
        val before = project
        edit { it.writeArpeggio(id) }
        message = if (project === before) "Turn the arpeggiator on first." else "The arpeggio is now ordinary notes, and the arpeggiator is off."
    }
    private val latches = java.util.concurrent.ConcurrentHashMap<Long, Pair<Track, Latch>>()
    private fun latched(t: Track) = t.instrument.hasAudio && project.track(t.id)?.arping?.latch == true
    /** Lets go of a key, unless it is to go on by itself. */
    private fun lift(t: Track, pitch: Int) {
        if (latches[t.id]?.second?.lift(pitch, latched(t)) == false) return
        if (ringing.computeIfPresent(t.slot to pitch) { _, _ -> true } == null) AudioController.noteOff(t.slot, pitch)
    }
    /** Notes played with Let ring, by slot and pitch, which go on after their key or finger is lifted, and whether it has been. MIDI threads come here too. */
    private val ringing = java.util.concurrent.ConcurrentHashMap<Pair<Int, Int>, Boolean>()
    /** Lets go of what only rings on. What is still held stops when it is lifted. */
    private fun endRinging() = ringing.keys.toList().forEach { k -> if (ringing.remove(k) == true) AudioController.noteOff(k.first, k.second) }
    private fun unlatch(which: (Track) -> Boolean) = latches.values.forEach { (t, l) -> if (which(t)) l.clear().forEach { AudioController.noteOff(t.slot, it) } }

    /** The region whose fades are being set. */
    var fading by mutableStateOf<Long?>(null)
    fun setPunch(from: Double, to: Double) = edit { it.copy(punchOn = true, punchStart = max(0.0, from), punchEnd = max(max(0.0, from) + MinNoteLength, to)) }
    fun setFade(id: Long, out: Boolean, fade: Fade?) = edit("fade$id$out") { p -> p.updateRegion(id) { if (out) it.copy(fadeOut = fade) else it.copy(fadeIn = fade) } }
    /** Always from where two regions met when the slider was first shown, or trying lengths would move the join. */
    fun crossfade(from: Region, next: Region, beats: Double, curve: Float) = edit("crossfade${from.id}") { p ->
        p.updateRegion(from.id) { it.copy(length = from.length, fadeOut = null) }
            .updateRegion(next.id) { it.copy(start = next.start, length = next.length, clip = next.clip, takes = next.takes, comp = next.comp, fadeIn = null) }
            .crossfade(from.id, beats, curve) { AudioController.waveforms.value[it]?.get(0)?.toDouble() }
    }

    // --- Takes ---------------------------------------------------------------------------------

    /** Shows the notes of a take folder in the piano roll instead of its takes. */
    var takeNotes by mutableStateOf(false)
    /** Whether regions made from chords, a pattern or a session player open as their notes. Changing a note makes one an ordinary region. */
    var madeNotes by mutableStateOf(false)
    /** Show an audio track's input in the editor instead of the region that is selected. */
    var showInput by mutableStateOf(false)
    fun flexToMidi() {
        val new = regionId?.let { project.flexToMidi(it, Instrument.Piano) }
        if (new == null) { message = "There is no room for another track."; return }
        val before = project.tracks.map { it.id }
        edit { new }
        project.tracks.find { it.id !in before }?.let { selectTrack(it.id); message = "${it.name} was added. It plays a piano until you change its sound." }
    }
    fun packRegion() { regionId?.let { id -> val on = trackId; edit { it.packRegions(id) }; on?.let(::showNewest) } }
    fun flattenTakes() { regionId?.let { id -> edit { it.flattenTakes(id) } } }
    fun unpackTakes() {
        val id = regionId ?: return
        if (project.unpackTakes(id) == null) message = "There is not enough room: a project holds up to $MaxTracks tracks." else edit { it.unpackTakes(id) ?: it }
    }

    // --- Audio files -------------------------------------------------------------------------

    /** Copies an audio file into the library, then hands its name to [use]. */
    fun importAudio(ref: FileRef, use: (String) -> Unit) {
        busy = true
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { audio.import(host, ref) } }
            busy = false
            result.onSuccess(use).onFailure { message = it.message ?: "The audio file could not be imported." }
        }
    }

    /** Puts a whole library file on an audio track at the playhead's bar, adding the track if needed. */
    fun placeAudio(file: String) {
        viewModelScope.launch {
            val seconds = secondsOf(file)
            val start = project.bars.down(live.beat)
            edit { p ->
                val onto = p.track(trackId)?.takeIf { it.instrument == Instrument.Audio }
                val with = if (onto != null) p else p.addTrack(Instrument.Audio)
                if (onto == null && with === p) { message = "There is no room for another track."; return@edit p }
                val t = onto ?: with.tracks.last().copy(name = file.removeSuffix(".wav").take(40))
                with.updateTrack(t.id) { t }.addClip(t.id, AudioClip(file), start, seconds)
            }
            project.tracks.find { t -> t.regions.any { it.clip?.file == file } }?.let { selectTrack(it.id) }
        }
    }

    private suspend fun secondsOf(file: String) = withContext(Dispatchers.IO) { (File(audio.dir, file).length() - 44) / 4.0 / com.riffforge.storage.LibraryRate / channelsOf(file) }

    /** Puts a library file in a cell. */
    fun audioToCell(track: Long, scene: Long, file: String) {
        viewModelScope.launch {
            val seconds = secondsOf(file)
            edit { it.putCell(track, scene, Region(0, 0.0, it.wholeBars(it.tempo.beat(seconds)), clip = AudioClip(file))) }
            openCell(track, scene)
        }
    }

    private fun channelsOf(file: String) = File(audio.dir, file).inputStream().use { it.readUpTo(24) }.let { if (it.size > 22) it[22].toInt().coerceIn(1, 2) else 1 }

    fun setZones(trackId: Long, key: String? = null, f: (List<SampleZone>) -> List<SampleZone>) = setTrack(key, trackId) { it.withZones(f(it.sampleZones)) }

    fun importAudio(refs: List<FileRef>, use: (List<String>) -> Unit) {
        busy = true
        viewModelScope.launch {
            val found = withContext(Dispatchers.IO) { refs.map { runCatching { audio.import(host, it) } } }
            busy = false
            found.firstNotNullOfOrNull { it.exceptionOrNull() }?.let { message = it.message ?: "An audio file could not be imported." }
            found.mapNotNull { it.getOrNull() }.distinct().takeIf { it.isNotEmpty() }?.let(use)
        }
    }

    /** Puts files on a sampler's keys: by the pitch they are heard or named to have, or on a key each. */
    fun addSamples(trackId: Long, files: List<String>, oneKeyEach: Boolean) {
        busy = true
        viewModelScope.launch {
            val found = files.map { it to if (oneKeyEach) null else rootOf(it.removeSuffix(".wav"), AudioController.learn(it)) }
            busy = false
            setTrack(null, trackId) { t -> t.withZones(t.sampleZones.adding(found, oneKeyEach)).let { if (oneKeyEach && t.sampleZones.isEmpty()) it.copy(synth = it.synth + (SynthParam.OneShot to 1f)) else it } }
            val lost = found.count { it.second == null }
            if (!oneKeyEach && lost > 0) message = if (lost == 1) "One sample has no clear pitch, so it is on ${noteName(60)}." else "$lost samples have no clear pitch, so they are on ${noteName(60)}."
        }
    }

    fun findRoot(trackId: Long, index: Int) {
        val z = project.track(trackId)?.sampleZones?.getOrNull(index) ?: return
        viewModelScope.launch {
            val root = rootOf("", AudioController.learn(z.file))
            if (root == null) message = "No clear pitch was heard in this sample."
            else setZones(trackId) { l -> l.map { if (it == z) it.copy(root = root.first, tune = root.second) else it } }
        }
    }

    /** Cuts a zone at its hits, a key for each piece. */
    fun sliceZone(trackId: Long, index: Int) {
        val z = project.track(trackId)?.sampleZones?.getOrNull(index) ?: return
        viewModelScope.launch {
            val heard = AudioController.learn(z.file)
            val seconds = AudioController.waveforms.value[z.file]?.firstOrNull()?.toDouble()
            val parts = if (heard == null || seconds == null) emptyList() else z.slices(heard.transients.toList(), seconds)
            if (parts.size < 2) { message = "No hits were found to cut this sample at."; return@launch }
            setTrack(null, trackId) { t -> t.withZones(t.sampleZones.flatMap { if (it == z) parts else listOf(it) }).copy(synth = t.synth + (SynthParam.OneShot to 1f)) }
            message = "${parts.size} slices, from ${noteName(parts.first().root)} to ${noteName(parts.last().root)}."
        }
    }

    fun setDrum(t: Track, note: Int, key: String? = null, f: (DrumSound) -> DrumSound) = setTrack(key?.let { "drum$it.$note." }, t.id) { it.withDrum(note, f) }

    // --- Automation --------------------------------------------------------------------------

    fun automationTarget(t: Track): Pair<EffectType?, Int> =
        automationTargets[t.id]?.takeIf { (fx, _) -> fx == null || t.effects.any { it.type == fx } } ?: (t.automation.firstOrNull()?.target ?: (null to VolumeParam))

    fun setAutomation(t: Track, points: List<AutomationPoint>, key: String? = null) =
        setTrack(key, t.id) { it.withAutomation(automationTarget(t), points) }

    fun setAutoMode(t: Track, mode: AutoMode) {
        if (!mode.writes) finishRides { it.first == t.id }
        setTrack(null, t.id) { it.copy(autoMode = mode) }
    }

    /** Automation being written by hand: a control of a channel, and what it is set to. */
    private class Ride(var lap: Int, val held: Boolean) {
        val points = mutableListOf<AutomationPoint>()
        /** Earlier times round the cycle, or before a jump, each from a beat to a beat. */
        val done = mutableListOf<Triple<Double, Double, List<AutomationPoint>>>()
    }
    private val rides = HashMap<Pair<Long, Pair<EffectType?, Int>>, Ride>()
    private val riding = mutableStateMapOf<Pair<Long, Pair<EffectType?, Int>>, Float>()

    /** What the engine is to play: a control that is being written follows the hand and not what was there. */
    private fun ridden() = tried?.let { song().trying(it, triedAt, triedAlone) } ?: song()
    private fun song() = riding.entries.fold(project) { p, (k, v) -> p.updateTrack(k.first) { it.withAutomation(k.second, emptyList()) }.withControl(k.first, k.second, v) }

    /** Where a control stands now, automation included. While automation moves it this changes on every frame, so read it when drawing. */
    fun shown(t: Track, target: Pair<EffectType?, Int>): Float = riding[t.id to target]
        ?: t.heardAutomationOf(target)?.points?.takeIf { it.isNotEmpty() }?.valueAt(max(0.0, live.beat)) ?: t.resting(target, project.masterGain)
    /** In place of its value: a control says when its automation moves it, or is being written. */
    fun automated(t: Track, target: Pair<EffectType?, Int>) = t.id to target !in riding && t.heardAutomationOf(target) != null
    fun writing(t: Track, target: Pair<EffectType?, Int>) = t.id to target in riding

    /** A finger is on a control, or has left it. Call it before the first [setControl] of a gesture and after the last. */
    fun touchControl(t: Track, target: Pair<EffectType?, Int>, down: Boolean) {
        if (learn.on) { if (down) learn.choose(MidiTarget.control(t.id, target)); return }
        val others = linksOf(target)?.let { l -> project.linked(t.id, l) - t.id }.orEmpty().mapNotNull(project::track)
        if (down) grips[t.id to target] = (others + t).associate { it.id to shown(it, target) } else grips -= t.id to target
        touchOne(t, target, down); others.forEach { touchOne(it, target, down) }
    }
    /** Where a control and those linked to it were when it was touched. */
    private val grips = HashMap<Pair<Long, Pair<EffectType?, Int>>, Map<Long, Float>>()
    private fun linksOf(target: Pair<EffectType?, Int>) = if (target.first != null) null else when (target.second) { VolumeParam -> GroupLink.Volume; PanParam -> GroupLink.Pan; else -> null }

    private fun touchOne(t: Track, target: Pair<EffectType?, Int>, down: Boolean) {
        val k = t.id to target
        if (!down) { if (t.autoMode == AutoMode.Touch) finishRides { it == k }; return }
        if (k in rides) return
        if (t.autoMode.writes && live.playing) {
            rides[k] = Ride(live.laps, t.autoMode == AutoMode.Latch).apply { points.move(rideBeat(), shown(t, target)) }
            riding[k] = shown(t, target)
        } else if (automated(t, target)) message = if (t.autoMode.writes) "Its automation moves this. Start playback to record over it." else "Its automation moves this. Choose Touch or Latch to record over it, or Off to ignore it."
    }

    /** Moves a fader or knob, or writes the move into its automation. */
    fun setControl(t: Track, target: Pair<EffectType?, Int>, value: Float, key: String) {
        if (learn.on) return
        val link = linksOf(target)
        val grip = if (link == null) null else grips[t.id to target] ?: project.linked(t.id, link).mapNotNull(project::track).associate { it.id to shown(it, target) }
        val from = grip?.get(t.id)
        setOne(t, target, value, key)
        if (from != null) grip.forEach { (id, own) -> if (id != t.id) project.track(id)?.let { setOne(it, target, linkedMove(link!!, own, from, value), key) } }
    }
    private fun setOne(t: Track, target: Pair<EffectType?, Int>, value: Float, key: String) {
        val k = t.id to target
        val ride = rides[k]
        if (ride != null) {
            val at = rideBeat()
            // Back at the start of the cycle before the frame that will notice.
            if (project.loopOn && ride.points.last().beat - at > (project.loopEnd - project.loopStart) / 2) turnRide(ride, project.loopEnd, at, live.laps + 1)
            ride.points.move(at, value)
            riding[k] = value
            if (synced) AudioController.sync(ridden())
            return
        }
        if (automated(t, target)) return
        edit(key) { it.withControl(t.id, target, value) }
    }

    /** Just after the cycle has turned, what is heard is still its end, but the hand is on the next time round. */
    private fun rideBeat() = max(if (project.loopOn && live.beat >= project.loopStart) project.loopStart else 0.0, heardBeat())

    /** Ends what is written so far on beat [end], to go on from [start]. */
    private fun turnRide(r: Ride, end: Double, start: Double, lap: Int) {
        val v = r.points.last().value
        r.done += Triple(r.points.first().beat, max(end, r.points.last().beat), r.points.toList())
        r.points.clear(); r.points.move(start, v)
        r.lap = lap
    }

    /** Puts what was written into the project, as one step to undo. */
    private fun finishRides(which: (Pair<Long, Pair<EffectType?, Int>>) -> Boolean = { true }) {
        val over = rides.filterKeys(which)
        if (over.isEmpty()) return
        val now = rideBeat()
        over.keys.forEach { rides -= it; riding -= it }
        val before = project
        edit { p ->
            over.entries.fold(p) { q, (k, r) ->
                val (id, target) = k
                val t = q.track(id) ?: return@fold q
                if (target.first != null && t.effects.none { it.type == target.first }) return@fold q
                val wrapped = project.loopOn && r.points.last().beat - now > (project.loopEnd - project.loopStart) / 2
                val last = r.points.toMutableList()
                val end = max(if (wrapped) project.loopEnd else now, last.last().beat + MinNoteLength)
                val parts = r.done + Triple(last[0].beat, end, last)
                val c = control(target, t)
                q.updateTrack(id) { x ->
                    x.withAutomation(target, parts.fold(x.automationOf(target)?.points.orEmpty()) { l, (from, to, points) ->
                        l.overwritten(from, to, points.thinned(scale = c.norm), x.resting(target, q.masterGain), r.held)
                    })
                }
            }
        }
        if (project === before && synced) AudioController.sync(ridden())
    }

    fun setTrack(key: String? = null, id: Long, f: (Track) -> Track) = edit(key?.let { "$it$id" }) { it.updateTrack(id, f) }

    fun newRegionAt(trackId: Long, beat: Double) {
        val t = project.track(trackId)?.takeIf { it.instrument.hasNotes } ?: return
        val id = project.nextId
        edit { it.addRegion(trackId, it.bars.bar(beat), t.regionKind) }
        selectRegion(id)
    }

    // --- Notes --------------------------------------------------------------------------------

    /** [note] is in song time. */
    fun drawNote(note: Note) {
        val t = trackId ?: return
        val firstNew = project.nextId
        edit { it.addNote(t, note, regionId) }
        val home = sheet.find { r -> r.notes.any { it.id >= firstNew } } ?: return
        regionId = home.id
        notes = home.notes.filter { it.id >= firstNew }.map { it.id }.toSet()
    }

    fun changeNotes(key: String? = null, ids: Set<Long> = notes, f: (Note) -> Note) {
        val r = regionId ?: return
        if (ids.isNotEmpty()) edit(key) { it.mapNotes(r, ids, f) }
    }

    fun deleteNotes(ids: Set<Long> = notes, key: String? = null) {
        val r = regionId ?: return
        if (ids.isNotEmpty()) edit(key) { it.deleteNotes(r, ids) }
    }

    fun quantize(grid: Double = step) {
        val r = region ?: return
        edit { it.quantize(r.id, chosenNotes, grid) }
    }

    private val chosenNotes get() = notes.ifEmpty { region?.notes?.map { it.id }?.toSet().orEmpty() }
    fun swing(grid: Double, amount: Double) { regionId?.let { r -> edit("swing$r") { it.swing(r, chosenNotes, grid, amount) } } }
    fun humanize(milliseconds: Int, velocity: Float) {
        val r = region ?: return
        edit { it.humanize(r.id, chosenNotes, milliseconds / 1000.0 * it.tempo.bpm(r.start) / 60, velocity) }
    }

    fun chooseArticulation(a: Articulation) {
        articulation = a
        changeNotes { it.copy(articulation = a) }
    }

    /** Makes the selected notes plain ones, or else what is entered next. */
    fun clearTechniques() {
        if (shownNote == null) { articulation = Articulation.Open; changeExpression { Expression() } } else changeNotes { it.copy(articulation = Articulation.Open, expression = Expression()) }
    }

    /** Changes the selected notes, each keeping its other techniques, or else what new notes get. */
    fun changeExpression(f: (Expression) -> Expression) {
        if (shownNote == null) { expression = f(expression); if (!expression.letRing) endRinging() } else changeNotes { it.copy(expression = f(it.expression)) }
    }

    fun alternateStrokes() { regionId?.let { r -> edit { it.alternateStrokes(r, notes) } } }

    /** The dialog that is open about the selected notes. */
    var noteDialog by mutableStateOf<NoteDialog?>(null)
    private val notesName get() = if (notes.size == 1) "a note" else "${notes.size} notes"
    fun copyNotes() {
        clipboard = region?.notes?.filter { it.id in notes }.orEmpty()
        if (clipboard.isNotEmpty()) message = "${if (clipboard.size == 1) "Note" else "${clipboard.size} notes"} copied. Hold an empty place to paste."
    }
    fun cutNotes() { copyNotes(); message = message?.replace("copied", "cut"); deleteNotes() }
    fun deleteChosenNotes() { val r = regionId ?: return; val ids = notes; if (ids.isNotEmpty()) delete(notesName) { it.deleteNotes(r, ids) } }
    fun selectNotes(which: (Note) -> Boolean) { notes = region?.notes?.filter(which)?.map { it.id }?.toSet().orEmpty() }
    /** Makes copies, and selects them. */
    private fun copies(f: (Project, Long) -> Pair<Project, Set<Long>>): Boolean {
        val r = regionId ?: return false
        var new = emptySet<Long>()
        edit { p -> f(p, r).also { new = it.second }.first }
        if (new.isNotEmpty()) notes = new
        return new.isNotEmpty()
    }
    fun repeatNotes(times: Int, every: Double) { val ids = notes; copies { p, r -> p.repeatNotes(r, ids, times, every) } }
    private val usualSpacing get() = region?.let { project.spacing(it.id, notes, it.usualSpacing(notes), step) } ?: 1.0
    fun duplicateNotes() = repeatNotes(1, usualSpacing)
    fun fillWithNotes() { val ids = notes; val every = usualSpacing; if (!copies { p, r -> p.fillWithNotes(r, ids, every) }) message = "There is no room left in this region." }
    private fun onNotes(f: (Project, Long, Set<Long>) -> Project) { val r = regionId ?: return; val ids = notes; if (ids.isNotEmpty()) edit { f(it, r, ids) } }
    fun muteNotes(on: Boolean) = onNotes { p, r, ids -> p.muteNotes(r, ids, on) }
    fun stretchNotes(by: Double) = onNotes { p, r, ids -> p.stretchNotes(r, ids, by) }
    fun fitNotesToKey() = onNotes { p, r, ids -> p.fitToKey(r, ids) }
    fun reverseNotes() = onNotes { p, r, ids -> p.reverseNotes(r, ids) }
    fun joinNotes() = onNotes { p, r, ids -> p.joinNotes(r, ids) }
    private val cutAt get() = head.beat - (region?.start ?: 0.0)
    val canSplitNotes get() = region?.splittable(notes, cutAt)?.isNotEmpty() == true
    fun splitNotes() { val at = cutAt; onNotes { p, r, ids -> p.splitNotes(r, ids, at) } }
    fun cycleNotes() { val r = region ?: return; r.spanOf(notes)?.let { s -> edit { it.copy(loopOn = true, loopStart = r.start + s.start, loopEnd = r.start + s.endInclusive) } } }
    /** Pastes where a finger was, in song time: into the region there, or a new one if there is none. */
    fun pasteAt(beat: Double) {
        val clip = clipboard; val t = trackId ?: return
        if (clip.isEmpty()) return
        val at = max(0.0, snapDown(beat, step))
        val home = if (cell != null) region else sheet.findLast { at >= it.start - 1e-6 && at < it.end - 1e-6 && !it.generated && !it.isAudio }
        if (home == null && sheet.any { at >= it.start - 1e-6 && at < it.end - 1e-6 }) { message = "Convert this region to MIDI to paste notes into it."; return }
        var id = home?.id ?: 0L; var pasted = emptySet<Long>()
        edit { p ->
            val with = if (home != null) p else { id = p.nextId; val from = p.bars.down(at); p.addRegion(t, from, p.bars.barLength(from)) }
            with.pasteNotes(id, clip, at - with.regionOf(id)!!.start).also { pasted = it.second }.first
        }
        selectRegion(id)
        notes = pasted
    }

    fun paste() {
        val r = region ?: return
        val clip = clipboard
        if (clip.isEmpty()) return
        val at = max(0.0, snap(head.beat - r.start, step))
        var pasted = emptySet<Long>()
        edit { p -> p.pasteNotes(r.id, clip, at).also { pasted = it.second }.first }
        notes = pasted
    }

    // --- Tab ---------------------------------------------------------------------------------------

    val step get() = snap.beats.takeIf { it > 0 } ?: 0.25

    /** Writes a fret at the cursor, keeping the length of a note it replaces, then moves on. */
    fun typeFret(fret: Int) {
        val t = track ?: return
        val c = tabCursor
        val old = noteAtCursor()
        val length = old?.length ?: step
        val firstNew = project.nextId
        edit {
            if (powerChord) it.enterPowerChord(t.id, regionId, c.string, fret, c.beat, length, articulation, expression)
            else it.enterFret(t.id, regionId, c.string, fret, c.beat, length, articulation = articulation, expression = expression)
        }
        val added = sheet.find { r -> r.notes.any { it.id >= firstNew } } ?: return
        regionId = added.id
        notes = emptySet()
        if (!live.playing) audition(t, added.notes.filter { it.id >= firstNew })
        tabCursor = c.copy(beat = c.beat + max(step, length))
    }

    private fun audition(t: Track, played: List<Note>) {
        played.forEach { AudioController.noteOn(t.slot, it.pitch, it.velocity, it.articulation, it.liveTechnique()) }
        viewModelScope.launch { delay(if (played.any { it.expression.letRing }) 2000 else if (expression == Expression()) 250 else 600); played.forEach { AudioController.noteOff(t.slot, it.pitch) } }
    }

    fun noteAtCursor(): Note? {
        val t = track ?: return null
        val r = sheet.find { tabCursor.beat >= it.start - 1e-6 && tabCursor.beat < it.end - 1e-6 } ?: return null
        val at = fingering(r.notes, t.strings)
        return r.notes.find { at[it.id]?.string == tabCursor.string && abs(r.start + it.start - tabCursor.beat) < 0.04 }
    }

    /** Backspace: clears the selection or the note under the cursor, else steps back. */
    fun tabDelete() {
        if (notes.isNotEmpty()) { deleteNotes(); return }
        val n = noteAtCursor()
        if (n != null) edit { p -> p.tracks.flatMap { it.material }.find { r -> r.notes.any { it.id == n.id } }?.let { p.deleteNotes(it.id, setOf(n.id)) } ?: p }
        else tabCursor = tabCursor.copy(beat = max(0.0, tabCursor.beat - step))
    }

    // --- Files --------------------------------------------------------------------------------------

    /** Both report through [done], on the main thread, with a message for the user or null. */
    fun exportMidi(ref: FileRef, split: Boolean, p: Project = project, done: (String) -> Unit) {
        viewModelScope.launch {
            done(withContext(Dispatchers.IO) {
                runCatching {
                    host.write(ref).use { it.write(p.toMidi(split)) }
                    "MIDI file saved"
                }.getOrElse { "Could not save the MIDI file. ${it.message.orEmpty()}" }
            })
        }
    }

    /** The running export, if any. */
    var export by mutableStateOf<AudioController.Export?>(null); private set

    fun exportAudio(ref: FileRef, cycle: Boolean, bits: Int) = Guests.catchUp().let { project }.let { p -> if (cycle) exportAudio(ref, p, p.loopStart, p.loopEnd, false, bits) else exportAudio(ref, p, 0.0, p.end, true, bits) }
    private fun exportAudio(ref: FileRef, p: Project, from: Double, to: Double, tail: Boolean, bits: Int) {
        if (export != null) return
        stop()
        val job = AudioController.Export()
        export = job
        viewModelScope.launch {
            message = withContext(Dispatchers.Default) {
                val temp = File(host.cache, "export.wav")
                try {
                    val error = job.run(p, temp, from, to, tail, bits)
                    error ?: withContext(Dispatchers.IO) {
                        host.write(ref).use { o -> temp.inputStream().use { it.copyTo(o) } }
                        "Audio file saved"
                    }
                } catch (e: IOException) { "Could not save the audio file. ${e.message.orEmpty()}"
                } finally { temp.delete() }
            }.also { text ->
                // The save dialog has already made the file, so a failed export would leave an empty one.
                if (text != "Audio file saved") withContext(Dispatchers.IO) { runCatching { host.delete(ref) } }
            }
            export = null
        }
    }

    /** Writes parts of the song to a new folder inside [tree]. */
    fun exportStems(tree: FileRef, kind: StemKind, cycle: Boolean, bits: Int) {
        if (export != null) return
        stop(); Guests.catchUp()
        val p = project; val job = AudioController.Export()
        val stems = p.stems(kind)
        if (stems.isEmpty()) { message = "There is nothing to export: every track is empty, muted or on another device."; return }
        export = job
        viewModelScope.launch {
            message = withContext(Dispatchers.Default) {
                val temp = File(host.cache, "stems")
                try {
                    temp.deleteRecursively(); temp.mkdirs()
                    val from = if (cycle) p.loopStart else 0.0; val to = if (cycle) p.loopEnd else p.end
                    val room = (p.tempo.seconds(to) - p.tempo.seconds(from) + 15) * com.riffforge.storage.LibraryRate * 2 * bits / 8 * stems.size
                    if (temp.usableSpace < room) return@withContext "There is not enough free storage: about ${(room / 1e6).toInt()} MB is needed while exporting."
                    val files = stems.map { File(temp, it.file) }; val peaks = FloatArray(stems.size)
                    job.run(p, null, from, to, !cycle, bits, stems.map { it.slot }, files, peaks)?.let { return@withContext it }
                    val heard = files.filterIndexed { i, _ -> peaks[i] > 1e-5f }
                    if (heard.isEmpty()) return@withContext "Nothing was exported: there is no sound in that range."
                    withContext(Dispatchers.IO) { host.saveInto(tree, "${p.name.fileName()} ${if (kind == StemKind.Tracks) "tracks" else "stems"}", heard) }
                    val loud = if (bits == 32) 0 else peaks.count { it > 1f }
                    (if (heard.size == 1) "1 file saved" else "${heard.size} files saved") + if (loud == 0) "" else ". $loud of them went over full scale and are clipped: lower those tracks, or export as 32-bit."
                } catch (e: IOException) { "Could not save the files. ${e.message.orEmpty()}"
                } catch (e: SecurityException) { "That folder cannot be written to. Choose another."
                } catch (e: IllegalArgumentException) { "That folder cannot be written to. Choose another."
                } finally { temp.deleteRecursively() }
            }
            export = null
        }
    }

    fun importNeural(ref: FileRef, kind: NeuralFile, trackId: Long, done: (String?) -> Unit) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { captures.import(host, ref, kind).let { it to if (kind == NeuralFile.Capture) captures.info(it) else null } }
            }
            result.onSuccess { (name, info) -> chooseNeural(trackId, kind, name, info) }
            done(result.exceptionOrNull()?.let { it.message ?: "The file could not be imported." })
        }
    }

    /** Also sets the cabinet to match: a capture made through a cabinet must not get a second one. */
    fun chooseNeural(trackId: Long, kind: NeuralFile, name: String?, info: CaptureInfo?) = setEffects(trackId) { l ->
        l.map { e ->
            if (kind == NeuralFile.Space) { if (e.type == EffectType.Convolution) e.copy(impulse = name) else e }
            else if (e.type != EffectType.Neural) e
            else if (kind == NeuralFile.Impulse) e.copy(impulse = name, values = e.values + (NeuralCabinet to if (name == null) 1f else 2f))
            else e.copy(capture = name, values = when (info?.includesCabinet) {
                true -> e.values + (NeuralCabinet to 0f)
                false -> if (e.values[NeuralCabinet] == 0f) e.values - NeuralCabinet else e.values
                null -> e.values
            })
        }
    }

    // --- Plug-ins from other makers ---------------------------------------------------------------

    /** Whether the list of those on this computer is shown, and if so whether it is to choose what plays the track. */
    var pluginList by mutableStateOf<Boolean?>(null)

    /** Puts one on the selected track, to play it if [plays]. */
    fun addPlugin(f: FoundPlugin, plays: Boolean) {
        val t = track ?: return
        if (!plays && t.freeHosted() == null) { message = "${t.name} has $MaxInserts plug-ins already."; return }
        val new = if (plays) t.playedBy(f.hosted) else t.withHosted(f.hosted)
        setTrack(null, t.id) { new }
        effect = (if (plays) new.player else new.effects.last())?.type; arpOpen = false; patchOpen = false; pane = Pane.Plugins
    }

    /** What a plug-in says it is set to. The steps that can be undone take it over, as it was not they that changed it. */
    private fun keepGuest(key: Guests.Key, f: (EffectSlot) -> EffectSlot) {
        fun Project.kept(): Project {
            val now = channels.find { it.id == key.channel }?.slotOf(key.type)?.takeIf { it.hosted != null } ?: return this
            val new = f(now)
            return if (new == now) this else updateTrack(key.channel) { t -> t.copy(effects = t.effects.map { if (it.type == key.type) new else it }) }
        }
        val new = project.kept()
        if (new === project) return
        project = new
        for (l in listOf(undo, redo)) l.indices.forEach { l[it] = l[it].kept() }
        if (synced) AudioController.sync(ridden())
        saveSoon()
    }

    // --- Effects ----------------------------------------------------------------------------------

    fun setEffects(trackId: Long, key: String? = null, f: (List<EffectSlot>) -> List<EffectSlot>) =
        setTrack(key, trackId) { it.copy(effects = f(it.effects)) }

    // --- Transport and recording --------------------------------------------------------------------

    private class LiveNote(val start: Double, val velocity: Float, val articulation: Articulation, val string: Int?, val expression: Expression, val lap: Int)
    private val held = HashMap<Pair<Long, Int>, LiveNote>()
    /** The start of what is kept. */
    private var recordFrom = 0.0
    /** What is kept while recording, if not everything. */
    private var punch: Punch? = null
    @Volatile private var latencyMs = 0.0  // last known: devices stop reporting it for a moment after an underrun
    private var recordKey = ""
    private var recordRegion: Long? = null
    private val settings = host.settings
    private var trackHeight by mutableFloatStateOf(settings.float("trackHeight", RowHeight.value).coerceIn(TrackHeights))
    /** How tall the tracks are in the arrangement. Automation needs room for its controls. */
    val lineHeight: Dp get() = (if (automating) max(trackHeight, RowHeight.value) else trackHeight).dp
    fun resizeTracks(to: Dp) { trackHeight = to.value.coerceIn(TrackHeights) }
    fun keepTrackHeight() { settings.put("trackHeight", trackHeight) }
    /** Whether MIDI recorded over a region, or round the cycle, makes takes. Otherwise it is added to the region. Audio always makes takes. */
    var midiTakes by mutableStateOf(settings.flag("midiTakes", false)); private set
    /** Whether the piano roll has rows only for the key of the song. */
    var onlyScale by mutableStateOf(settings.flag("onlyScale", false)); private set
    fun showOnlyScale(on: Boolean) { onlyScale = on; settings.put("onlyScale", on) }
    /** Whether it shows the notes of other tracks behind its own, and of which one if not all. */
    var ghosts by mutableStateOf(settings.flag("ghosts", false)); private set
    var ghostOf by mutableStateOf<Long?>(null); private set
    fun showGhosts(on: Boolean, of: Long? = null) { ghosts = on; ghostOf = of; settings.put("ghosts", on) }
    fun toggleMidiTakes() { midiTakes = !midiTakes; settings.put("midiTakes", midiTakes) }
    /** Notes recorded as takes, in song time, by pass of the cycle. Null while they go straight into a region. */
    private var passes: java.util.TreeMap<Int, MutableList<Note>>? = null
    /** The track they are played on. */
    private var passesOn: Long? = null
    /** Whether what is recorded includes what is played on the selected instrument. */
    private var noting = false
    /** Where recording into takes began, and on which tracks, for showing it as it goes on. */
    var takeFrom by mutableStateOf<Pair<Set<Long>, Double>?>(null); private set
    val takeTo get() = punch?.end ?: Double.MAX_VALUE

    fun toggleMetronome() { metronome = !metronome; clickNow() }
    fun setClick(f: (Click) -> Click) { click = f(click); if (!clickFile.save(click)) message = "This could not be saved."; AudioController.setClick(click); clickNow() }
    /** Whether the metronome is heard. [soon] if a recording is about to begin. */
    private fun clickNow(soon: Boolean = false) = AudioController.setMetronome(metronome && (!click.onlyRecording || soon || recording || performing || cellTake != null))
    /** How long is counted in before a beat. */
    private fun countIn(from: Double) = if (!countIn) 0.0 else click.countBars * project.bars.barLength(from)

    fun togglePlay() { if (live.playing) stop() else playFrom(live.beat) }
    /** Also when it is playing already. */
    fun playFrom(beat: Double) {
        val to = max(0.0, beat)
        if (live.playing && jam != null) { seek(to); return }
        if (triedAlone) endTry()
        hushed(); run++
        AudioController.play(to)
    }

    fun stop() {
        if (tried != null) { val alone = triedAlone; endTry(); if (alone) return }
        run++
        unlatch { true }
        endRinging()
        finishRides()
        finishHeldNotes()
        val recorded = passes; val on = passesOn; val at = heardBeat(); val take = take
        val turns = if (recording && noting) moved.toMap() else emptyMap()
        moved.clear()
        if (recorded == null) keepWheels(turns, at)
        recording = false; noting = false; passes = null; passesOn = null; takeFrom = null; recordCell = null
        if (take != null) finishTake(take) else { AudioController.stopTransport(); AudioController.hush(emptyMap()) }
        cellTake?.let { finishCell(it, at) }
        if (recorded != null && on != null) keepPasses(on, recorded, at, turns)
        endJam(at)
    }

    fun toStart() {
        run++
        finishRides()
        val to = if (project.loopOn && live.beat > project.loopStart + 0.01) project.loopStart else 0.0
        if (live.playing && !recording && !performing) { jam?.let { sendJam(it.restart(to, live.beat), to) }; AudioController.play(to) }
        else { if (recording || performing || cellTake != null) stop(); AudioController.seek(to) }
    }

    /** Moves the playhead to the nearest grid line, counted from the bar so odd meters stay on it. */
    fun seekNear(beat: Double, grid: Double) = seek(near(beat, grid))
    private fun near(beat: Double, grid: Double): Double {
        val b = max(0.0, beat); val bar = project.bars.down(b)
        return min(bar + snap(b - bar, grid), project.bars.barStart(project.bars.bar(b) + 1))
    }
    /** In an editor. A cell has a time of its own, where only the place to paste can be moved. */
    fun seekSheet(beat: Double, grid: Double) { if (cell == null) seekNear(beat, grid) else cellAt = min(near(beat, grid), region!!.length) }
    fun seek(beat: Double) {
        if (recording || performing || cellTake != null) return
        finishRides(); run++
        jam?.let { if (live.playing) sendJam(it.restart(project.bars.down(max(0.0, beat)), live.beat), max(0.0, beat)) }
        AudioController.seek(max(0.0, beat))
    }

    fun toggleRecord() {
        if (recording) { stop(); return }
        if (cellTake != null) { endCellTake(); return }
        endTry()
        val t = track ?: return
        if (busy) return
        if (!t.instrument.isTrack) { message = "Select a track to record on."; return }
        if (resting(t)) return
        if (cell != null && gridShown) { recordInCell(t); return }
        if (performing || jam != null) stop()
        val now = if (project.punchOn) project.punch(live.beat) else null
        if (project.punchOn && now == null) { message = "The punch range is outside the cycle, so there is nothing to record."; return }
        punch = now
        val from = now?.from ?: if (project.loopOn) project.loopStart else project.bars.down(max(0.0, live.beat))
        recordFrom = now?.start ?: from
        // What comes before a punch is as good as a count-in.
        val countIn = if (recordFrom - from < 0.01) countIn(from) else 0.0
        // Audio goes to every track that is armed, or else to the selected one. A selected instrument is recorded beside it.
        val audio = recordsAudio
        noting = t.instrument != Instrument.Audio
        val hush = HashMap<Int, Pair<Double, Double>>()
        audio.forEach { hush[it.slot] = if (now == null) Double.NEGATIVE_INFINITY to Double.POSITIVE_INFINITY else now.start to now.end }
        recordKey = "record${System.nanoTime()}"; forgetPlayed()
        recordRegion = null
        moved.clear()
        if (noting) {
            if (midiTakes && (project.loopOn || t.regions.any { it.end > recordFrom + 0.01 && it.start < takeTo })) {
                passes = java.util.TreeMap(); passesOn = t.id
                // What was played before would only be in the way of playing it better.
                hush[t.slot] = (if (now == null) Double.NEGATIVE_INFINITY else recordFrom) to takeTo
            }
            // A wheel that is already up is heard from the start, unless the song has it.
            wheels.forEach { (k, v) -> if (k.first == t.id && v != wheelRest(k.second) && t.regions.all { it.wheels.of(k.second).isEmpty() }) moved[k] = java.util.TreeMap(mapOf(live.laps to mutableListOf(AutomationPoint(recordFrom, v)))) }
        }
        AudioController.hush(hush)
        val into = audio.map { it.id } + listOfNotNull(passesOn)
        if (audio.isNotEmpty()) { startTake(audio, into.toSet(), from, countIn); return }
        if (into.isNotEmpty()) takeFrom = into.toSet() to recordFrom
        recording = true
        AudioController.play(from, countIn)
    }

    /** Makes takes of what was played. Passes without notes are not worth keeping. */
    private fun keepPasses(trackId: Long, passes: java.util.TreeMap<Int, MutableList<Note>>, stopped: Double, turns: Map<Pair<Long, Int>, java.util.TreeMap<Int, MutableList<AutomationPoint>>>) {
        // Wheels by themselves are not a take: they go with the notes there are.
        if (passes.isEmpty()) { keepWheels(turns, stopped); return }
        val to = punch?.end ?: if (project.loopOn) project.loopEnd else null
        val last = live.laps
        val takes = passes.map { (lap, notes) ->
            val length = (if (to == null) project.bars.up(notes.maxOf { it.end }) else if (lap == last) min(to, max(stopped, notes.maxOf { it.end })) else to) - recordFrom
            Performance(recordFrom, length, notes.map { it.copy(start = it.start - recordFrom) }, wheels = turns.filterKeys { it.first == trackId }.mapNotNull { (k, laps) ->
                val rest = wheelRest(k.second)
                // Left up when the cycle came round, it is up from the start of this pass.
                val before = laps.lowerEntry(lap)?.value?.last()?.value ?: rest
                val points = laps[lap].orEmpty().map { it.copy(beat = it.beat - recordFrom) }
                val all = (if (before != null && (points.firstOrNull()?.beat ?: 1.0) > 0.0) listOf(AutomationPoint(0.0, before)) + listOfNotNull(points.firstOrNull()?.copy(value = before)) else emptyList()) + points
                all.thinned().takeIf { l -> l.any { it.value != rest } }?.let { Wheel(k.second, it) }
            })
        }
        edit { it.addPerformances(trackId, takes) }
        showNewest(trackId)
    }

    /** Writes moves of wheels into the regions they were made over, or the cell. */
    private fun keepWheels(turns: Map<Pair<Long, Int>, java.util.TreeMap<Int, MutableList<AutomationPoint>>>, stopped: Double) {
        if (turns.isEmpty()) return
        val cell = recordCell?.let { id -> project.regionOf(id)?.let { r -> jam?.turns?.values?.flatten()?.lastOrNull { it.cell == id && it.at <= stopped }?.at?.let { r to it } } }
        val final = live.laps
        edit(recordKey) { p ->
            turns.entries.fold(p) { q, (k, laps) ->
                laps.entries.fold(q) { x, (lap, points) ->
                    val from = points.first().beat
                    val to = max(points.last().beat + MinNoteLength, min(takeTo, if (lap == final) stopped else if (project.loopOn) project.loopEnd else stopped))
                    if (cell == null) x.writeWheel(k.first, k.second, points.thinned(), from, to)
                    else {
                        val (r, began) = cell
                        // A piece for each time round the cell.
                        val first = ((from - began) / r.length).toInt(); val last = ((to - began) / r.length - 1e-6).toInt()
                        (first..last).fold(x) { y, i ->
                            val start = began + i * r.length; val a = max(from, start); val b = min(to, start + r.length)
                            if (b - a < 1e-6) y else y.updateRegion(r.id) { it.copy(wheels = it.wheels.written(k.second, a - start, b - start, points.thinned().cut(a, b))) }
                        }
                    }
                }
            }
        }
    }

    private fun showNewest(trackId: Long) { project.track(trackId)?.regions?.lastOrNull()?.let { regionId = it.id; notes = emptySet() } }

    // --- Audio input ----------------------------------------------------------------------------

    /** The files, by track, start on beat [from]. */
    private class AudioTake(val files: Map<Long, Pair<File, AudioInput>>, val from: Double, val punch: Punch?)
    private var take: AudioTake? = null

    /** Audio tracks that are recorded whichever is selected. */
    var armed by mutableStateOf(emptySet<Long>()); private set
    fun arm(id: Long, on: Boolean = id !in armed) { if (!on) armed -= id else if (!resting(project.track(id))) armed += id }
    /** What Record would record audio on. */
    val recordsAudio: List<Track> get() = project.tracks.filter { it.id in armed && it.instrument == Instrument.Audio && it.frozen == null }.ifEmpty { listOfNotNull(track?.takeIf { it.instrument == Instrument.Audio }) }

    /** Plays a track's input through its effects, or with null no input at all. Needs the microphone permission. */
    fun monitor(id: Long?, on: Boolean = true) {
        if (id != null && on && resting(project.track(id))) return
        monitored = if (id == null) emptySet() else if (on) monitored + id else monitored - id
        refreshInput()
    }
    private fun monitors() = project.tracks.filter { it.id in monitored }.associate { it.slot to it.input }
    private var openFor = emptyMap<Int, AudioInput>()
    private fun refreshInput() {
        val wanted = monitors()
        if (wanted == openFor) return
        openFor = wanted
        viewModelScope.launch {
            val on = wanted.isNotEmpty() || take != null || cellTake != null
            val open = AudioController.setInput(on, wanted, if (on) toOpen(wanted.values + take?.files?.values.orEmpty().map { it.second } + listOfNotNull(cellTake?.input)) else 1)
            if (wanted.isNotEmpty() && !open) { monitored = emptySet(); openFor = emptyMap(); message = "No audio input is available." }
        }
    }
    private suspend fun toOpen(inputs: Collection<AudioInput>) = inputs().toOpen(inputs)
    /** What there is to record from now. */
    suspend fun inputs(): Inputs = withContext(Dispatchers.IO) { host.inputs() }
    private suspend fun closeInput() { if (monitored.isEmpty()) AudioController.setInput(false, emptyMap(), 1) }

    private fun startTake(tracks: List<Track>, showing: Set<Long>, from: Double, countIn: Double) {
        val p = punch; val tempo = project.tempo
        val dir = audio.newRecording()
        // A little is kept from before the punch, for a crossfade, and after it, because the sound arrives late.
        val new = AudioTake(tracks.associate { t -> t.id to ((if (tracks.size == 1) dir else audio.newFile("${dir.name.removeSuffix(".wav")} ${t.name} ${t.slot + 1}")) to t.input) }, if (p == null) from else max(from, tempo.beat(max(0.0, tempo.seconds(p.start) - 0.5))), p)
        val until = if (p == null || project.loopOn) Double.MAX_VALUE else tempo.beat(tempo.seconds(p.end) + 1)
        busy = true
        clickNow(soon = true)
        viewModelScope.launch {
            val error = AudioController.startRecording(new.files.values.toMap(), toOpen(new.files.values.map { it.second } + monitors().values), from, countIn, new.from, until)
            busy = false
            if (error != null) {
                clickNow()
                AudioController.hush(emptyMap()); message = error; new.files.values.forEach { it.first.delete() }
                noting = false; passes = null; passesOn = null; moved.clear()
                closeInput(); return@launch
            }
            take = new
            takeFrom = showing to recordFrom
            recording = true
        }
    }

    /** Seconds by which what is played along with the song arrives after it. */
    private fun arrivesLate() = (latencyMs + AudioController.lateness + (stats?.inputLatencyMs ?: latencyMs)) / 1000

    private fun finishTake(done: AudioTake) {
        take = null
        busy = true
        // What is played arrives late by the way out and the way in; the clip skips that much.
        val late = arrivesLate()
        viewModelScope.launch {
            val error = AudioController.finishRecording()
            AudioController.hush(emptyMap())
            closeInput()
            busy = false
            if (error != null) message = error
            val takes = done.files.mapValues { (id, f) ->
                val (file, input) = f
                val seconds = (file.length() - 44) / 4.0 / (if (input.stereo) 2 else 1) / (stats?.sampleRate ?: com.riffforge.storage.LibraryRate) - late
                if (seconds < 0.1 || project.track(id) == null) emptyList()
                else if (done.punch != null) project.punchesOf(file.name, late, seconds, done.from, done.punch) else project.passesOf(file.name, late, seconds, done.from)
            }.filter { (id, l) -> l.isNotEmpty().also { if (!it) done.files.getValue(id).first.delete() } }
            if (takes.isEmpty()) {
                if (done.punch != null && error == null) message = "Nothing was recorded: playback stopped before the punch range."
                return@launch
            }
            edit { p -> takes.entries.fold(p) { q, (id, l) -> q.addPerformances(id, l) } }
            if (track?.instrument == Instrument.Audio) (trackId?.takeIf { it in takes } ?: takes.keys.first()).let { selectTrack(it); showNewest(it) }
            saveNow()
        }
    }

    // --- Live Loops ----------------------------------------------------------------------------

    /** Shows the grid in place of the arrangement. */
    var gridShown by mutableStateOf(false); private set
    fun showGrid(on: Boolean) {
        picked = null
        gridShown = on
        // Beside the song the editors show the song.
        if (!on && cell != null) selectRegion(track?.regions?.let { rs -> (rs.findLast { live.beat >= it.start && live.beat < it.end } ?: rs.firstOrNull())?.id })
    }
    /** The cell open in the editors, if any. */
    val cell get() = project.cellOf(regionId)
    /** What the editors show: a cell by itself, or everything on the track. */
    val sheet: List<Region> get() = if (cell != null) listOf(region!!) else track?.regions.orEmpty()
    private var cellAt by mutableDoubleStateOf(0.0)
    /** Where the editors are: in the song, or in the cell that is open. */
    val head = object : Playhead {
        private val turn get() = trackId?.let { jam?.now(it, live.beat) }?.takeIf { t -> t.cell == regionId && cell?.let { t.sounds(it, live.beat) } == true }
        override val playing get() = live.playing && (cell == null || turn != null)
        override val beat get() = if (cell == null) live.beat else turn?.takeIf { live.playing }?.let { (live.beat - it.at).mod(region!!.length) } ?: cellAt
    }

    /** What has been launched, until playback stops. */
    var jam by mutableStateOf<Jam?>(null); private set
    /** Whether what is launched will be kept in the song. */
    private var performingNow by mutableStateOf(false)
    var performing: Boolean get() = performingNow; private set(on) { performingNow = on; clickNow() }
    private var performFrom = 0.0
    /** The cell that notes are being recorded into. */
    private var recordCell: Long? = null
    /** How far ahead cells are written out for the engine. */
    private var written = 0.0
    private var idle = 0

    private fun sendJam(new: Jam?, at: Double = AudioController.position) {
        idle = 0
        if (new == null) { jam = null; AudioController.perform(null); return }
        val from = at - 8; val to = max(at, new.turns.values.maxOfOrNull { l -> l.last { !it.auto }.at } ?: 0.0) + Ahead
        val all = new.followed(project, at, to, recordCell)
        jam = all
        written = to
        AudioController.perform { it.performed(all, from, to) }
    }
    /** After an edit: what follows a cell may have changed. */
    private fun refollow(old: Project) {
        val j = jam ?: return
        if (project.scenes === old.scenes && project.tracks.all { t -> old.track(t.id)?.cells === t.cells }) return
        if (project.tracks.any { t -> t.id in j.turns && (t.cells.any { it.follow != null } || old.track(t.id)?.cells?.any { it.follow != null } == true) }) sendJam(j)
    }

    /** Called on every frame. */
    fun tick() {
        if (rides.isNotEmpty()) {
            if (!live.playing) finishRides()
            else rides.values.forEach { r -> if (r.lap != live.laps) { if (r.lap < live.laps && project.loopOn) turnRide(r, project.loopEnd, project.loopStart, live.laps) else r.lap = live.laps } }
        }
        val j = jam ?: return
        if (!live.playing) { if (++idle > 120 && !busy) stop(); return }  // the sound output went away
        idle = 0
        if (live.beat > written - Ahead / 2) sendJam(j)
    }

    private fun newJam() = Jam(luck = kotlin.random.Random.nextInt())
    /** The first beat that there is still time to prepare something for, or [more] seconds later. */
    private fun soon(more: Double = 0.0): Double {
        // Time to work out what comes next and hand it over. What other devices play goes out earlier still.
        val ready = 0.12 + (project.tracks.maxOfOrNull { it.midiOut.earlyMs } ?: 0) / 1000.0 + more
        return project.tempo.let { it.beat(it.seconds(AudioController.position) + ready) }
    }

    /** Launches cells by track, silences tracks given null, or with [song] returns them to their regions. */
    private fun launch(cells: Map<Long, Long?>, song: Boolean = false) {
        val what = cells.filter { (t, c) -> c == null || !resting(project.track(t)) }
        if (what.isEmpty()) return
        endTry()
        if (!live.playing && jam == null) {
            if (what.values.all { it == null }) return
            val at = project.bars.down(max(0.0, live.beat)); run++
            sendJam(what.entries.fold(newJam()) { j, (t, c) -> j.queue(t, at, c) }, at)
            AudioController.play(at)
            return
        }
        val soon = soon()
        val first = if (performing) performFrom else if (recording) recordFrom else 0.0
        val at = if (soon <= first) first else project.launchBeat(soon)
        sendJam(what.entries.fold(jam ?: newJam()) { j, (t, c) -> j.queue(t, at, c, song) })
    }

    /** Starts a cell, or stops it if it is playing, or changes its mind about whichever was to come next. */
    fun tapCell(track: Long, c: Cell) {
        val id = c.region.id; val now = AudioController.position
        val playing = jam?.now(track, now)?.takeIf { it.cell == id && it.sounds(c, now) } != null
        val next = jam?.next(track, now)
        if (next != null && (next.cell == id || playing)) sendJam(jam!!.cancel(track, now))
        else launch(mapOf(track to if (playing) null else id))
    }
    fun stopCells(track: Long) { if (jam != null || live.playing) launch(mapOf(track to null)) }
    fun stopAllCells() { jam?.let { j -> launch(j.turns.keys.filter { j.current(it, live.beat)?.song == false }.associateWith { null }) } }
    fun backToSong(track: Long) { if (jam?.turns?.containsKey(track) == true) launch(mapOf(track to null), true) }
    /** Tracks without a cell in the scene fall silent. */
    fun launchScene(scene: Long) = launch(project.tracks.associate { it.id to it.cell(scene)?.region?.id })

    /** Starts recording the performance into the song, playing from the playhead if need be, or finishes it. */
    fun togglePerforming() {
        if (performing) { stop(); return }
        if (recording || busy || cellTake != null) return
        endTry()
        if (live.playing) { performFrom = project.bars.down(max(0.0, live.beat)); performing = true; sendJam(jam ?: newJam()); return }
        performFrom = project.bars.down(max(0.0, live.beat))
        performing = true
        sendJam(newJam(), performFrom)
        AudioController.play(performFrom, countIn(performFrom))
    }

    private fun endJam(at: Double) {
        val j = jam ?: return
        val keep = performing
        performing = false
        sendJam(null)
        if (!keep) return
        // Nobody stops exactly on the line. What sounded was going to finish its bar.
        val to = project.bars.up(at - 0.5)
        if (to <= performFrom + 1e-6) return
        val before = project
        edit { it.keep(j, performFrom, to) }
        if (project !== before) { message = "The performance is in the Tracks area."; showGrid(false) }
    }

    private fun recordInCell(t: Track) {
        val c = cell ?: return
        if (!t.instrument.hasNotes) { recordHere(t.id, c.scene, (c.region.length / project.bars.barLength(0.0)).roundToInt().coerceAtLeast(1)); return }
        if (performing) { message = "Finish recording the performance first."; return }
        punch = null
        recordKey = "record${System.nanoTime()}"; forgetPlayed()
        val now = jam?.now(t.id, live.beat)
        if (live.playing && now?.cell == c.region.id) { recordCell = c.region.id; recordFrom = now.at; noting = true; recording = true; return }
        if (live.playing) stop()
        recordCell = c.region.id
        recordFrom = project.bars.down(max(0.0, live.beat))
        noting = true
        recording = true
        sendJam(newJam().queue(t.id, recordFrom, c.region.id), recordFrom)
        AudioController.play(recordFrom, countIn(recordFrom))
    }

    /** An audio cell being recorded, over whole bars from beat [from], [to] when it has been said how many. */
    data class CellTake(val track: Long, val scene: Long, val file: File, val input: AudioInput, val from: Double, val to: Double?, val loop: Boolean, val follow: Follow?) {
        fun at(t: Long, s: Long) = t == track && s == scene
    }
    private var cellTakeNow by mutableStateOf<CellTake?>(null)
    var cellTake: CellTake? get() = cellTakeNow; private set(c) { cellTakeNow = c; clickNow() }

    /**
     * Records into the cell of a scene for so many [bars], or null for until it is tapped again. When it is full, the cell goes
     * on playing. An instrument is recorded round and round instead, one layer over the other.
     */
    fun recordHere(trackId: Long, scene: Long, bars: Int?) {
        val t = project.track(trackId) ?: return
        if (resting(t) || busy) return
        if (performing) { message = "Finish recording the performance first."; return }
        if (recording || cellTake != null) { message = "Something is being recorded already."; return }
        if (t.instrument.hasNotes) {
            edit { it.newCell(t.id, scene, RegionKind.Midi, bars ?: 4) }
            openCell(t.id, scene)
            recordInCell(t)
            return
        }
        if (t.instrument != Instrument.Audio) return
        val was = t.cell(scene); val file = audio.newRecording(); val p = project
        busy = true
        clickNow(soon = true)
        viewModelScope.launch {
            val playing = AudioController.isPlaying
            var from = p.bars.down(max(0.0, live.beat))
            fun end(from: Double) = bars?.let { from + it * p.bars.barLength(from) }
            if (!playing) sendJam(newJam().queue(t.id, from, null), from)
            val error = AudioController.recordAlong(mapOf(file to t.input), toOpen(listOf(t.input) + monitors().values), if (playing) 0.0 else countIn(from)) {
                if (playing) from = p.launchBeat(soon(0.1))
                from to (end(from)?.let(::heardBy) ?: Double.MAX_VALUE)
            }
            busy = false
            if (error != null) { clickNow(); message = error; file.delete(); if (!playing) sendJam(null); closeInput(); return@launch }
            val new = CellTake(t.id, scene, file, t.input, from, end(from), was?.loop ?: true, was?.follow)
            cellTake = new
            if (playing) sendJam((jam ?: newJam()).queue(t.id, from, null))
            follow(new)
        }
    }
    /** The beat at which the last of what is played until [beat] has arrived. */
    private fun heardBy(beat: Double) = project.tempo.let { it.beat(it.seconds(beat) + arrivesLate() + 0.02) }

    /** Ends a recording into a cell at the next bar, or takes it back if it has not begun. */
    fun endCellTake() {
        val c = cellTake ?: return
        if (AudioController.position < c.from) {
            cellTake = null
            AudioController.recordUntil(0.0)
            jam?.let { sendJam(it.cancel(c.track, AudioController.position)) }
            viewModelScope.launch { AudioController.endRecordAlong(); closeInput(); c.file.delete() }
            return
        }
        val bar = project.bars.barLength(c.from)
        val to = c.from + max(1, ceil((soon(Lead) - c.from) / bar - 1e-6).toInt()) * bar
        if (c.to == null || to < c.to - 1e-6) { cellTake = c.copy(to = to); AudioController.recordUntil(heardBy(to)) }
    }

    /**
     * Sees a recording into a cell to its end. The cell is to be heard from the very moment it is full, when its file is not finished:
     * so it begins with a copy of what there was a little before.
     */
    private suspend fun follow(begun: CellTake) {
        var early: File? = null; var tried = false
        try {
            while (true) {
                val c = cellTake?.takeIf { it.file == begun.file } ?: break  // stopped or taken back
                val to = c.to
                if (to != null) {
                    val tempo = project.tempo; val at = tempo.seconds(AudioController.position)
                    if (!tried && at > tempo.seconds(to) - Lead) {
                        tried = true
                        val late = arrivesLate()
                        val file = if (tempo.seconds(to) - tempo.seconds(c.from) > 2 * Lead + 0.5 + late) withContext(Dispatchers.IO) { audio.soFar(c.file) } else null
                        if (file != null && cellTake?.file == c.file && jam != null) {
                            early = file
                            AudioController.alsoLoad(file.name)
                            val cell = Cell(c.scene, Region(EarlyCell, 0.0, to - c.from, clip = AudioClip(file.name, late)), c.loop)
                            sendJam(jam!!.let { it.copy(early = it.early + (EarlyCell to EarlyStart(cell, Double.MAX_VALUE))) }.queue(c.track, to, EarlyCell))
                        }
                    }
                    if (AudioController.position > heardBy(to)) { finishCell(c, null); break }
                }
                delay(10)
            }
            if (early != null) delay(5000)
        } finally { early?.let { AudioController.letGo(it.name); it.delete() } }  // also when the screen closes
    }

    /** Puts what was recorded into its cell, and plays it, unless everything was [stopped] on a beat. */
    private fun finishCell(c: CellTake, stopped: Double?) {
        cellTake = null
        val late = arrivesLate()
        busy = true
        viewModelScope.launch {
            val error = AudioController.endRecordAlong()
            closeInput()
            busy = false
            if (error != null) message = error
            val bar = project.bars.barLength(c.from)
            val length = if (stopped == null) c.to!! - c.from else min(ceil((stopped - c.from) / bar - 0.1) * bar, c.to?.let { it - c.from } ?: Double.MAX_VALUE)
            if (length < bar - 1e-6 || project.track(c.track) == null || project.scenes.none { it.id == c.scene } || c.file.length() < 4844) {
                c.file.delete()
                if (error == null) message = "Nothing was recorded: playback stopped too soon."
                return@launch
            }
            edit { it.putCell(c.track, c.scene, Region(0, 0.0, length, clip = AudioClip(c.file.name, late)), c.loop, c.follow) }
            openCell(c.track, c.scene)
            saveNow()
            val id = project.track(c.track)?.cell(c.scene)?.region?.id ?: return@launch
            if (stopped != null || jam == null) return@launch
            for (i in 0 until 100) { if (AudioController.isLoaded(c.file.name)) break; delay(10) }
            val j = jam ?: return@launch
            // Unless something else has been asked for meanwhile.
            if (EarlyCell in j.early) sendJam(j.finished(EarlyCell, id, soon()))
            else if (j.next(c.track, live.beat) == null) sendJam(j.queue(c.track, project.launchBeat(soon()), id))
        }
    }

    var cellClipboard by mutableStateOf<Cell?>(null); private set
    fun copyCell(c: Cell) { cellClipboard = c }
    fun pasteCell(track: Long, scene: Long) { cellClipboard?.let { c -> edit { it.putCell(track, scene, c.region, c.loop, c.follow) }; openCell(track, scene) } }
    fun newCell(track: Long, scene: Long, kind: RegionKind) { edit { it.newCell(track, scene, kind) }; openCell(track, scene) }
    private fun openCell(track: Long, scene: Long) { project.track(track)?.cell(scene)?.let { selectRegion(it.region.id) } }
    fun regionToCell(region: Long, track: Long, scene: Long) { edit { it.regionToCell(region, track, scene) }; openCell(track, scene) }
    /** To the first free cell of its track, adding a scene if there is none. */
    fun regionToGrid() {
        val r = region ?: return; val t = track ?: return
        val free = project.scenes.find { t.cell(it.id) == null }
        if (free == null && project.scenes.size >= MaxScenes) { message = "All $MaxScenes scenes have a cell on this track."; return }
        edit { p -> (if (free == null) p.addScene() else p).let { it.regionToCell(r.id, t.id, (free ?: it.scenes.last()).id) } }
        project.track(t.id)?.cells?.lastOrNull()?.let { c -> message = "Copied to ${project.scenes.find { it.id == c.scene }?.name} in Live Loops." }
    }
    /** Puts one time round of a cell into the song at the playhead's bar, in place of what is there. */
    fun cellToSong(track: Long, c: Cell) {
        val at = project.bars.down(max(0.0, live.beat))
        edit { it.keep(Jam().queue(track, at, c.region.id), at, at + c.region.length) }
        message = "Copied to bar ${project.bars.bar(at) + 1} of the song."
    }

    // --- What was just played ---------------------------------------------------------------------

    private val played = JustPlayed()
    /** Tells one time of playing from another. */
    private var run = 0
    /** Whether something was played that is in no recording. */
    var canKeep by mutableStateOf(false); private set
    private fun forgetPlayed() { played.clear(); canKeep = false }

    /** Puts what was played last, without recording, on its track, or with the grid open into a new cell. */
    fun keepPlayed() {
        if (recording || busy || cellTake != null) { message = "This is being recorded already."; return }
        val kept = played.last(project, live.beat, heardBeat(), System.nanoTime() / 1e9)
        forgetPlayed()
        val t = kept?.let { project.track(it.track) }
        if (kept == null || t == null) { message = "Nothing has been played since the last recording."; return }
        if (resting(t)) return
        if (gridShown) {
            val free = project.scenes.find { t.cell(it.id) == null }
            if (free == null && project.scenes.size >= MaxScenes) { message = "All $MaxScenes scenes have a cell on this track."; return }
            val one = kept.takes.last()
            // From the bar that it begins in.
            val skip = one.notes.minOf { it.start }.let { project.bars.down(one.start + it) - one.start }
            edit { p ->
                val q = if (free == null) p.addScene() else p; val scene = (free ?: q.scenes.last()).id
                q.putCell(t.id, scene, Region(0, 0.0, one.length - skip, one.notes.map { it.copy(start = it.start - skip) }, wheels = one.wheels.map { w -> w.copy(points = w.points.cut(skip, one.length)) }))
            }
            selectTrack(t.id)
            project.track(t.id)?.cells?.maxByOrNull { it.region.id }?.let { c -> regionId = c.region.id; message = "Kept in ${project.scenes.find { it.id == c.scene }?.name}." }
            return
        }
        edit { it.addPerformances(t.id, kept.takes) }
        selectTrack(t.id); showNewest(t.id)
        message = "Kept from bar ${project.bars.bar(kept.takes[0].start) + 1}" + if (kept.takes.size > 1) ", with a take for each of ${kept.takes.size} passes." else "."
    }

    // --- MIDI keyboards --------------------------------------------------------------------------

    @Volatile private var bent: Track? = null
    private val midiDown = java.util.concurrent.ConcurrentHashMap<Int, Track>()
    /** Sounds the note straight from the MIDI thread; only the bookkeeping waits for the main one. */
    fun keyDown(pitch: Int, velocity: Int) {
        track?.takeIf { it.instrument.hasNotes }?.let { t ->
            midiDown[pitch] = t
            val n = liveNote(t, pitch, velocity / 127f, articulation, null)
            val at = heardBeat()
            sound(t, n)
            val now = System.nanoTime()
            viewModelScope.launch { remember(t, n, at, false, now) }
        }
    }
    fun keyUp(pitch: Int) {
        midiDown.remove(pitch)?.let { t ->
            lift(t, pitch)
            val at = heardBeat(); val now = System.nanoTime()
            viewModelScope.launch { release(t, pitch, at, now) }
        }
    }
    private val midi = MidiInputs(host, on = ::keyDown, off = ::keyUp, wheel = { number, value ->
        // A bend goes back to the middle on the track it began on, even if another has been chosen since.
        val t = if (number == BendWheel) bent ?: track else track
        t?.takeIf { it.instrument.hasNotes && (it.instrument == Instrument.ExternalMidi || number in PlayedWheels) }?.let {
            if (number == BendWheel) bent = if (value == 0f) null else t
            AudioController.wheel(t.slot, number, value, t.bendRange)
            val at = heardBeat(); val now = System.nanoTime()
            viewModelScope.launch { rememberWheel(t, number, value, at, now) }
        }
    }, take = learn::take, clock = clockIn::feed)
    val midiDevices get() = midi.devices

    /** Where the wheels were last left, by track and number, whether on the screen or on a keyboard. */
    val wheels = mutableStateMapOf<Pair<Long, Int>, Float>()
    /** Moves of wheels being recorded, in song time, by pass of the cycle. */
    private val moved = HashMap<Pair<Long, Int>, java.util.TreeMap<Int, MutableList<AutomationPoint>>>()
    fun turnWheel(t: Track, number: Int, value: Float) {
        AudioController.wheel(t.slot, number, value, t.bendRange)
        rememberWheel(t, number, value, heardBeat())
    }
    private fun rememberWheel(t: Track, number: Int, value: Float, at: Double, now: Long = System.nanoTime()) {
        wheels[t.id to number] = value
        if (!recording) played.turn(JustPlayed.Turn(t.id, number, value, run.takeIf { AudioController.isPlaying }, max(0, lapAt(at)), at, now / 1e9))
        if (!recording || !noting || at > takeTo || (passesOn != null && passesOn != t.id)) return
        // What is done during the count-in is where it starts.
        moved.getOrPut(t.id to number) { java.util.TreeMap() }.getOrPut(max(0, lapAt(at))) { mutableListOf() }.let { l ->
            l.move(max(recordFrom, at), value)
        }
    }
    var showWheels by mutableStateOf<Boolean?>(null)
    /** Edits a wheel of the region that is open. */
    fun setWheel(number: Int, points: List<AutomationPoint>, key: String? = null) { regionId?.let { r -> edit(key) { it.setWheel(r, number, points) } } }
    /** Which lane is under the piano roll: a wheel, or null for velocity. */
    var wheelLane by mutableStateOf<Int?>(null)

    /** Players respond to what they hear, which is behind the engine by the output latency and that of plug-ins. */
    private fun heardBeat() = AudioController.position.let { it - (latencyMs + AudioController.lateness) / 60000.0 * project.tempo.bpm(it) }

    fun noteOn(t: Track, pitch: Int, velocity: Float, a: Articulation, string: Int? = null, recordString: Boolean = true) {
        val n = liveNote(t, pitch, velocity, a, string)
        sound(t, n)
        remember(t, n, heardBeat(), recordString)
    }

    private fun liveNote(t: Track, pitch: Int, velocity: Float, a: Articulation, string: Int?) =
        Note(0, 0.0, 1.0, pitch, velocity, if (t.instrument.isStringed) a else Articulation.Open, string, if (t.instrument.isStringed) expression.written else Expression())
    private fun sound(t: Track, n: Note) {
        if (resting(t)) return
        // An arpeggiator has to be told which keys are down.
        if (n.expression.letRing && project.track(t.id)?.arping == null) ringing[t.slot to n.pitch] = false else ringing -= t.slot to n.pitch
        if (latched(t)) latches.getOrPut(t.id) { t to Latch() }.second.press(n.pitch).forEach { AudioController.noteOff(t.slot, it) }
        AudioController.noteOn(t.slot, n.pitch, n.velocity, n.articulation, if (t.instrument.isStringed) n.liveTechnique() else Technique())
    }
    private fun remember(t: Track, n: Note, at: Double, withString: Boolean, now: Long = System.nanoTime()) {
        if (!recording && project.track(t.id)?.let { it.frozen == null && it.instrument.hasNotes } == true) {
            played.down(JustPlayed.Key(t.id, if (withString) n else n.copy(string = null), run.takeIf { AudioController.isPlaying }, max(0, lapAt(at)), at, now / 1e9))
            canKeep = true
        }
        if (recording && noting) held[t.id to n.pitch] = LiveNote(at, n.velocity, n.articulation, n.string.takeIf { withString }, n.expression, lapAt(at))
    }

    /** Which pass of the cycle a moment just gone belongs to: the count changes once a frame, and notes come at any time. */
    private fun lapAt(beat: Double): Int {
        val half = (project.loopEnd - project.loopStart) / 2
        return live.laps + if (!project.loopOn || !live.playing) 0 else if (beat < live.beat - half) 1 else if (beat > live.beat + half) -1 else 0
    }

    /** The trill that is set for playing by hand. An arpeggiator has its own idea of what to do with held notes. */
    fun liveTrill(t: Track) = if (project.track(t.id)?.arping != null) 0 else expression.trill

    /** A note going up and down until it is stopped. It is recorded as one note that trills. */
    inner class Trill internal constructor(private val t: Track, private val low: Int, private val job: Job) {
        fun stop() {
            synchronized(trillLock) { job.cancel() }
            AudioController.noteOff(t.slot, low + by)
            noteOff(t, low)
        }
        internal var by = 0
    }
    private val trillLock = Any()
    /** Trills from [low] up by [by] semitones. If the string is [ringing], the upper note is hammered on at once. */
    fun trill(t: Track, low: Int, by: Int, a: Articulation, string: Int, ringing: Boolean): Trill {
        val first = liveNote(t, low, 0.9f, a, string)
        remember(t, first.copy(articulation = if (ringing) Articulation.Legato else a, expression = first.expression.copy(trill = by)), heardBeat(), true)
        fun play(high: Boolean, n: Note) {
            AudioController.noteOn(t.slot, if (high) low + by else low, n.velocity, n.articulation, n.liveTechnique())
            AudioController.noteOff(t.slot, if (high) low else low + by)
        }
        val next = first.copy(articulation = Articulation.Legato, expression = Expression())
        play(ringing, if (ringing) next else first)
        val job = viewModelScope.launch(Dispatchers.Default) {
            var high = ringing
            var due = System.nanoTime()
            while (true) {
                // Read each time, so a change of speed is heard at once. Kept to the clock, so that it stays even.
                due += (1e9 / expression.trillSpeed.coerceIn(TrillSpeeds)).toLong()
                delay(((due - System.nanoTime()) / 1_000_000).coerceAtLeast(1))
                high = !high
                synchronized(trillLock) { if (coroutineContext[Job]?.isActive != false) play(high, next) }
            }
        }
        return Trill(t, low, job).also { it.by = by }
    }

    fun noteOff(t: Track, pitch: Int) {
        lift(t, pitch)
        release(t, pitch, heardBeat())
    }
    private fun release(t: Track, pitch: Int, at: Double, now: Long = System.nanoTime()) { played.up(t.id, pitch, at, now / 1e9); held.remove(t.id to pitch)?.let { if (recording) commit(t.id, pitch, it, at) } }

    private fun finishHeldNotes() {
        if (recording) held.forEach { (k, n) -> commit(k.first, k.second, n) }
        held.clear()
    }

    private fun commit(track: Long, pitch: Int, n: LiveNote, now: Double = heardBeat()) {
        if (n.start < recordFrom - 0.25) return  // played during the count-in
        recordCell?.let { id ->
            val r = project.regionOf(id) ?: return
            val began = jam?.turns?.get(track)?.lastOrNull { it.cell == id }?.at ?: return
            // Played a moment before the loop came round, a note belongs to its first beat.
            val at = (max(began, n.start) - began).mod(r.length).let { if (it > r.length - 0.1) 0.0 else it }
            edit(recordKey) { it.addNote(track, Note(0, at, max(MinNoteLength, min(now - n.start, r.length - at)), pitch, n.velocity, n.articulation, n.string, n.expression), id) }
            lastEditAt = Long.MAX_VALUE / 2
            return
        }
        val start = max(recordFrom, n.start)
        if (start > takeTo - MinNoteLength) return
        val end = min(takeTo, if (now < start) project.loopEnd else now)  // the cycle wrapped while the note was held
        passes?.let { all ->
            if (track != passesOn) return@let
            all.getOrPut(n.lap) { mutableListOf() } += Note(0, start, max(MinNoteLength, end - start), pitch, n.velocity, n.articulation, n.string, n.expression)
            return
        }
        val firstNew = project.nextId
        edit(recordKey) {
            it.addNote(track, Note(0, start, max(MinNoteLength, end - start), pitch, n.velocity, n.articulation, n.string, n.expression), recordRegion, Double.MAX_VALUE)
        }
        lastEditAt = Long.MAX_VALUE / 2  // a whole take is one undo step, however long the pauses
        project.track(track)?.regions?.find { r -> r.notes.any { it.id >= firstNew } }?.let { recordRegion = it.id; regionId = it.id }
    }

    override fun onCleared() { nearby.cancel(); part(); hushed(); midi.close(); AudioController.perform(null); AudioController.setRate(1.0); saveNow() }

    private companion object { const val MaxMidiBytes = 16 shl 20; const val Ahead = 256.0
        /** Seconds before the end of a recording into a cell at which it is prepared for playing. */
        const val Lead = 0.35
        /** Stands for a cell that is not in the project yet. */
        const val EarlyCell = -7L
    }
}
