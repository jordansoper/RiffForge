package com.riffforge.model

enum class SoundGroup(val label: String) {
    Guitars("Guitars"), Basses("Bass"), Drums("Drums"), Keys("Keys"), Strings("Strings"), Brass("Brass"), Winds("Woodwinds"), Voices("Voices"), World("World"), Mallets("Mallets"), Synths("Synths"),
}

/** An instrument with the plug-ins that make it this sound rather than another. */
data class Sound(val name: String, val group: SoundGroup, val instrument: Instrument, val effects: List<EffectSlot> = emptyList(), val synth: Map<SynthParam, Float> = emptyMap())

val SoundLibrary: List<Sound> = buildList {
    fun group(g: SoundGroup, vararg sounds: Triple<String, Instrument, String?>) = sounds.forEach { (name, i, preset) -> add(Sound(name, g, i, preset?.let(::chainPreset).orEmpty())) }
    fun plain(i: Instrument) = Triple(i.label, i, null as String?)
    group(SoundGroup.Guitars,
        plain(Instrument.Guitar), Triple("Glass Clean Guitar", Instrument.Guitar, "Glass Clean"), Triple("Crunch Guitar", Instrument.Guitar, "Crunch"),
        Triple("Lead Guitar", Instrument.Guitar, "Soaring Lead"), Triple("Metal Rhythm Guitar", Instrument.Guitar, "Modern Metal Rhythm"),
        Triple("Neural High Gain Guitar", Instrument.Guitar, "Neural High Gain"), Triple("Doom Guitar", Instrument.Guitar, "Doom Wall"),
        plain(Instrument.NylonGuitar), Triple("Chamber Classical Guitar", Instrument.NylonGuitar, "Chamber"), Triple("Warm Nylon Guitar", Instrument.NylonGuitar, "Close and Warm"),
        plain(Instrument.SteelGuitar), Triple("Warm Acoustic Guitar", Instrument.SteelGuitar, "Close and Warm"), plain(Instrument.Ukulele), plain(Instrument.Banjo),
    )
    group(SoundGroup.Basses,
        plain(Instrument.Bass), Triple("Clean Studio Bass", Instrument.Bass, "Clean Bass"), Triple("Growling Bass", Instrument.Bass, "Growl Bass"),
        plain(Instrument.UprightBass), Triple("Warm Upright Bass", Instrument.UprightBass, "Close and Warm"),
        plain(Instrument.SynthBass), Triple("Driven Synth Bass", Instrument.SynthBass, "Growl Bass"),
    )
    group(SoundGroup.Drums,
        plain(Instrument.Drums), plain(Instrument.StudioKit), Triple("Natural Studio Kit", Instrument.StudioKit, "Natural Kit"), Triple("Big Room Kit", Instrument.Drums, "Huge Room Kit"), Triple("Metal Kit", Instrument.Drums, "Punchy Metal Kit"),
        plain(Instrument.JazzKit), Triple("Jazz Club Kit", Instrument.JazzKit, "Natural Kit"), Triple("Dusty Break Kit", Instrument.JazzKit, "Dusty Tape"),
        plain(Instrument.DrumMachine), Triple("Lo-Fi Drum Machine", Instrument.DrumMachine, "Dusty Tape"),
    )
    group(SoundGroup.Keys,
        plain(Instrument.Piano), Triple("Concert Grand", Instrument.Piano, "Concert Grand"), Triple("Cinematic Piano", Instrument.Piano, "Dark Cinematic"),
        plain(Instrument.UprightPiano), Triple("Lo-Fi Piano", Instrument.UprightPiano, "Dusty Tape"),
        plain(Instrument.ElectricPiano), Triple("Spacious Electric Piano", Instrument.ElectricPiano, "Wide Space"),
        plain(Instrument.DrawbarOrgan), Triple("Overdriven Organ", Instrument.DrawbarOrgan, "Overdriven Organ"),
        plain(Instrument.PipeOrgan), Triple("Cathedral Organ", Instrument.PipeOrgan, "Concert Hall"),
        plain(Instrument.Harpsichord), Triple("Chamber Harpsichord", Instrument.Harpsichord, "Chamber"), plain(Instrument.Accordion),
    )
    group(SoundGroup.Strings,
        plain(Instrument.Strings), Triple("Hall Strings", Instrument.Strings, "Concert Hall"), Triple("Dark Strings", Instrument.Strings, "Dark Cinematic"),
        plain(Instrument.Pizzicato), Triple("Hall Pizzicato", Instrument.Pizzicato, "Concert Hall"),
        plain(Instrument.Violin), Triple("Chamber Violin", Instrument.Violin, "Chamber"), plain(Instrument.Cello), Triple("Chamber Cello", Instrument.Cello, "Chamber"), plain(Instrument.Harp), Triple("Hall Harp", Instrument.Harp, "Concert Hall"),
    )
    group(SoundGroup.Brass,
        plain(Instrument.Trumpet), Triple("Hall Trumpet", Instrument.Trumpet, "Concert Hall"), plain(Instrument.Trombone), plain(Instrument.FrenchHorn),
        Triple("Hall Horn", Instrument.FrenchHorn, "Concert Hall"), plain(Instrument.Tuba),
    )
    group(SoundGroup.Winds,
        plain(Instrument.Flute), Triple("Hall Flute", Instrument.Flute, "Concert Hall"), plain(Instrument.Clarinet), Triple("Warm Clarinet", Instrument.Clarinet, "Close and Warm"),
        plain(Instrument.Oboe), plain(Instrument.Bassoon),
        plain(Instrument.SopranoSax), plain(Instrument.AltoSax), Triple("Warm Alto Saxophone", Instrument.AltoSax, "Close and Warm"),
        plain(Instrument.TenorSax), Triple("Chamber Tenor Saxophone", Instrument.TenorSax, "Chamber"), plain(Instrument.BaritoneSax),
        plain(Instrument.Recorder), plain(Instrument.Harmonica),
    )
    group(SoundGroup.Voices,
        plain(Instrument.ChoirAah), Triple("Hall Choir Aah", Instrument.ChoirAah, "Concert Hall"), plain(Instrument.ChoirOoh), Triple("Hall Choir Ooh", Instrument.ChoirOoh, "Concert Hall"),
    )
    group(SoundGroup.World,
        plain(Instrument.Erhu), Triple("Hall Erhu", Instrument.Erhu, "Concert Hall"), plain(Instrument.DanTranh), plain(Instrument.Kalimba), Triple("Echo Kalimba", Instrument.Kalimba, "Echo Pluck"),
        plain(Instrument.SteelDrum), plain(Instrument.Handpan), Triple("Hall Handpan", Instrument.Handpan, "Concert Hall"),
    )
    group(SoundGroup.Mallets,
        plain(Instrument.Marimba), Triple("Echo Marimba", Instrument.Marimba, "Echo Pluck"), plain(Instrument.Glockenspiel), Triple("Music Box Echo", Instrument.Glockenspiel, "Echo Pluck"),
    )
    group(SoundGroup.Synths,
        plain(Instrument.Lead), Triple("Soaring Lead", Instrument.Lead, "Soaring Lead"), plain(Instrument.Pad), Triple("Wide Pad", Instrument.Pad, "Wide Space"),
        Triple("Dark Pad", Instrument.Pad, "Dark Cinematic"), plain(Instrument.Pluck), Triple("Echo Pluck", Instrument.Pluck, "Echo Pluck"),
        plain(Instrument.Synth),
    )
    SynthPatches.forEach { add(Sound(it.name, SoundGroup.Synths, Instrument.Synth, synth = it.values)) }
}

