package com.riffforge.model

import kotlinx.serialization.Serializable

/*
 * What the knobs, faders and buttons of a MIDI controller do. An assignment is learned: something is touched on
 * the screen, then moved on the controller. Those of a project's own controls are kept in the project, and
 * those that mean the same in every project with the app's settings.
 */

/** Names are saved. */
enum class MidiKind { Control, Note }
/** A knob or button of a controller. [channel] counts from 0. */
@Serializable data class MidiSource(val kind: MidiKind, val channel: Int, val number: Int) {
    val label get() = "${if (kind == MidiKind.Note) "Note ${noteName(number)}" else "CC $number"}, ch ${channel + 1}"
}

/** Names are saved. [turns] if it has a range, and is not a button. [everywhere] if it is not of one project. */
enum class MidiDoes(val turns: Boolean = false, val everywhere: Boolean = false) {
    Control(true), StackGain(true), GroupGain(true),
    Mute, Solo, Arm, StackMute, StackSolo, GroupMute, GroupSolo,
    Cell, Scene, StopTrack,
    StopCells(everywhere = true), Play(everywhere = true), Stop(everywhere = true), Record(everywhere = true), ToStart(everywhere = true), Cycle(everywhere = true), Click(everywhere = true), Perform(everywhere = true), Keep(everywhere = true),
}

/** [id] is a channel, stack or group. [number] is a parameter of [effect] or of the channel, or a scene. */
@Serializable data class MidiTarget(val does: MidiDoes, val id: Long = 0, val effect: EffectType? = null, val number: Int = 0) {
    companion object { fun control(channel: Long, target: Pair<EffectType?, Int>) = MidiTarget(MidiDoes.Control, channel, target.first, target.second) }
    val control get() = effect to number
}

/** What a knob sends. Names are saved. */
enum class Turning(val label: String, val about: String) {
    Absolute("Fader or knob", "Sends where it stands, from 0 to 127."),
    Twos("Endless, 1 / 127", "Sends steps: 1 up, 127 down."),
    Offset("Endless, 65 / 63", "Sends steps: 65 up, 63 down."),
    Signed("Endless, 1 / 65", "Sends steps: 1 up, 65 down.");

    /** How far a knob was turned by what it sent. */
    fun steps(value: Int) = when (this) {
        Absolute -> 0
        Twos -> if (value < 64) value else value - 128
        Offset -> value - 64
        Signed -> if (value < 64) value else 64 - value
    }
}

/** The whole way of a knob goes from [from] to [to], each from 0 to 1 of the way of the control. [from] can be the higher one. */
@Serializable data class MidiLink(val source: MidiSource, val target: MidiTarget, val from: Float = 0f, val to: Float = 1f, val turning: Turning = Turning.Absolute) {
    fun place(value: Int) = from + (to - from) * value / 127f
    /** Where a control goes from [now] by a step of an endless knob. Once round is most of its way. */
    fun step(now: Float, value: Int): Float = (now + turning.steps(value) / 100f * (to - from)).coerceIn(minOf(from, to), maxOf(from, to))
}

/** With one more. Something can have only one knob, and a knob does only one thing. */
fun List<MidiLink>.learn(source: MidiSource, target: MidiTarget): List<MidiLink> {
    val old = find { it.target == target }
    return filter { it.source != source && it.target != target } + (old?.copy(source = source) ?: MidiLink(source, target))
}

/** Whether there still is what it moves. */
fun Project.has(t: MidiTarget): Boolean = when (t.does) {
    MidiDoes.Control -> track(t.id)?.let { c -> t.effect == null || c.effects.any { it.type == t.effect } } == true
    MidiDoes.Mute, MidiDoes.Solo, MidiDoes.Arm, MidiDoes.StopTrack -> track(t.id) != null
    MidiDoes.StackGain, MidiDoes.StackMute, MidiDoes.StackSolo -> stack(t.id) != null
    MidiDoes.GroupGain, MidiDoes.GroupMute, MidiDoes.GroupSolo -> group(t.id) != null
    MidiDoes.Cell -> track(t.id) != null && scenes.any { it.id == t.number.toLong() }
    MidiDoes.Scene -> scenes.any { it.id == t.number.toLong() }
    else -> true
}

/** Drops assignments of what is gone. An insert that was taken out may come back, so those stay. */
internal fun Project.tidyMidi(): Project = if (midi.isEmpty()) this else midi.filter { l -> has(l.target) || l.target.effect != null && track(l.target.id) != null }.let { if (it.size == midi.size) this else copy(midi = it) }

/** MIDI settings that are the same in every project: [links], whether a knob waits until it reaches [pickUp] what is set, and clocks. */
@Serializable data class MidiSetup(val links: List<MidiLink> = emptyList(), val pickUp: Boolean = false, val clockTo: Set<String> = emptySet(), val followClock: Boolean = false)
