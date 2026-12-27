package com.riffforge.model

import kotlinx.serialization.Serializable

/*
 * Channel groups. The members of a group are linked: what is done to one is done to all, by as much. A group
 * can have a fader of its own as well, a VCA, which scales whatever its members are set to without moving
 * them. That is worked in by [mixed], as with folders. A channel can be in several groups.
 */

/** What moves together. Names are saved in projects. */
enum class GroupLink(val label: String) { Volume("Volume"), Pan("Pan"), Mute("Mute"), Solo("Solo") }

/** [members] are tracks and buses. [on] is whether they are linked; its fader works either way, if [vca]. */
@Serializable
data class ChannelGroup(
    val id: Long, val name: String, val members: Set<Long>, val links: Set<GroupLink> = GroupLink.entries.toSet(), val on: Boolean = true,
    val vca: Boolean = false, val gain: Float = 1f, val muted: Boolean = false, val soloed: Boolean = false, val color: Int? = null,
)

const val MaxGroups = 32

fun Project.group(id: Long?) = groups.find { it.id == id }
fun Project.groupsOf(channel: Long) = groups.filter { channel in it.members }
fun Project.updateGroup(id: Long, f: (ChannelGroup) -> ChannelGroup) = copy(groups = groups.map { if (it.id == id) f(it) else it })
fun Project.deleteGroup(id: Long) = copy(groups = groups.filter { it.id != id }).tidyMidi()
fun Project.addGroup(name: String?, members: Set<Long>, links: Set<GroupLink> = GroupLink.entries.toSet(), vca: Boolean = false): Project {
    if (groups.size >= MaxGroups || members.isEmpty()) return this
    val title = name ?: generateSequence(1) { it + 1 }.map { "Group $it" }.first { n -> groups.none { it.name == n } }
    return copy(groups = groups + ChannelGroup(nextId, title, members, links, vca = vca), nextId = nextId + 1)
}

/** Drops channels that are gone, and groups left with none. */
internal fun Project.tidyGroups(): Project {
    if (groups.isEmpty()) return this
    val here = channels.map { it.id }.toSet()
    if (groups.all { here.containsAll(it.members) }) return this
    return copy(groups = groups.map { it.copy(members = it.members intersect here) }.filter { it.members.isNotEmpty() })
}

/** The channels that move with one, and itself. The master is never among them. */
fun Project.linked(channel: Long, link: GroupLink): Set<Long> = groups.filter { it.on && link in it.links && channel in it.members }.flatMapTo(linkedSetOf(channel)) { it.members }

/** Where a channel linked to one that goes from [from] to [to] ends up, if it was at [own]. Levels keep their distance in dB, pans in place. */
fun linkedMove(link: GroupLink, own: Float, from: Float, to: Float): Float = when {
    link == GroupLink.Pan -> (own + to - from).coerceIn(-1f, 1f)
    from > 1e-4f -> (own * to / from).coerceIn(0f, MaxGain)
    // From silence there is no distance to keep. Those that were silent too come along.
    own <= 1e-4f -> to
    else -> own
}

fun Project.setMuted(channel: Long, on: Boolean) = linked(channel, GroupLink.Mute).fold(this) { p, id -> p.updateTrack(id) { it.copy(muted = on) } }
/** Only tracks can be soloed. */
fun Project.setSoloed(channel: Long, on: Boolean) = linked(channel, GroupLink.Solo).fold(this) { p, id -> p.updateTrack(id) { if (it.instrument.isTrack) it.copy(soloed = on) else it } }

/** Channels as groups with a fader have them. */
internal fun Project.throughGroups(): Project {
    val active = groups.filter { it.vca && (it.gain != 1f || it.muted || it.soloed) }
    if (active.isEmpty()) return this
    val through = { t: Track ->
        val own = active.filter { t.id in it.members }
        if (own.isEmpty()) t else t.scaled(own.fold(1f) { g, v -> g * v.gain }, own.any { it.muted }, t.instrument.isTrack && own.any { it.soloed })
    }
    return copy(tracks = tracks.map(through), buses = buses.map(through))
}

/** With what stands above it applied to its level, automation included. */
internal fun Track.scaled(by: Float, mute: Boolean, solo: Boolean) = if (by == 1f && !mute && !solo) this else copy(
    gain = gain * by, muted = muted || mute, soloed = soloed || solo,
    automation = if (by == 1f) automation else automation.map { a -> if (a.target == (null to VolumeParam)) a.copy(points = a.points.map { it.copy(value = it.value * by) }) else a },
)
