package com.riffforge.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.riffforge.model.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/** Where [MidiSetup] is kept. */
class MidiSetupFile(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true }
    fun load(): MidiSetup = runCatching { json.decodeFromString<MidiSetup>(file.readText()) }.getOrDefault(MidiSetup())
    fun save(s: MidiSetup) = try { file.writeText(json.encodeToString(s)); true } catch (_: IOException) { false }
}

/**
 * Assigns the knobs and buttons of MIDI controllers, and does what they say. While it is [on], whatever is touched on the
 * screen is chosen instead of moved, and gets the next thing that moves on a controller.
 */
class MidiLearn(private val vm: DawViewModel, private val scope: CoroutineScope, private val file: MidiSetupFile) {
    var setup by mutableStateOf(file.load()); private set
    fun change(f: (MidiSetup) -> MidiSetup) { setup = f(setup); if (!file.save(setup)) vm.message = "Your MIDI settings could not be saved."; refresh() }

    var on by mutableStateOf(false); private set
    var target by mutableStateOf<MidiTarget?>(null); private set
    /** What was learned last. */
    var learned by mutableStateOf<MidiLink?>(null); private set
    @Volatile private var listening = false
    fun listen(yes: Boolean) { on = yes; listening = yes; target = null; learned = null }

    /** Takes a touch while learning. Returns whether it did, and so nothing else should. */
    fun choose(t: MidiTarget): Boolean {
        if (!on) return false
        target = t; learned = null
        return true
    }

    /** All that apply now. A project's own come before those of the settings. */
    val links: List<MidiLink> get() = vm.project.midi + setup.links.filter { l -> vm.project.midi.none { it.source == l.source } }
    @Volatile private var bySource = emptyMap<MidiSource, MidiLink>()
    /** After the project or the settings have changed. */
    fun refresh() { bySource = links.associateBy { it.source } }

    private fun learn(source: MidiSource) {
        val t = target ?: return
        target = null
        // Whatever it did before, in this project or in all of them, it does no more.
        if (t.does.everywhere) { if (vm.project.midi.any { it.source == source }) vm.edit { p -> p.copy(midi = p.midi.filter { it.source != source }) }; change { it.copy(links = it.links.learn(source, t)) } }
        else vm.edit { it.copy(midi = it.midi.learn(source, t)) }
        learned = links.find { it.target == t }
    }
    fun update(l: MidiLink, f: (MidiLink) -> MidiLink) = put(l) { all -> all.map { if (it == l) f(it) else it } }
    fun forget(l: MidiLink) = put(l) { it - l }
    private fun put(l: MidiLink, f: (List<MidiLink>) -> List<MidiLink>) { if (l.target.does.everywhere) change { it.copy(links = f(it.links)) } else vm.edit { it.copy(midi = f(it.midi)) } }

    // --- From the controller ---------------------------------------------------------------------------

    private val waiting = ConcurrentHashMap<MidiSource, Int>()

    /** On a MIDI thread. Returns whether the message was for this. */
    fun take(source: MidiSource, value: Int): Boolean {
        if (listening) { if (source.kind == MidiKind.Control || value > 0) scope.launch { learn(source) }; return true }
        val l = bySource[source] ?: return false
        // Of a knob on its way only the latest place counts. Presses and steps count one by one.
        if (l.target.does.turns && l.turning == Turning.Absolute) { if (waiting.put(source, value) == null) scope.launch { waiting.remove(source)?.let { v -> bySource[source]?.let { move(it, v) } } } }
        else scope.launch { bySource[source]?.let { if (it.target.does.turns) move(it, value) else press(it, value) } }
        return true
    }

    /** Where a knob was last, and what it set. */
    private class Knob(var place: Float, var set: Float?)
    private val knobs = HashMap<MidiSource, Knob>()
    private val touches = HashMap<MidiTarget, Job>()
    private var gesture = 0

