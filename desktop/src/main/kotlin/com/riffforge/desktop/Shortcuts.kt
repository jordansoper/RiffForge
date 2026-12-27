package com.riffforge.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.*
import com.riffforge.platform.backs
import com.riffforge.platform.onMac
import com.riffforge.ui.DawViewModel
import com.riffforge.ui.LoopDesk
import com.riffforge.ui.Pane
import com.riffforge.ui.Tool

/** The keyboard of the computer: commands, as [map] has them, and notes while [piano] is on. */
internal class Shortcuts(private val vm: DawViewModel, val map: Keymap) {
    /** Whether the user is in a text field. */
    var typing = false
        set(on) { field = on; if (on) letGo() }
    /** Whether the piano is shown and the letters play it. */
    var piano by mutableStateOf(false); private set
    var lowest by mutableIntStateOf(48); private set
    var velocity by mutableIntStateOf(100); private set
    /** What each key, or the mouse, began, as the octave may have changed since. */
    private val held = mutableStateMapOf<Any, Int>()
    /** The notes that are down. */
    val down get() = held.values.toSet()

    /** Whether the shortcuts are shown, which command waits for a new key, and what came of the last. */
    var page by mutableStateOf(false)
    var asking by mutableStateOf<Command?>(null)
    var said by mutableStateOf<String?>(null)
    fun showPage() { letGo(); asking = null; said = null; page = true }

    private fun letGo() { held.values.toList().forEach(vm::keyUp); held.clear() }
    fun togglePiano() { letGo(); piano = !piano }
    fun octave(by: Int) { lowest = (lowest + 12 * by).coerceIn(0, 108) }
    fun louder(by: Int) { velocity = (velocity + by).coerceIn(10, 127) }
    /** Begins a note, counted from the lowest. [by] is the key or the mouse. */
    fun strike(by: Any, step: Int) { if (by !in held && lowest + step <= 127) { held[by] = lowest + step; vm.keyDown(lowest + step, velocity) } }
    fun lift(by: Any) = held.remove(by)?.let { vm.keyUp(it); true } == true

    /** Before anything in the window sees the key, or else Space would press the button that was last clicked. */
    fun first(e: KeyEvent): Boolean {
        if (e.type == KeyEventType.KeyUp) return lift(e.key)
        if (e.type != KeyEventType.KeyDown) return false
        asking?.let { ask(it, e); return true }
        if (typing || page) return false
        if (if (onMac) e.isCtrlPressed else e.isMetaPressed) return false
        val chord = Chord.of(e)
        if (piano && chord == Chord(e.key) && play(e.key)) return true
        run(map.find(chord) ?: return false)
        return true
    }

    private fun ask(c: Command, e: KeyEvent) {
        if (e.key in Chord.Held) return
        asking = null
        if (e.key == Key.Escape) return
        if (if (onMac) e.isCtrlPressed else e.isMetaPressed) { said = "Shortcuts with ${if (onMac) "Control" else "the Windows key"} are left to the system."; return }
        val had = map.set(c, Chord.of(e))
        said = "${c.label} is now ${map.text(c)}." + if (had != null) " It was ${had.label}, which ${if (map.chords(had).isEmpty()) "has no shortcut now" else "keeps ${map.text(had)}"}." else ""
    }

