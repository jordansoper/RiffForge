package com.riffforge.model

import kotlinx.serialization.Serializable

/*
 * Track stacks. A stack's tracks stand next to each other in the project, each naming its stack. A folder
 * stack only scales, mutes and solos them, worked out by [mixed] before the engine sees them. A summing
 * stack plays them into a bus of its own, whose fader, plug-ins and automation are the stack's.
 */

/** The names are saved in projects. */
enum class StackKind(val label: String, val about: String) {
    Folder("Folder Stack", "One fader, mute and solo for the group. Each track keeps its own output."),
    Summing("Summing Stack", "The tracks are mixed into one channel, with plug-ins and automation for them all."),
}

/** [bus] is the slot of a summing stack's bus, whose level and mute it uses; a folder stack has its own. */
@Serializable
data class Stack(
    val id: Long, val name: String, val bus: Int? = null, val open: Boolean = true,
    val gain: Float = 1f, val muted: Boolean = false, val soloed: Boolean = false,
    /** Of a folder. A summing stack has that of its bus. */
    val color: Int? = null,
) { val kind get() = if (bus == null) StackKind.Folder else StackKind.Summing }

fun Project.stack(id: Long?) = stacks.find { it.id == id }
fun Project.stackOf(t: Track) = stack(t.stack)
fun Project.members(s: Stack) = tracks.filter { it.stack == s.id }
/** The bus of a summing stack. */
fun Project.sum(s: Stack) = buses.find { it.slot == s.bus }
/** Buses that are not part of a stack. */
val Project.freeBuses get() = buses.filter { b -> stacks.none { it.bus == b.slot } }

/** A line of the arrangement or mixer: a stack's main track, or a track. */
data class Line(val stack: Stack?, val track: Track?, val inside: Boolean = false) { val id get() = track?.id ?: stack!!.id }

/** Tracks from top to bottom, each stack above its own. A summing stack's main track is its bus. */
fun Project.lines(): List<Line> = units().flatMap { u ->
    val s = stackOf(u[0])
    if (s == null) u.map { Line(null, it) } else listOf(Line(s, sum(s))) + if (s.open) u.map { Line(null, it, true) } else emptyList()
}

/** Stacks whole, and the other tracks one by one. */
private fun Project.units(): List<List<Track>> = tracks.groupBy { it.stack ?: -it.id }.values.toList()

/** The tracks as the engine should play them, with what their folder stacks do applied. */
fun Project.mixed(): Project {
    if (stacks.isEmpty()) return this
    return copy(tracks = tracks.map { t ->
        val s = stackOf(t) ?: return@map t
        val gain = if (s.bus == null) s.gain else 1f
        // Its bus alone would silence a sum, but not what its tracks send elsewhere or play on other devices.
        val muted = s.muted || sum(s)?.muted == true
        if (gain == 1f && !muted && !s.soloed) t
        else t.copy(
            gain = t.gain * gain, muted = t.muted || muted, soloed = t.soloed || s.soloed,
            automation = if (gain == 1f) t.automation else t.automation.map { a -> if (a.target == (null to VolumeParam)) a.copy(points = a.points.map { it.copy(value = it.value * gain) }) else a },
        )
    })
}

/** Groups tracks where the first of them stands. A summing stack needs a free bus; without one this returns null. */
fun Project.addStack(ids: Set<Long>, kind: StackKind, name: String? = null): Project? {
    val chosen = tracks.filter { it.id in ids }
    if (chosen.isEmpty()) return null
    val title = name ?: generateSequence(1) { it + 1 }.map { if (kind == StackKind.Folder) "Folder $it" else "Sum $it" }.first { n -> stacks.none { it.name == n } }
    val id = nextId
    val at = units().takeWhile { u -> u.none { it.id in ids } }.flatten().size
    val rest = tracks.filter { it.id !in ids }
    val grouped = copy(
        tracks = rest.take(at) + chosen.map { it.copy(stack = id) } + rest.drop(at), stacks = stacks + Stack(id, title), nextId = nextId + 1,
    ).tidyStacks()
    return if (kind == StackKind.Folder) grouped else grouped.convertStack(id, kind)
}

/** Null if there is no bus left for a summing stack. */
fun Project.convertStack(id: Long, kind: StackKind): Project? {
    val s = stack(id) ?: return this
    if (s.kind == kind) return this
    if (kind == StackKind.Folder) {
        val sum = sum(s)
        return copy(stacks = stacks.map { if (it.id == id) it.copy(bus = null, gain = sum?.gain ?: 1f, muted = sum?.muted == true) else it })
            .let { p -> if (sum == null) p else p.deleteTrack(sum.id) }
    }
    if (buses.size >= MaxBuses) return null
    val with = addBus(s.name); val bus = with.buses.last().copy(gain = s.gain, muted = s.muted)
    return with.copy(
        buses = with.buses.dropLast(1) + bus, stacks = stacks.map { if (it.id == id) it.copy(bus = bus.slot, gain = 1f, muted = false) else it },
        // Tracks that already go to another bus keep going there.
        tracks = tracks.map { if (it.stack == id && it.output == null && it.instrument != Instrument.ExternalMidi) it.copy(output = bus.slot) else it },
    )
}

