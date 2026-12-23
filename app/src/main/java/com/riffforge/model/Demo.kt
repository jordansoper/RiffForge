package com.riffforge.model

/** A finished song to take apart. */
fun demoProject(): Project {
    var id = 1L
    val riff = "x-xxx-xxx-xxO---x-xxx-xxx-xxO---"
    val roots = listOf(36, 36, 41, 43)  // C C F G: all playable in Drop C
    val guitar = mutableListOf<Note>(); val bass = mutableListOf<Note>(); val drums = mutableListOf<Note>()
    val piano = mutableListOf<Note>(); val pad = mutableListOf<Note>()

    roots.forEachIndexed { bar, root ->
        for (i in 0 until 16) {
            val t = bar * 4 + i * 0.25
            when (riff[(bar % 2) * 16 + i]) {
                'x' -> {
                    guitar += Note(id++, t, 0.22, root, 0.95f, Articulation.PalmMute)
                    bass += Note(id++, t, 0.22, root - 12, 0.9f, Articulation.PalmMute)
                    drums += Note(id++, t, 0.12, 36, 0.95f)
                }
                'O' -> {
                    listOf(0, 7, 12).forEach { guitar += Note(id++, t, 0.95, root + 3 + it, 0.9f) }
                    bass += Note(id++, t, 0.95, root - 9, 0.9f)
                    drums += Note(id++, t, 0.12, 57, 0.7f)
                }
            }
            if (i % 8 == 4) drums += Note(id++, t, 0.12, 38, 1f)
            if (i % 4 == 0) drums += Note(id++, t, 0.12, if (i == 0) 49 else 46, 0.7f)
            if (i % 2 == 0) piano += Note(id++, t, 0.45, root + 24 + listOf(0, 7, 12, 15, 12, 7, 3, 7)[i / 2], if (i % 4 == 0) 0.8f else 0.6f)
        }
        listOf(0, 3, 7).forEach { pad += Note(id++, bar * 4.0, 4.0, root + 24 + it, 0.6f) }
    }

    // Lead: every bar shows a few techniques.
    val lead = mutableListOf<Note>()
    fun play(at: Double, length: Double, pitch: Int, how: Articulation = Articulation.Open, string: Int? = null, e: Expression = Expression()) {
        lead += Note(id++, at, length, pitch, 0.9f, how, string, e)
    }
    play(0.0, 1.0, 67, string = 4, e = Expression(slideIn = SlideIn.Below, vibrato = Vibrato.Slight))
    play(1.0, 1.0, 70, string = 4, e = Expression(bend = Bend.UpDown))
    play(2.0, 0.25, 72, string = 4); play(2.25, 0.25, 70, Articulation.Legato, 4); play(2.5, 0.5, 67, Articulation.Legato, 4)
    play(3.0, 1.0, 72, Articulation.Slide, 4, Expression(vibrato = Vibrato.Wide))
    play(4.0, 1.5, 48, Articulation.Pinch, 1, Expression(vibrato = Vibrato.Wide))
    play(5.5, 0.5, 51, string = 1, e = Expression(slideOut = SlideOut.Down))
    play(6.0, 1.0, 75, string = 5, e = Expression(tremolo = 8)); play(7.0, 1.0, 74, string = 5, e = Expression(tremolo = 8))
    for (i in 0 until 4) {
        val t = 8.0 + i * 0.5
        play(t, 1.0 / 6, 77, Articulation.Tap, 4); play(t + 1.0 / 6, 1.0 / 6, 65, Articulation.Legato, 4); play(t + 2.0 / 6, 1.0 / 6, 68, Articulation.Legato, 4)
    }
    play(10.0, 1.0, 72, string = 5, e = Expression(trill = 1)); play(11.0, 1.0, 72, string = 5, e = Expression(bend = Bend.Pre, vibrato = Vibrato.Wide, rake = true))
    play(12.0, 2.0, 67, string = 4, e = Expression(whammy = Whammy.Dive)); play(14.0, 2.0, 43, Articulation.Scrape, 1)

    fun track(slot: Int, name: String, i: Instrument, sound: String, gain: Float, notes: List<Note>, vararg starts: Double) = Track(
        id = id++, slot = slot, name = name, instrument = i, gain = gain, effects = chainPreset(sound),
        regions = starts.map { s -> Region(id++, s, 16.0, notes.map { it.copy(id = id++) }) },
    )
    val tracks = listOf(
        track(0, "Rhythm Guitar", Instrument.Guitar, "Modern Metal Rhythm", 0.5f, guitar, 0.0, 16.0),
        track(1, "Bass", Instrument.Bass, "Growl Bass", 0.55f, bass, 0.0, 16.0),
        track(2, "Drums", Instrument.Drums, "Punchy Metal Kit", 0.65f, drums, 0.0, 16.0),
        track(3, "Piano", Instrument.Piano, "Concert Grand", 0.5f, piano, 16.0),
        track(4, "Pad", Instrument.Pad, "Wide Space", 0.35f, pad, 16.0),
        track(5, "Lead Guitar", Instrument.Guitar, "Modern Metal Rhythm", 0.45f, lead, 16.0),
    )
    val base = Project("Demo Riff", bpm = 140, loopOn = true, loopStart = 0.0, loopEnd = 32.0, tracks = tracks, nextId = id)
        .setSongPoint(0, "Riff", null, null).setSongPoint(4, "Solo", null, null).addBus("Reverb")

    // The mixer: leads and pads share one reverb, the kick makes room for itself in the bass, and the pad swells.
    val reverb = base.buses[0]
    fun Project.on(slot: Int, f: (Track) -> Track) = updateTrack(tracks.first { it.slot == slot }.id, f)
    return base
        .updateTrack(reverb.id) { it.copy(gain = 0.6f, effects = chainPreset("Shared Reverb")) }
        .on(5) { it.copy(sends = mapOf(reverb.slot to 0.4f)) }.on(3) { it.copy(sends = mapOf(reverb.slot to 0.25f)) }
        .on(1) { t -> t.copy(effects = t.effects.map { e -> if (e.type == EffectType.Compressor) e.copy(values = e.values + (SidechainParam to 3f)) else e }) }
        .on(4) { it.copy(sends = mapOf(reverb.slot to 0.3f)).withAutomation(null to VolumeParam, listOf(AutomationPoint(16.0, 0.05f), AutomationPoint(24.0, 0.45f), AutomationPoint(32.0, 0.35f))) }
}
