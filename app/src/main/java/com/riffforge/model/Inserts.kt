package com.riffforge.model

/**
 * Puts a plug-in, set as it is, on another channel as well, or with [move] instead. There it comes last, or takes the
 * place of one of its kind, as a channel has only one of each of this app's. Moved, it takes its automation and MIDI
 * assignments along.
 */
fun Project.putEffect(from: Long, type: EffectType, to: Long, move: Boolean): Project {
    val source = track(from) ?: return this; val target = track(to) ?: return this
    val slot = source.effects.find { it.type == type } ?: return this
    if (from == to || !target.instrument.hasAudio || !target.takes(type)) return this
    val there = if (type.isHosted) target.freeHosted() ?: return this else type
    // A compressor cannot listen to the channel it is on.
    val new = if (slot.values[SidechainParam]?.toInt() == target.slot + 1 && type.keyed) slot.copy(values = slot.values - SidechainParam) else slot.copy(type = there)
    val lanes = source.automation.filter { it.effect == type }.map { it.copy(effect = there) }
    val put = updateTrack(to) { t -> t.copy(
        effects = if (t.effects.any { it.type == there }) t.effects.map { if (it.type == there) new else it } else t.effects + new,
        automation = if (move) t.automation.filter { it.effect != there } + lanes else t.automation,
    ) }
    if (!move) return put
    return put.updateTrack(from) { t -> t.copy(effects = t.effects.filter { it.type != type }, automation = t.automation.filter { it.effect != type }) }
        .copy(midi = midi.filterNot { it.target.id == to && it.target.effect == there }.map { l -> if (l.target.does == MidiDoes.Control && l.target.id == from && l.target.effect == type) l.copy(target = l.target.copy(id = to, effect = there)) else l })
}

/** Whether there is room for a plug-in, or already one of its kind. */
fun Track.takes(type: EffectType) = effects.size < MaxInserts || !type.isHosted && effects.any { it.type == type }

/** How a track is sent to a bus: before the fader, its volume and pan make no difference there. */
fun Track.sendBefore(bus: Int, on: Boolean) = copy(preSends = if (on) preSends + bus else preSends - bus)