/** Puts a track at the end of a stack, or with null takes it out, to stand below. */
fun Project.moveToStack(trackId: Long, stackId: Long?): Project {
    val t = tracks.find { it.id == trackId } ?: return this
    if (t.stack == stackId) return this
    val from = stackOf(t); val to = stack(stackId)
    val plain = t.output == null || t.output == from?.bus
    val moved = t.copy(stack = to?.id, output = if (plain && t.instrument != Instrument.ExternalMidi) to?.bus else t.output)
    val rest = tracks.filter { it.id != trackId }
    val after = rest.indexOfLast { it.stack == (to?.id ?: from?.id) }.let { if (it < 0) tracks.indexOf(t) - 1 else it }
    return copy(tracks = rest.take(after + 1) + moved + rest.drop(after + 1)).tidyStacks()
}

/** Makes [ids] the tracks of a stack. New ones go to its end, and those left out stand below it. */
fun Project.setMembers(stackId: Long, ids: Set<Long>): Project {
    val s = stack(stackId) ?: return this
    val before = members(s).map { it.id }
    val wanted = tracks.map { it.id }.filter { it in ids }
    if (wanted.isEmpty()) return this
    val with = wanted.filter { it !in before }.fold(this) { p, id -> p.moveToStack(id, stackId) }
    // From the bottom up, as each is put right under the stack.
    return before.filter { it !in ids }.asReversed().fold(with) { p, id -> p.moveToStack(id, null) }
}

/** Moves a track within its stack, or a whole stack or lone track among the others. */
fun Project.moveLine(id: Long, by: Int): Project {
    fun <T> List<T>.moved(i: Int): List<T> = (i + by).let { j -> if (i < 0 || j !in indices) this else toMutableList().apply { add(j, removeAt(i)) } }
    val units = units()
    val inside = tracks.find { it.id == id }?.takeIf { it.stack != null }
    return copy(tracks = (if (inside != null) units.map { u -> u.moved(u.indexOf(inside)) } else units.moved(units.indexOfFirst { u -> if (u[0].stack == null) u[0].id == id else u[0].stack == id })).flatten())
}

/**
 * Puts a track or stack where it was dropped: above line [at] of [lines], or below them all. A track dropped among those
 * of a stack joins it. Right below its own stack it stays in, unless it was the last one there already.
 */
fun Project.dropLine(id: Long, at: Int): Project {
    val lines = lines(); val below = lines.getOrNull(at); val above = lines.getOrNull(at - 1)
    val line = lines.find { it.id == id } ?: return this
    if (below?.id == id || above?.id == id && line.track?.stack == null) return this
    fun first(l: Line?) = if (l == null) -1 else if (l.stack != null) tracks.indexOfFirst { it.stack == l.stack.id } else tracks.indexOf(l.track)
    fun put(p: Project, moving: Set<Long>, before: Long?): Project {
        val (some, rest) = p.tracks.partition { it.id in moving }
        val i = rest.indexOfFirst { it.id == before }.let { if (it < 0) rest.size else it }
        return p.copy(tracks = rest.take(i) + some + rest.drop(i))
    }
    if (line.stack != null) {
        val own = members(line.stack).map { it.id }.toSet()
        // Not into another stack, but below it.
        val from = if (below?.inside == true) lines.drop(at).firstOrNull { !it.inside } else below
        return if (from?.id == id) this else put(this, own, tracks.getOrNull(first(from))?.id)
    }
    val t = line.track!!
    val into = if (below?.inside == true) below.track!!.stack else t.stack.takeIf { it != null && above?.inside == true && above.track!!.stack == it && above.id != id }
    val moved = if (into == t.stack) this else moveToStack(id, into)
    val before = if (into != null && below?.inside != true) tracks.getOrNull(tracks.indexOfLast { it.stack == into } + 1)?.id else tracks.getOrNull(first(below))?.id
    return put(moved, setOf(id), before).tidyStacks()
}

/** Dissolves a stack. Its tracks stay, at the level they were heard at in a folder; a sum's plug-ins are lost. */
fun Project.flattenStack(id: Long): Project {
    val s = stack(id) ?: return this
    val folder = if (s.bus == null) this else convertStack(id, StackKind.Folder)!!
    val one = folder.copy(stacks = listOf(folder.stack(id)!!)).mixed()
    return folder.copy(tracks = one.tracks.map { t -> if (t.stack != id) t else t.copy(stack = null, gain = t.gain.coerceAtMost(MaxGain)) }, stacks = folder.stacks.filter { it.id != id })
}

/** The top of every fader, +3 dB. */
const val MaxGain = 1.4125f

fun Project.deleteStack(id: Long): Project = stack(id)?.let { s -> members(s).fold(this) { p, t -> p.deleteTrack(t.id) } } ?: this

fun Project.updateStack(id: Long, f: (Stack) -> Stack) = copy(stacks = stacks.map { if (it.id == id) f(it) else it })

/** A name, level or mute goes to the bus if there is one. */
fun Project.renameStack(id: Long, name: String) = stack(id)?.let { s -> updateStack(id) { it.copy(name = name) }.copy(buses = buses.map { if (it.slot == s.bus) it.copy(name = name) else it }) } ?: this

/** Drops stacks without tracks, with their buses. A stack whose bus was deleted becomes a folder. */
internal fun Project.tidyStacks(): Project {
    if (stacks.isEmpty()) return this
    val gone = stacks.filter { s -> tracks.none { it.stack == s.id } }
    val p = copy(stacks = (stacks - gone.toSet()).map { s -> if (s.bus != null && buses.none { it.slot == s.bus }) s.copy(bus = null) else s })
    return gone.mapNotNull { s -> buses.find { it.slot == s.bus } }.fold(p) { q, b -> q.deleteTrack(b.id) }
}