/** Null for a sampler, whose sounds are the player's own. */
val Instrument.group get() = SoundLibrary.find { it.instrument == this }?.group

/** Puts a sound on a track in place of what is there. Notes, levels and routing stay. */
fun Project.useSound(trackId: Long, s: Sound) = updateTrack(trackId) { t ->
    val fits = s.instrument.isStringed && t.instrument.isStringed && s.instrument.isBass == t.instrument.isBass
    t.copy(instrument = s.instrument, effects = s.effects, synth = s.synth, tuning = if (fits) t.tuning else StandardTuning.takeIf { s.instrument.isStringed }, customTuning = t.customTuning.takeIf { fits })
}

/** A few notes that show a sound off: a groove, a run or a chord. Times are in seconds. */
fun Instrument.demonstration(): List<Note> {
    fun n(at: Double, length: Double, pitch: Int, v: Float = 0.8f) = Note(0, at, length, pitch, v)
    if (isKit) return listOf(n(0.0, 0.1, 36, 0.95f), n(0.0, 0.1, 42), n(0.25, 0.1, 42, 0.5f), n(0.5, 0.1, 38, 0.9f), n(0.5, 0.1, 42), n(0.75, 0.1, 36, 0.8f), n(0.75, 0.1, 46, 0.7f), n(1.0, 0.1, 36, 0.95f), n(1.0, 0.1, 49, 0.8f))
    val root = middle / 12 * 12
    if (isBass) return listOf(0, 7, 10, 12).mapIndexed { i, x -> n(i * 0.3, if (i == 3) 0.8 else 0.27, root + x) }
    if (group == SoundGroup.Brass || group == SoundGroup.Winds || this == Instrument.Violin || this == Instrument.Cello || this == Instrument.Erhu || this == Instrument.Lead) return listOf(0, 4, 7, 12).mapIndexed { i, x -> n(i * 0.28, if (i == 3) 1.1 else 0.27, root + x) }
    return listOf(0, 7, 12, 16).mapIndexed { i, x -> n(i * 0.09, 1.6 - i * 0.09, root - (if (isStringed) 0 else if (middle > 70) 0 else 12) + x, 0.7f) }
}
