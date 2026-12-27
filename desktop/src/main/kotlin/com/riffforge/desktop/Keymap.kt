package com.riffforge.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.*
import com.riffforge.platform.Settings
import com.riffforge.platform.onMac

/** A key and what is held with it. [command] is ⌘ on a Mac and Ctrl elsewhere. */
internal data class Chord(val key: Key, val command: Boolean = false, val shift: Boolean = false, val alt: Boolean = false) {
    override fun toString() = buildString {
        if (onMac) { if (alt) append('⌥'); if (shift) append('⇧'); if (command) append('⌘') } else { if (command) append("Ctrl+"); if (alt) append("Alt+"); if (shift) append("Shift+") }
        append(Names[key] ?: java.awt.event.KeyEvent.getKeyText(key.nativeKeyCode))
    }
    fun saved() = "${if (command) "c" else ""}${if (shift) "s" else ""}${if (alt) "a" else ""}:${key.keyCode}"

    companion object {
        private val Names = mapOf(
            Key.Spacebar to "Space", Key.Enter to "Enter", Key.NumPadEnter to "Keypad Enter", Key.MoveHome to "Home", Key.MoveEnd to "End", Key.Delete to "Delete", Key.Backspace to "Backspace", Key.Tab to "Tab",
            Key.Comma to ",", Key.Period to ".", Key.Semicolon to ";", Key.Apostrophe to "'", Key.Slash to "/", Key.Backslash to "\\", Key.LeftBracket to "[", Key.RightBracket to "]", Key.Minus to "-", Key.Equals to "=", Key.Grave to "`",
            Key.DirectionUp to "Up", Key.DirectionDown to "Down", Key.DirectionLeft to "Left", Key.DirectionRight to "Right",
        )
        fun read(s: String): Chord? = s.split(':').takeIf { it.size == 2 }?.let { (held, key) -> key.toLongOrNull()?.let { Chord(Key(it), 'c' in held, 's' in held, 'a' in held) } }
        fun of(e: KeyEvent) = Chord(e.key, if (onMac) e.isMetaPressed else e.isCtrlPressed, e.isShiftPressed, e.isAltPressed)
        val Held = setOf(Key.ShiftLeft, Key.ShiftRight, Key.CtrlLeft, Key.CtrlRight, Key.AltLeft, Key.AltRight, Key.MetaLeft, Key.MetaRight, Key.CapsLock, Key.Function)
    }
}

private fun plain(a: Key, b: Key? = null, c: Key? = null) = listOfNotNull(a, b, c).map { Chord(it) }
private fun command(key: Key, shift: Boolean = false) = listOf(Chord(key, command = true, shift = shift))

/** What a key can do, and Logic's key for it where it has one. The names are saved: never rename them. */
internal enum class Command(val group: String, val label: String, val usual: List<Chord>) {
    Play("Playing", "Play or stop", plain(Key.Spacebar)),
    ToStart("Playing", "Back to the start", plain(Key.Enter, Key.NumPadEnter, Key.MoveHome)),
    Record("Playing", "Record", plain(Key.R)),
    Keep("Playing", "Keep what was just played", listOf(Chord(Key.R, shift = true))),
    Cycle("Playing", "Cycle on or off", plain(Key.C)),
    Metronome("Playing", "Metronome", plain(Key.K)),
    BarBack("Playing", "A bar back", plain(Key.Comma)),
    BarForward("Playing", "A bar forward", plain(Key.Period)),
    Typing("Playing", "Musical typing keyboard", command(Key.K)),
    Undo("Editing", "Undo", command(Key.Z)),
    Redo("Editing", "Redo", command(Key.Z, shift = true) + command(Key.Y)),
    Cut("Editing", "Cut", command(Key.X)),
    Copy("Editing", "Copy", command(Key.C)),
    Paste("Editing", "Paste", command(Key.V)),
    Duplicate("Editing", "Duplicate", command(Key.D)),
    SelectAll("Editing", "Select all", command(Key.A)),
    Split("Editing", "Split at the playhead", command(Key.T)),
    Merge("Editing", "Merge regions or join notes", command(Key.J)),
    Delete("Editing", "Delete", plain(Key.Delete, Key.Backspace)),
    Up("Editing", "Transpose up", listOf(Chord(Key.DirectionUp, alt = true))),
    Down("Editing", "Transpose down", listOf(Chord(Key.DirectionDown, alt = true))),
    OctaveUp("Editing", "Transpose up an octave", listOf(Chord(Key.DirectionUp, shift = true, alt = true))),
    OctaveDown("Editing", "Transpose down an octave", listOf(Chord(Key.DirectionDown, shift = true, alt = true))),
    Save("Editing", "Save now", command(Key.S)),
    Editor("Pages and tools", "Editor", plain(Key.One)),
    Chords("Pages and tools", "Chords or Beats", plain(Key.Two)),
    Tab("Pages and tools", "Tab", plain(Key.Three)),
    PlayPage("Pages and tools", "Play", plain(Key.Four)),
    Mixer("Pages and tools", "Mixer", plain(Key.Five)),
    Plugins("Pages and tools", "Plug-ins", plain(Key.Six)),
    Pencil("Pages and tools", "Pencil", plain(Key.P)),
    Pointer("Pages and tools", "Pointer", plain(Key.T)),
    Eraser("Pages and tools", "Eraser", plain(Key.E)),
    Scissors("Pages and tools", "Scissors", plain(Key.I)),
    Loops("Pages and tools", "Loop library", plain(Key.O)),
}

