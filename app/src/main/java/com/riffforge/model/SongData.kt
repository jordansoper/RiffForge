package com.riffforge.model

/** The audio library files that notes play: a sampler's, and those in place of pieces of a kit. */
fun Project.sampleFiles(): Set<String> = tracks.flatMapTo(HashSet()) { t -> t.samples.values + t.zones.map { it.file } }

/** Every audio library file the project plays, or could: takes that are not in use count. */
fun Project.audioFiles(): Set<String> = tracks.flatMap { t -> t.material.flatMap { r -> r.takes.mapNotNull { it.clip?.file } + listOfNotNull(r.clip?.file) } + t.samples.values + t.zones.map { it.file } + listOfNotNull(t.frozen?.file) }.toSet()

/**
 * Everything the engine plays except notes, as one flat list: tempos, time signatures, clips, samples and
 * automation in turn (what keyboards' wheels do counts as automation), and the lines over clips, each a count and then its records. [sound] gives what to play for a piece, and from how far in. Read by Arrangement::decodeSong in cpp/core.
 */
fun Project.encodeSong(files: List<String>, sound: (Piece) -> Pair<String, Double> = { it.clip.file to it.source(tempo, it.start) }): DoubleArray {
    val out = ArrayList<Double>()
    fun add(vararg v: Number) { v.forEach { out += it.toDouble() } }

    add(tempoChanges.size); tempoChanges.forEach { add(it.beat, it.bpm) }
    add(meterChanges.size); meterChanges.forEach { add(bars.barStart(it.bar), it.signature.numerator, it.signature.denominator) }

    val clips = tracks.flatMap { t -> t.sounding.flatMap { r -> r.pieces(tempo).map { Triple(t.slot, r, it) } } }
    add(clips.size); clips.forEach { (slot, r, p) -> sound(p).let { (file, offset) -> add(p.start, p.end, p.id, slot, offset, p.clip.gain, files.indexOf(file), *r.encodeFades(tempo, p).toTypedArray()) } }

    val zones = tracks.flatMap { t -> (if (t.instrument.isKit) t.samples.map { (note, file) -> SampleZone(file, note) } else t.sampleZones).map { it.encode(t.slot, files.indexOf(it.file)) } }
    add(zones.size); zones.forEach { add(*it.toTypedArray()) }

    val lanes = channels.flatMap { c -> c.heardAutomation.filter { it.points.isNotEmpty() }.map { c.slot to it } }
    val wheels = tracks.filter { it.instrument.hasAudio }.flatMap { t -> t.wheelsOfSong().filter { it.number in PlayedWheels }.map { t to it } }
    add(lanes.size + wheels.size)
    lanes.forEach { (slot, a) -> val synth = synthParam(a.target); add(slot, a.effect?.ordinal ?: if (synth != null) -3 else -1, synth?.ordinal ?: a.param, a.points.size); a.points.forEach { add(it.beat, it.value) } }
    wheels.forEach { (t, w) -> add(t.slot, -2, PlayedWheels.indexOf(w.number), w.points.size); w.points.forEach { add(it.beat, it.value * if (w.number == BendWheel) t.bendRange else 1) } }
    // Lines over clips, each with which of the clips above it is for.
    val levels = clips.mapIndexed { i, (_, _, p) -> i to p.encodeLevels(tempo) }.filter { it.second.isNotEmpty() }
    add(levels.size); levels.forEach { (i, l) -> add(i, l.size / 2); l.forEach { add(it) } }
    return out.toDoubleArray()
}
