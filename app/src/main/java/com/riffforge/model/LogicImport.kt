package com.riffforge.model

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A sound file of a Logic project that is now in the audio library, the [rate] it had there, and its length. */
class LogicSound(val file: String, val rate: Int, val seconds: Double)

/** What Logic says about a project beside the music itself. */
class LogicAbout(val bpm: Double? = null, val meter: TimeSignature? = null, val key: SongKey? = null)

/** A project made from one of Logic's, and what the user should know about it. */
class LogicImport(val project: Project, val notes: List<String>)

// The first that is found in the name of a track says what plays it.
private val Hints = listOf(
    "808 bass|sub ?bass|synth ?bass|\\bsub\\b" to Instrument.SynthBass, "upright bass|double bass|contrabass" to Instrument.UprightBass, "bass ?drum" to Instrument.Drums, "bassoon" to Instrument.Bassoon,
    "bass" to Instrument.Bass, "808|909|drum ?machine|trap|beat ?machine" to Instrument.DrumMachine, "steel ?drum" to Instrument.SteelDrum,
    "drum|kick|snare|hi-?hat|\\bhats?\\b|\\btoms?\\b|cymbal|\\bclaps?\\b|perc|\\bkit\\b|socal" to Instrument.Drums,
    "nylon|classical guitar" to Instrument.NylonGuitar, "acoustic guitar|\\bacoustic\\b" to Instrument.SteelGuitar, "ukulele" to Instrument.Ukulele, "banjo" to Instrument.Banjo, "guitar|\\bgtr\\b" to Instrument.Guitar,
    "rhodes|wurli|electric piano|\\be-?piano\\b|\\bep\\b" to Instrument.ElectricPiano, "harpsichord|clav" to Instrument.Harpsichord, "upright piano" to Instrument.UprightPiano, "piano|steinway|yamaha" to Instrument.Piano,
    "pipe organ|church organ" to Instrument.PipeOrgan, "organ|hammond|\\bb3\\b" to Instrument.DrawbarOrgan, "accordion" to Instrument.Accordion, "harmonica" to Instrument.Harmonica,
    "pizz" to Instrument.Pizzicato, "violin" to Instrument.Violin, "cello" to Instrument.Cello, "strings?\\b|orchestra" to Instrument.Strings, "harp\\b" to Instrument.Harp,
    "trumpet" to Instrument.Trumpet, "trombone" to Instrument.Trombone, "tuba" to Instrument.Tuba, "horn|brass" to Instrument.FrenchHorn,
    "soprano sax" to Instrument.SopranoSax, "tenor sax" to Instrument.TenorSax, "baritone sax|bari sax" to Instrument.BaritoneSax, "sax" to Instrument.AltoSax,
    "flute" to Instrument.Flute, "clarinet" to Instrument.Clarinet, "oboe" to Instrument.Oboe, "recorder" to Instrument.Recorder,
    "marimba|xylophone|vibraphone" to Instrument.Marimba, "glock|bells?\\b" to Instrument.Glockenspiel, "kalimba" to Instrument.Kalimba, "handpan" to Instrument.Handpan,
    "choir|vocals?\\b|voices?\\b" to Instrument.ChoirAah, "pluck|\\barp" to Instrument.Pluck, "\\bpads?\\b" to Instrument.Pad, "lead" to Instrument.Lead, "synth" to Instrument.Synth,
).map { (words, i) -> Regex(words, RegexOption.IGNORE_CASE) to i }

internal fun instrumentNamed(name: String): Instrument = Hints.find { it.first.containsMatchIn(name) }?.second ?: Instrument.Piano

