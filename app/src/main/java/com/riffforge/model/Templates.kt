package com.riffforge.model

/** The project as something to start others from: its tracks, plug-ins and tempo, and with [regions] all that is in them too. */
fun Project.asTemplate(name: String, regions: Boolean): Project = if (regions) copy(name = name) else {
    fun Track.bare() = copy(regions = emptyList(), cells = emptyList(), automation = emptyList())
    copy(
        name = name, tracks = tracks.map { it.bare() }, buses = buses.map { it.bare() }, master = master.bare(),
        loopOn = false, loopStart = 0.0, loopEnd = bars.barStart(4), punchOn = false,
        tempoChanges = emptyList(), meterChanges = emptyList(), markers = emptyList(), chords = emptyList(),
    )
}

/** A project to start from that comes with the app. */
class Starter(val name: String, val about: String, val build: () -> Project)

private fun Project.sound(name: String, track: String = name): Project {
    val s = SoundLibrary.first { it.name == name }
    val p = addTrack(s.instrument, track, s.effects)
    return if (s.synth.isEmpty()) p else p.updateTrack(p.tracks.last().id) { it.copy(synth = s.synth) }
}
private fun Project.input(track: String, vararg effects: EffectType) = addTrack(Instrument.Audio, track, effects.map(::newEffect))
private fun Project.folder(name: String, vararg members: String) = addStack(tracks.filter { it.name in members }.map { it.id }.toSet(), StackKind.Folder, name) ?: this

val Starters = listOf(
    Starter("Band", "Drums, bass, two guitars and a vocal") {
        Project("Band").sound("Drum Kit", "Drums").sound("Clean Studio Bass", "Bass").sound("Crunch Guitar", "Rhythm Guitar").sound("Lead Guitar").input("Vocals", EffectType.Eq, EffectType.Compressor)
            .folder("Guitars", "Rhythm Guitar", "Lead Guitar")
    },
    Starter("Songwriter", "A voice, a guitar to record, piano and light drums") {
        Project("Songwriter", bpm = 96).input("Vocals", EffectType.Eq, EffectType.Compressor).input("Acoustic Guitar", EffectType.Eq).sound("Grand Piano", "Piano").sound("Jazz Kit", "Drums")
    },
    Starter("Beat", "Drum machine, synth bass, keys, pad and lead") {
        Project("Beat", bpm = 90).sound("Drum Machine", "Drums").sound("Synth Bass", "Bass").sound("Electric Piano", "Keys").sound("Synth Pad", "Pad").sound("Synth Lead", "Lead")
    },
    Starter("Orchestra", "Strings, brass and woodwinds in folders, with harp and piano") {
        Project("Orchestra", bpm = 80).sound("Flute").sound("Oboe").sound("Clarinet").sound("Bassoon").sound("French Horn").sound("Trumpet").sound("Trombone").sound("Tuba")
            .sound("Solo Violin").sound("String Section").sound("Pizzicato Strings").sound("Harp").sound("Grand Piano", "Piano")
            .folder("Woodwinds", "Flute", "Oboe", "Clarinet", "Bassoon").folder("Brass", "French Horn", "Trumpet", "Trombone", "Tuba").folder("Strings", "Solo Violin", "String Section", "Pizzicato Strings")
    },
    Starter("Recording", "Eight audio tracks, two of them for voices") {
        (1..6).fold(Project("Recording")) { p, i -> p.input("Input $i") }.input("Lead Vocal", EffectType.Eq, EffectType.Compressor).input("Backing Vocal", EffectType.Eq, EffectType.Compressor)
    },
)
