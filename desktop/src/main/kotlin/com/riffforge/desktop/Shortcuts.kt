package com.riffforge.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.*
import com.riffforge.platform.backs
import com.riffforge.platform.onMac
import com.riffforge.ui.DawViewModel
import com.riffforge.ui.Pane
import com.riffforge.ui.Tool

internal val Command = if (onMac) "⌘" else "Ctrl+"

/** What the settings show. Logic's keys where it has one. */
internal val ShortcutList = listOf(
    "Space" to "Play or stop", "Enter" to "Back to the start", "R" to "Record", "C" to "Cycle on or off", "K" to "Metronome", ", and ." to "A bar back or forward",
    "${Command}Z" to "Undo", if (onMac) "⇧⌘Z" to "Redo" else "Ctrl+Y or Ctrl+Shift+Z" to "Redo",
    "${Command}X, C, V" to "Cut, copy, paste", "${Command}D" to "Duplicate", "${Command}A" to "Select all", "Delete" to "Delete", "Alt+Up or Down" to "Transpose, with Shift by an octave",
    "${Command}S" to "Save now", "${Command}K" to "Musical typing", "1 to 5" to "Editor, Tab, Play, Mixer, Plug-ins", "P, T, E" to "Pencil, pointer and eraser",
    "Right click" to "Options, as holding a finger does", "Wheel" to "Scroll; sideways with Shift", "${Command}wheel" to "Zoom", "Alt+wheel" to "Height of the tracks",
)

/** The keyboard of the computer: commands, and notes while [piano] is on. */
internal class Shortcuts(private val vm: DawViewModel) {
    /** Whether the user is in a text field. */
    var typing = false
        set(on) { field = on; if (on) letGo() }
    var piano by mutableStateOf(false); private set
    var lowest by mutableIntStateOf(48); private set
    var velocity by mutableIntStateOf(100); private set
    /** What each key began, as the octave may have changed since. */
    private val held = HashMap<Key, Int>()

    private fun letGo() { held.values.forEach(vm::keyUp); held.clear() }

    /** Before anything in the window sees the key, or else Space would press the button that was last clicked. */
    fun first(e: KeyEvent): Boolean {
        if (e.type == KeyEventType.KeyUp) return held.remove(e.key)?.let { vm.keyUp(it); true } == true
        if (e.type != KeyEventType.KeyDown || typing) return false
        val command = if (onMac) e.isMetaPressed else e.isCtrlPressed
        if (command) return command(e.key, e.isShiftPressed)
        if (if (onMac) e.isCtrlPressed else e.isMetaPressed) return false
        if (e.isAltPressed) {
            val by = when (e.key) { Key.DirectionUp -> 1; Key.DirectionDown -> -1; else -> return false } * if (e.isShiftPressed) 12 else 1
            if (editing) { val n = vm.region?.notes.orEmpty().filter { it.id in vm.notes }; if (n.all { it.pitch + by in 0..127 }) vm.changeNotes { it.copy(pitch = it.pitch + by) } } else vm.transposeRegions(by)
            return true
        }
        if (piano && play(e.key)) return true
        when (e.key) {
            Key.Spacebar -> vm.togglePlay()
            Key.Enter, Key.NumPadEnter, Key.MoveHome -> vm.toStart()
            Key.R -> vm.toggleRecord()
            Key.C -> vm.edit { it.copy(loopOn = !it.loopOn) }
            Key.K -> vm.toggleMetronome()
            Key.Comma -> vm.seek(vm.project.bars.run { barStart((bar(vm.live.beat + 1e-6) - 1).coerceAtLeast(0)) })
            Key.Period -> vm.seek(vm.project.bars.run { barStart(bar(vm.live.beat + 1e-6) + 1) })
            Key.Delete, Key.Backspace -> delete()
            Key.One, Key.Two, Key.Three, Key.Four, Key.Five -> { vm.pane = Pane.entries[numbers.indexOf(e.key)]; vm.tracksShown = false }
            Key.P -> vm.tool = Tool.Draw
            Key.T -> vm.tool = Tool.Select
            Key.E -> vm.tool = Tool.Erase
            else -> return false
        }
        return true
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

    private fun command(key: Key, shift: Boolean): Boolean {
        when (key) {
            Key.Z -> if (shift) vm.redo() else vm.undo()
            Key.Y -> vm.redo()
            Key.X -> if (editing) { vm.cutNotes(); copiedNotes = true } else if (vm.chosen.isNotEmpty()) { vm.cutRegion(); copiedNotes = false }
            Key.C -> if (editing) { vm.copyNotes(); copiedNotes = true } else if (vm.chosen.isNotEmpty()) { vm.copyRegion(); copiedNotes = false }
            Key.V -> if (copiedNotes && vm.region != null) vm.paste() else vm.track?.let { vm.pasteRegion(it, vm.project.bars.down(vm.live.beat)) }
            Key.D -> if (editing) vm.duplicateNotes() else if (vm.chosen.isNotEmpty()) vm.duplicateRegion()
            Key.A -> if (vm.notes.isNotEmpty() || vm.tool == Tool.Select && vm.picked == null && vm.region?.notes?.isNotEmpty() == true) vm.selectNotes { true } else vm.pickAll()
            Key.S -> vm.saveNow()
            Key.K -> { letGo(); piano = !piano }
            else -> return false
        }
        return true
    }
    /** What was copied last, notes or regions. */
    private var copiedNotes = false

    private fun delete() { if (editing) vm.deleteChosenNotes() else if (vm.chosen.isNotEmpty()) { vm.deleteRegion(); if (vm.picked != null) vm.stopPicking() } }

    private fun play(key: Key): Boolean {
        val at = PianoKeys.indexOf(key)
        if (at < 0) {
            when (key) {
                Key.Z -> lowest = (lowest - 12).coerceAtLeast(0)
                Key.X -> lowest = (lowest + 12).coerceAtMost(108)
                Key.C -> velocity = (velocity - 10).coerceAtLeast(10)
                Key.V -> velocity = (velocity + 10).coerceAtMost(127)
                else -> return false
            }
            return true
        }
        if (key !in held && lowest + at <= 127) { held[key] = lowest + at; vm.keyDown(lowest + at, velocity) }  // the key repeats while it is down
        return true
    }

    private companion object {
        val numbers = listOf(Key.One, Key.Two, Key.Three, Key.Four, Key.Five)
        /** As they lie on a piano: the home row is white, and the one above it black. */
        val PianoKeys = listOf(Key.A, Key.W, Key.S, Key.E, Key.D, Key.F, Key.T, Key.G, Key.Y, Key.H, Key.U, Key.J, Key.K, Key.O, Key.L, Key.P, Key.Semicolon, Key.Apostrophe)
    }
}