/** Tempo in fractions, as Logic has it. RiffForge's own [TempoMap] knows whole numbers only. */
private class FineTempo(start: Double, changes: List<Pair<Double, Double>>) {
    private val parts = ArrayList<Triple<Double, Double, Double>>().apply {
        add(Triple(0.0, 0.0, start))
        changes.forEach { (beat, bpm) -> last().let { add(Triple(beat, it.second + (beat - it.first) * 60 / it.third, bpm)) } }
    }
    fun seconds(beat: Double) = parts[parts.binarySearchBy(beat) { it.first }.let { if (it >= 0) it else max(0, -it - 2) }].let { it.second + (beat - it.first) * 60 / it.third }
    fun beat(seconds: Double) = parts[parts.binarySearchBy(seconds) { it.second }.let { if (it >= 0) it else max(0, -it - 2) }].let { it.first + (seconds - it.second) * it.third / 60 }
}

private const val Tiny = 1e-4
/** What is left of a region under another is dropped if it is shorter than this, in beats. */
private const val Scrap = 0.01
private const val MostRegions = 10_000
private const val MostNotes = 300_000

private fun some(n: Int, one: String, many: String = one + "s") = "$n ${if (n == 1) one else many}"
private fun names(l: Collection<String>) = l.distinct().let { it.take(5).joinToString(", ") + if (it.size > 5) " and ${it.size - 5} more" else "" }

/** The names of the sound files that the arrangement plays. */
fun LogicSong.soundNames(): List<String> = regions.mapNotNull { files[it.file] }.distinct()