    private fun move(l: MidiLink, value: Int) {
        val t = l.target
        val channel = if (t.does == MidiDoes.Control) vm.project.track(t.id) ?: return else null
        if (!vm.project.has(t)) return
        val c = control(t.control, channel)
        val now = when (t.does) {
            MidiDoes.StackGain -> vm.project.stack(t.id)!!.let { s -> gainToFader(vm.project.sum(s)?.gain ?: s.gain) }
            MidiDoes.GroupGain -> gainToFader(vm.project.group(t.id)!!.gain)
            else -> c.norm(vm.shown(channel!!, t.control))
        }
        val to = if (l.turning != Turning.Absolute) l.step(now, value) else l.place(value).also { place ->
            val k = knobs[l.source]
            // Until it has come to where the control is, it would make it jump.
            val holds = !setup.pickUp || abs(place - now) < 0.03f || k != null && ((k.place - now) * (place - now) <= 0 || k.set.let { it != null && abs(it - now) < 0.01f })
            knobs[l.source] = Knob(place, place.takeIf { holds })
            if (!holds) return
        }
        if (touches[t]?.also { it.cancel() } == null) { gesture++; if (channel != null) vm.touchControl(channel, t.control, true) }
        val key = "midi$gesture.${t.does}${t.id}.${t.effect}.${t.number}."
        when (t.does) {
            MidiDoes.StackGain -> vm.setStackGain(vm.project.stack(t.id)!!, faderToGain(to))
            MidiDoes.GroupGain -> vm.setGroupGain(vm.project.group(t.id)!!, faderToGain(to))
            else -> vm.setControl(channel!!, t.control, c.value(to), key)
        }
        // No knob says when it is let go.
        touches[t] = scope.launch {
            delay(LetGo)
            touches -= t
            if (channel != null) vm.project.track(t.id)?.let { vm.touchControl(it, t.control, false) }
        }
    }

    private val down = HashSet<MidiSource>()
    private fun press(l: MidiLink, value: Int) {
        val on = if (l.source.kind == MidiKind.Note) value > 0 else value >= 64
        if (!on) { down -= l.source; return }
        if (down.add(l.source) && vm.project.has(l.target)) vm.press(l.target)
    }

    private companion object { const val LetGo = 500L }
}

/** What a control is called, for people. */
fun Project.nameOf(t: MidiTarget): String {
    val name = track(t.id)?.name ?: "a deleted track"
    return when (t.does) {
        MidiDoes.Control -> if (t.effect != null && track(t.id)?.effects?.none { it.type == t.effect } == true) "$name: ${t.effect.label}" else "$name: ${control(t.control, track(t.id)).name}"
        MidiDoes.Mute -> "Mute $name"; MidiDoes.Solo -> "Solo $name"; MidiDoes.Arm -> "Arm $name"; MidiDoes.StopTrack -> "Stop $name"
        MidiDoes.StackGain -> "${stack(t.id)?.name}: Volume"; MidiDoes.StackMute -> "Mute ${stack(t.id)?.name}"; MidiDoes.StackSolo -> "Solo ${stack(t.id)?.name}"
        MidiDoes.GroupGain -> "${group(t.id)?.name}: Volume"; MidiDoes.GroupMute -> "Mute ${group(t.id)?.name}"; MidiDoes.GroupSolo -> "Solo ${group(t.id)?.name}"
        MidiDoes.Cell -> "$name, ${scenes.find { it.id == t.number.toLong() }?.name}"
        MidiDoes.Scene -> "Launch ${scenes.find { it.id == t.number.toLong() }?.name}"
        MidiDoes.StopCells -> "Stop all cells"; MidiDoes.Play -> "Play and stop"; MidiDoes.Stop -> "Stop"; MidiDoes.Record -> "Record"; MidiDoes.ToStart -> "Go to start"
        MidiDoes.Cycle -> "Cycle"; MidiDoes.Click -> "Metronome"; MidiDoes.Perform -> "Record performance"; MidiDoes.Keep -> "Keep what was just played"
    }
}
