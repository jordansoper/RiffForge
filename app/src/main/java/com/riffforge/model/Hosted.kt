package com.riffforge.model

import kotlinx.serialization.Serializable

/** The kinds of plug-ins from other makers, by the names that cpp/guest/main.cpp has for them. */
enum class PluginFormat(val label: String) { Clap("CLAP"), Vst3("VST3"), Au("Audio Unit"); val key = name.lowercase() }

/** A parameter of a plug-in that one of its sixteen knobs in the song turns. [steps] is how many it has, 0 if it has none. */
@Serializable data class HostedKnob(val id: String, val name: String, val steps: Int = 0)

/**
 * A plug-in from another maker, as a project has it. Where it is on this computer is not kept, as other computers have it
 * elsewhere. [state] is what the plug-in says of all its settings, null until it has said anything.
 */
@Serializable
data class Hosted(
    val format: PluginFormat, val id: String, val name: String, val maker: String = "",
    /** Plays notes, rather than work on sound. */
    val plays: Boolean = false,
    val state: String? = null,
    /** By number. Null for one that turns nothing, and empty until the plug-in has first run. */
    val knobs: List<HostedKnob?> = emptyList(),
) {
    fun same(o: Hosted?) = o != null && format == o.format && id == o.id && name == o.name
}

const val HostedKnobs = 16

/** Those that plug-ins from other makers take. There can be as many as there is room for. */
val HostedTypes = EffectType.entries.filter { it.isHosted }
/** Those that are a plug-in of this app. */
val OwnTypes = EffectType.entries.filter { !it.isHosted }
val EffectType.isHosted get() = kind == EffectKind.Hosted

val EffectSlot.label get() = hosted?.name ?: type.label
/** Another of the same plug-in, or this one. */
fun EffectSlot.sameKind(o: EffectSlot) = if (type.isHosted) hosted?.same(o.hosted) == true else type == o.type

fun Track.slotOf(type: EffectType?) = effects.find { it.type == type }
fun Track.labelOf(type: EffectType) = slotOf(type)?.label ?: type.label
/** One that this channel does not have yet, or null if it is full. */
fun Track.freeHosted() = if (effects.size >= MaxInserts) null else HostedTypes.firstOrNull { t -> effects.none { it.type == t } }
/** The plug-in that plays the track's notes, if that is what it has instead of an instrument of this app. */
val Track.player: EffectSlot? get() = if (instrument == Instrument.Plugin) effects.firstOrNull { it.hosted?.plays == true } else null
/** What a parameter is called. */
fun Track.paramName(type: EffectType, param: Int) = slotOf(type)?.hosted?.knobs?.getOrNull(param)?.name ?: type.params[param].name
/** The parameters that automation can move. */
fun EffectSlot.automatable(): List<Int> = hosted?.let { h -> h.knobs.indices.filter { h.knobs[it] != null } } ?: type.params.indices.filter { type.params[it].automatable && !type.isHosted }

/** A plug-in put last. */
fun Track.withHosted(h: Hosted): Track = freeHosted()?.let { copy(effects = effects + EffectSlot(it, hosted = h)) } ?: this

/** The plug-in [h] plays the track, in place of its instrument. The rest go if they were chosen for that, and stay if it is one of these already. */
fun Track.playedBy(h: Hosted): Track {
    val rest = if (instrument == Instrument.Plugin) effects.filter { it.hosted?.plays != true }.take(MaxInserts - 1) else emptyList()
    val gone = effects - rest.toSet(); val type = HostedTypes.first { t -> rest.none { it.type == t } }
    return copy(instrument = Instrument.Plugin, synth = emptyMap(), tuning = null, customTuning = null, effects = listOf(EffectSlot(type, hosted = h)) + rest, automation = automation.filter { a -> a.effect == null || gone.none { it.type == a.effect } })
}

/** Has [chain] for its plug-ins, but keeps the one that plays it. */
fun Track.withChain(chain: List<EffectSlot>): Track {
    val own = player ?: return copy(effects = chain)
    val all = mutableListOf(own)
    for (e in chain) {
        if (e.hosted?.plays == true || all.size == MaxInserts) continue
        val taken = all.any { it.type == e.type }
        all += if (taken) e.copy(type = HostedTypes.first { t -> all.none { it.type == t } && chain.none { it.type == t } }) else e
    }
    return copy(effects = all)
}

/** Has knob [knob] turn another parameter, or with null nothing. What it was set to, and its automation, go. */
fun Track.withKnob(type: EffectType, knob: Int, to: HostedKnob?): Track = copy(
    effects = effects.map { e ->
        val h = e.hosted
        if (e.type != type || h == null) e else e.copy(values = e.values - knob, hosted = h.copy(knobs = List(maxOf(h.knobs.size, knob + 1)) { if (it == knob) to else h.knobs.getOrNull(it) }))
    },
    automation = automation.filterNot { it.effect == type && it.param == knob },
)