/** Makes a project of it. [sounds] has the sound files that could be had, by their names in [LogicSong.files]. */
fun LogicSong.toProject(name: String, sounds: Map<String, LogicSound>, about: LogicAbout = LogicAbout()): LogicImport {
    val notes = ArrayList<String>()
    fun raw(tick: Long) = tick / LogicTicks

    // Everything is moved by whole bars if something plays before bar 1, as there is nothing before it here.
    val firstMeter = meters.firstOrNull()?.signature ?: about.meter ?: TimeSignature(4, 4)
    val early = regions.minOfOrNull { raw(it.tick) } ?: 0.0
    val bars = if (early < -Tiny) ceil(-early / firstMeter.barLength - Tiny).toInt() else 0
    val moved = bars * firstMeter.barLength
    if (bars > 0) notes += "The song begins before bar 1, so everything is ${some(bars, "bar")} later here."
    if (!knowsStart) notes += "Where the project starts could not be read. Regions may be some bars away from where they are in Logic."
    fun beat(tick: Long) = raw(tick) + moved

    val from = tempos.lastOrNull { beat(it.tick) <= Tiny }?.bpm ?: tempos.firstOrNull()?.bpm ?: about.bpm ?: 120.0
    val changes = ArrayList<Pair<Double, Double>>()
    tempos.filter { beat(it.tick) > Tiny }.forEach { t -> if (t.bpm != (changes.lastOrNull()?.second ?: from)) changes += beat(t.tick) to t.bpm }
    val fine = FineTempo(from, changes)
    fun Double.whole() = roundToInt().coerceIn(20, 400)
    val here = ArrayList<TempoChange>()
    changes.forEach { (b, bpm) -> if (bpm.whole() != (here.lastOrNull()?.bpm ?: from.whole())) here += TempoChange(b, bpm.whole()) }
    val tempo = TempoMap(from.whole(), here)
    val broken = (listOf(from) + changes.map { it.second }).filter { it != it.whole().toDouble() }

    var map = BarMap(firstMeter, emptyList())
    val meterChanges = ArrayList<MeterChange>()
    meters.drop(1).filter { beat(it.tick) > Tiny }.forEach { m ->
        val bar = map.bar(beat(m.tick) + map.barLength(beat(m.tick)) / 2)
        if (bar > 0) { meterChanges.removeAll { it.bar == bar }; meterChanges += MeterChange(bar, m.signature); map = BarMap(firstMeter, meterChanges) }
    }

    var id = 1L; var count = 0; var noteCount = 0; var tooMany = false
    val silent = ArrayList<String>(); val missing = LinkedHashSet<String>(); val hidden = ArrayList<String>()
    fun trackName(t: Long) = trackNames[t] ?: "Track"

    fun midi(g: LogicRegion): List<Region> {
        val s = sequences[g.sequence] ?: return emptyList()
        val heard = s.notes.filter { it.tick >= s.start && it.tick < s.start + s.length }
        if (heard.isEmpty()) { silent += trackName(g.track); return emptyList() }
        val length = raw(s.length); val span = g.span?.let(::raw) ?: length
        val out = ArrayList<Region>(); var at = 0.0
        while (at < span - Tiny) {
            val long = min(length, span - at)
            val part = heard.filter { raw(it.tick - s.start) < long - Tiny }
            if (++count > MostRegions || noteCount + part.size > MostNotes) { tooMany = true; break }
            noteCount += part.size
            out += Region(id++, beat(g.tick) + at, long, part.map { n ->
                val start = raw(n.tick - s.start); val full = raw(n.length)
                Note(id++, start, max(MinNoteLength, if (g.span != null) min(full, long - start) else full), n.pitch, (n.velocity / 127f).coerceAtLeast(0.05f))
            }.sortedBy { it.start }, muted = g.muted, name = s.name.take(40).ifEmpty { null })
            at += length
        }
        return out
    }

    fun audio(g: LogicRegion): List<Region> {
        val name = files[g.file] ?: run { missing += "a file without a name"; return emptyList() }
        val sound = sounds[name] ?: run { missing += name; return emptyList() }
        val part = parts[g.file!! to g.part]
        val skip = (part?.offset ?: 0L) / sound.rate.toDouble()
        val seconds = min(part?.length?.let { it / sound.rate.toDouble() } ?: Double.MAX_VALUE, sound.seconds - skip)
        if (seconds <= 0) return emptyList()
        val first = beat(g.tick); val last = g.span?.let { first + raw(it) }
        val out = ArrayList<Region>(); var at = first
        do {
            // Each time round takes as long as the sound does, at the tempo there.
            val next = fine.beat(fine.seconds(at) + seconds)
            if (++count > MostRegions) { tooMany = true; break }
            var start = at; var offset = skip
            var end = tempo.beat(tempo.seconds(at) + seconds)
            if (last != null) end = min(end, min(next, last))
            g.window?.let { w ->
                val open = beat(w.first)
                if (start < open) { offset += fine.seconds(open) - fine.seconds(start); start = open }
                end = min(end, beat(w.last + 1))
            }
            if (end - start > Tiny) out += Region(id++, start, end - start, clip = AudioClip(sound.file, offset), muted = g.muted, name = part?.name?.take(40)?.ifEmpty { null })
            at = next
        } while (last != null && at < last - Scrap)
        return out
    }

    /** Logic plays one recording at a time on a track, and where two overlap that is the later one. Here both would be heard. */
    fun apart(regions: List<Region>, track: String): List<Region> {
        val (off, on) = regions.sortedBy { it.start }.partition { it.muted }
        val out = ArrayList<Region>(off)
        on.forEachIndexed { i, r ->
            var at = r.start; var cut = false
            fun piece(to: Double) { if (to - at > if (cut || to < r.end) Scrap else 0.0) out += if (at == r.start) r.copy(length = to - at) else r.copy(id = id++, start = at, length = to - at, clip = r.clip!!.copy(offset = r.clip.offset + tempo.seconds(at) - tempo.seconds(r.start))) }
            var j = i + 1
            while (j < on.size && on[j].start < r.end && at < r.end) {
                val over = on[j++]
                if (over.start > at) piece(over.start)
                if (over.end > at) at = over.end
                if (min(r.end, over.end) - over.start > Scrap) cut = true
            }
            if (at < r.end) piece(r.end)
            if (cut) hidden += track
        }
        return out.sortedBy { it.start }
    }

    // A track is known by its regions. Those with none are left out, as Logic lists many more channels than it shows.
    val made = regions.groupBy { it.track to (it.file != null) }.entries.sortedBy { (_, l) -> l.minOf { it.lane } }.mapNotNull { (key, l) ->
        val rs = l.sortedBy { it.tick }.flatMap { if (key.second) audio(it) else midi(it) }
        if (rs.isEmpty()) null else key to if (key.second) apart(rs, trackName(key.first)) else rs
    }
    val kept = made.take(MaxTracks)
    if (made.size > kept.size) notes += "${some(made.size - kept.size, "track")} did not fit: a project holds up to $MaxTracks."

    val rows = LinkedHashMap<Int, Track>()
    val named = HashMap<String, Int>()
    var nested = false; var lost = false
    val tracks = kept.mapIndexed { slot, (key, rs) ->
        val base = trackName(key.first).take(40); val n = named.merge(base, 1, Int::plus)!!
        val strip = strips[key.first]
        val instrument = if (key.second) Instrument.Audio else instrumentNamed(base)
        val bus = strip?.bus?.let { b ->
            val s = buses[b]
            if (s == null || b !in rows && rows.size >= MaxBuses) { lost = true; null }
            else rows.getOrPut(b) { if (s.bus != null) nested = true; Track(id++, MaxTracks + rows.size, (s.name ?: "Bus ${b + 1}").take(40), Instrument.Bus, s.gain.coerceAtMost(MaxGain), s.pan, s.muted, s.soloed) }.slot
        }
        Track(
            id++, slot, if (n == 1) base else "$base $n", instrument, (strip?.gain ?: 0.7f).coerceAtMost(MaxGain), strip?.pan ?: 0f, strip?.muted ?: false, strip?.soloed ?: false, regions = rs, output = bus,
            tuning = if (key.second) null else instrument.tuningFor(rs.minOf { r -> r.notes.minOf { it.pitch } }),
        )
    }

    val played = tracks.filter { it.instrument.hasNotes }
    if (played.isNotEmpty()) notes += "Instruments were chosen by the names of the tracks: ${played.take(6).joinToString(", ") { "${it.name} (${it.instrument.label})" }}${if (played.size > 6) " and ${played.size - 6} more" else ""}. Logic's own sounds cannot be used here."
    if (missing.isNotEmpty()) notes += "${some(missing.size, "sound file")} could not be found or read: ${names(missing)}. In Logic, turn on copying audio files under File > Project Settings > Assets, save, and open the project again."
    if (tracks.any { !it.instrument.hasNotes } && broken.isNotEmpty()) notes += "Tempos are whole numbers here, so ${"%.2f".format(broken[0]).trimEnd('0').trimEnd('.', ',')} became ${broken[0].whole()}. Long recordings drift from the bars unless Flex is turned on for them."
    else if (broken.isNotEmpty()) notes += "Tempos were rounded to whole numbers."
    if (takeFolders > 0) notes += "${some(takeFolders, "take folder")} came in as what ${if (takeFolders == 1) "it plays" else "they play"}, without the other takes."
    if (hidden.isNotEmpty()) notes += "Recordings that lay under others were cut there, on ${names(hidden)}."
    if (silent.isNotEmpty()) notes += "${some(silent.size, "MIDI region")} without notes that can be read ${if (silent.size == 1) "was" else "were"} left out, on ${names(silent)}. In Logic, convert Drummer and pattern regions to MIDI regions first."
    if (tooMany) notes += "There are too many loops to write them all out, so some end early."
    if (lost) notes += "Some tracks play into a bus that could not be carried over. They go to the stereo output."
    if (nested) notes += "Buses that played into other buses go to the stereo output."
    notes += "Plug-ins, sends, automation, fades, Flex and region settings such as transpose and gain are not carried over."

    val project = Project(
        name, bpm = from.whole(), timeSignature = firstMeter, tracks = tracks, buses = rows.values.toList(), nextId = id, tempoChanges = here, meterChanges = meterChanges,
        markers = markers.filter { beat(it.tick) > -Tiny }.map { Marker(max(0.0, beat(it.tick)), it.name.take(40)) }.distinctBy { it.beat }, key = about.key,
    )
    return LogicImport(project.copy(loopEnd = max(4.0, project.bars.up(project.end)), masterGain = out?.gain?.coerceAtMost(MaxGain) ?: project.masterGain), notes)
}