/** What the mouse does, which cannot be changed. */
internal val MouseList = listOf(
    "Right click" to "Options, as holding a finger does", "Wheel" to "Scroll; sideways with Shift", "${if (onMac) "⌘" else "Ctrl+"}wheel" to "Zoom", "Alt+wheel" to "Height of the tracks", "Alt+click with the scissors" to "Cut into equal parts",
)

/** Which control does the same as a command, by its description. Not made until it is needed, as [Command] uses this file while it is made. */
private val Controls by lazy { mapOf(
    "Play" to Command.Play, "Stop" to Command.Play, "Go to start" to Command.ToStart, "Record" to Command.Record, "Keep what was just played" to Command.Keep, "Cycle" to Command.Cycle, "Metronome" to Command.Metronome,
    "Undo" to Command.Undo, "Redo" to Command.Redo, "Editor page" to Command.Editor, "Chords page" to Command.Chords, "Beats page" to Command.Chords, "Tab page" to Command.Tab, "Play page" to Command.PlayPage, "Mixer page" to Command.Mixer, "Plug-ins page" to Command.Plugins,
    "Draw tool" to Command.Pencil, "Select tool" to Command.Pointer, "Erase tool" to Command.Eraser, "Scissors" to Command.Scissors,
) }

/** Which keys do what: the usual ones and, in the settings, the player's own. */
internal class Keymap(private val settings: Settings) {
    /** Only what was changed. An empty list is a command without a key. */
    private var own by mutableStateOf(Command.entries.mapNotNull { c -> settings.text(c.saved, "-").takeIf { it != "-" }?.let { s -> c to s.split(' ').mapNotNull(Chord::read) } }.toMap())
    private val Command.saved get() = "key.$name"

    fun chords(c: Command): List<Chord> = own[c] ?: c.usual
    fun text(c: Command) = chords(c).joinToString(" or ").ifEmpty { "None" }
    /** The first key for what the control with this description does. */
    fun forControl(description: String): String? = Controls[description]?.let { chords(it).firstOrNull()?.toString() }
    fun changed(c: Command) = c in own
    val anyChanged get() = own.isNotEmpty()
    fun find(chord: Chord): Command? = Command.entries.find { chord in chords(it) }

    private fun put(c: Command, l: List<Chord>) {
        if (l == c.usual) { own = own - c; settings.put(c.saved, "-") } else { own = own + (c to l); settings.put(c.saved, l.joinToString(" ") { it.saved() }) }
    }
    /** Gives a command one key and takes it from whatever had it, which is returned. */
    fun set(c: Command, chord: Chord): Command? {
        val had = take(chord, c).firstOrNull()
        put(c, listOf(chord))
        return had
    }
    fun clear(c: Command) = put(c, emptyList())
    /** Back to the usual keys, even where another command has them now. */
    fun reset(c: Command) { c.usual.forEach { take(it, c) }; put(c, c.usual) }
    fun resetAll() = Command.entries.forEach { put(it, it.usual) }
    private fun take(chord: Chord, but: Command) = Command.entries.filter { it != but && chord in chords(it) }.onEach { put(it, chords(it) - chord) }
}