    fun run(c: Command) {
        when (c) {
            Command.Play -> vm.togglePlay()
            Command.ToStart -> vm.toStart()
            Command.Record -> vm.toggleRecord()
            Command.Keep -> vm.keepPlayed()
            Command.Cycle -> vm.edit { it.copy(loopOn = !it.loopOn) }
            Command.Metronome -> vm.toggleMetronome()
            Command.BarBack -> vm.seek(vm.project.bars.run { barStart((bar(vm.live.beat + 1e-6) - 1).coerceAtLeast(0)) })
            Command.BarForward -> vm.seek(vm.project.bars.run { barStart(bar(vm.live.beat + 1e-6) + 1) })
            Command.Typing -> togglePiano()
            Command.Undo -> vm.undo()
            Command.Redo -> vm.redo()
            Command.Cut -> if (editing) { vm.cutNotes(); copiedNotes = true } else if (vm.chosen.isNotEmpty()) { vm.cutRegion(); copiedNotes = false }
            Command.Copy -> if (editing) { vm.copyNotes(); copiedNotes = true } else if (vm.chosen.isNotEmpty()) { vm.copyRegion(); copiedNotes = false }
            Command.Paste -> if (copiedNotes && vm.region != null) vm.paste() else vm.track?.let { vm.pasteRegion(it, vm.project.bars.down(vm.live.beat)) }
            Command.Duplicate -> if (editing) vm.duplicateNotes() else if (vm.chosen.isNotEmpty()) vm.duplicateRegion()
            Command.SelectAll -> if (vm.notes.isNotEmpty() || vm.tool == Tool.Select && vm.picked == null && vm.region?.notes?.isNotEmpty() == true) vm.selectNotes { true } else vm.pickAll()
            Command.Split -> if (editing) vm.splitNotes() else vm.splitRegion()
            Command.Merge -> if (editing) vm.joinNotes() else vm.mergeRegions()
            Command.Delete -> delete()
            Command.Up -> transpose(1)
            Command.Down -> transpose(-1)
            Command.OctaveUp -> transpose(12)
            Command.OctaveDown -> transpose(-12)
            Command.Save -> vm.saveNow()
            Command.Editor -> show(Pane.Roll)
            Command.Chords -> show(Pane.Chords)
            Command.Tab -> show(Pane.Tab)
            Command.PlayPage -> show(Pane.Play)
            Command.Mixer -> show(Pane.Mixer)
            Command.Plugins -> show(Pane.Plugins)
            Command.Pencil -> { vm.stopCutting(); vm.tool = Tool.Draw }
            Command.Pointer -> { vm.stopCutting(); vm.tool = Tool.Select }
            Command.Eraser -> { vm.stopCutting(); vm.tool = Tool.Erase }
            Command.Scissors -> vm.toggleScissors()
            Command.Loops -> vm.loops = LoopDesk()
        }
    }
    private fun show(p: Pane) { vm.pane = p; vm.tracksShown = false }
    private fun transpose(by: Int) {
        if (editing) { val n = vm.region?.notes.orEmpty().filter { it.id in vm.notes }; if (n.all { it.pitch + by in 0..127 }) vm.changeNotes { it.copy(pitch = it.pitch + by) } } else vm.transposeRegions(by)
    }

    /** After everything in the window has had its turn, so that Escape closes a dialog first. */
    fun last(e: KeyEvent): Boolean {
        if (e.type != KeyEventType.KeyDown || e.key != Key.Escape) return false
        val back = backs.lastOrNull()
        if (back != null) back() else if (vm.notes.isNotEmpty()) vm.notes = emptySet() else return false
        return true
    }

    /** Whether commands are for notes rather than regions. */
    private val editing get() = vm.notes.isNotEmpty() && vm.picked == null

    /** What was copied last, notes or regions. */
    private var copiedNotes = false

    private fun delete() { if (editing) vm.deleteChosenNotes() else if (vm.chosen.isNotEmpty()) { vm.deleteRegion(); if (vm.picked != null) vm.stopPicking() } }

    private fun play(key: Key): Boolean {
        when (key) {
            Key.Z -> octave(-1)
            Key.X -> octave(1)
            Key.C -> louder(-10)
            Key.V -> louder(10)
            else -> { val at = PianoKeys.indexOf(key); if (at < 0) return false; strike(key, at) }  // the key repeats while it is down
        }
        return true
    }

    private companion object {
        /** As they lie on a piano: the home row is white, and the one above it black. */
        val PianoKeys = listOf(Key.A, Key.W, Key.S, Key.E, Key.D, Key.F, Key.T, Key.G, Key.Y, Key.H, Key.U, Key.J, Key.K, Key.O, Key.L, Key.P, Key.Semicolon, Key.Apostrophe)
    }
}
