package com.riffforge.model

/** Every audio library file the project plays. */
fun Project.audioFiles(): Set<String> = tracks.flatMap { t -> t.regions.mapNotNull { it.clip?.file } + t.samples.values }.toSet()

/**
 * Everything the engine plays except notes, as one flat list: tempos, time signatures, clips, samples and
 * automation in turn, each a count and then its records. Read by Arrangement::decodeSong in cpp/core.
 */
fun Project.encodeSong(files: List<String>): DoubleArray {
    val out = ArrayList<Double>()
    fun add(vararg v: Number) { v.forEach { out += it.toDouble() } }

    add(tempoChanges.size); tempoChanges.forEach { add(it.beat, it.bpm) }
    add(meterChanges.size); meterChanges.forEach { add(bars.barStart(it.bar), it.signature.numerator, it.signature.denominator) }

    val clips = tracks.flatMap { t -> t.regions.mapNotNull { r -> r.clip?.let { Triple(t, r, it) } } }
    add(clips.size); clips.forEach { (t, r, c) -> add(r.start, r.end, r.id, t.slot, c.offset, c.gain, files.indexOf(c.file)) }

    val zones = tracks.flatMap { t -> t.samples.map { (note, file) -> Triple(t.slot, note, files.indexOf(file)) } }
    add(zones.size); zones.forEach { (slot, note, file) -> add(slot, note, file) }

    val lanes = channels.flatMap { c -> c.automation.filter { it.points.isNotEmpty() }.map { c.slot to it } }
    add(lanes.size)
    lanes.forEach { (slot, a) -> add(slot, a.effect?.ordinal ?: -1, a.param, a.points.size); a.points.forEach { add(it.beat, it.value) } }
    return out.toDoubleArray()
}
