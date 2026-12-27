package com.riffforge.model

/*
 * The loops that come with the app. Those of one set share their chords, so they can be played together.
 *
 * Every bar is a word, and every letter in it a step: a sixteenth, or a third of a beat where a set swings in threes. "-" lets
 * the note before it ring on and "." is silence. Words are repeated until the chords have all been played.
 *
 * A part that goes with the chords has 1, 3, 5 and 7 for the notes of the chord there is, 8, x and y for its root, third and fifth an octave up, c for
 * all of it, p for its root and fifth, and m for the same with the palm on the strings. A tune has the notes of the scale: 1 to 9, then
 * a, b, c and so on upwards, and s, t and u for the fifth, sixth and seventh below.
 */

private class LoopSet(val style: String, val name: String, val minor: Boolean, chords: String, val sevenths: Boolean = false, val meter: TimeSignature = TimeSignature(4, 4), val threes: Boolean = false) {
    val chords = chords.split(' ').map { it.toInt() - 1 }
    val all = mutableListOf<SongLoop>()
    val key = SongKey(0, if (minor) Scale.Minor else Scale.Major)
    val rate = if (threes) 1.0 / 3 else 0.25

    private fun pitch(degree: Int) = key.scale.steps[degree.mod(7)] + 12 * degree.floorDiv(7)
    private fun Int.within(low: Int) = low + (this - low).mod(7)

    private fun loop(part: String, sound: String, bars: String, low: Int, loud: Float, chordOf: (Char, Int) -> List<Int>?) {
        val s = SoundLibrary.first { it.name == sound }
        val words = bars.split(' '); val steps = (meter.barLength / rate + 0.5).toInt()
        require(words.all { it.length == steps }) { "$name $part" }
        val line = chords.indices.joinToString("") { words[it % words.size] }
        val notes = buildList {
            line.forEachIndexed { i, ch ->
                val degrees = chordOf(ch, chords[i / steps]) ?: return@forEachIndexed
                val held = 1 + line.drop(i + 1).takeWhile { it == '-' }.length
                val beat = i * rate % 1.0 < 1e-6
                // The hand is never quite even, but always in the same way.
                val v = loud * (if (i % steps == 0) 1.08f else if (beat) 1f else 0.86f) + ((i * 37 + low) % 11 - 5) * 0.006f
                degrees.forEachIndexed { k, d ->
                    val roll = if (s.instrument.isStringed && degrees.size > 2) k * 0.012 else 0.0
                    add(Note(0, i * rate + roll, held * rate * (if (held > 1) 0.98 else 0.85) - roll, low + pitch(d), v.coerceIn(0.1f, 1f), if (ch == 'm') Articulation.PalmMute else Articulation.Open))
                }
            }
        }
        all += SongLoop("$name $part", style, Region(0, 0.0, chords.size * meter.barLength, notes), s.instrument, s.effects, s.synth, key, sound = s.name)
    }

    /** [low] is the C that the part is played above. */
    fun chords(part: String, sound: String, low: Int, bars: String, loud: Float = 0.72f) = loop(part, sound, bars, low, loud) { ch, chord ->
        val root = chord.within(-2)
        when (ch) {
            'c' -> (0..(if (sevenths) 3 else 2)).map { (chord + 2 * it).within(0) }.sorted()
            'p', 'm' -> listOf(root, root + 4)
            else -> "1.3.5.78.x.y".indexOf(ch).takeIf { it >= 0 && ch != '.' }?.let { listOf(root + it) }
        }
    }
    fun tune(part: String, sound: String, low: Int, bars: String, loud: Float = 0.76f) = loop(part, sound, bars, low, loud) { ch, _ ->
        (("123456789abcdefg".indexOf(ch)).takeIf { it >= 0 } ?: when (ch) { 's' -> -3; 't' -> -2; 'u' -> -1; else -> null })?.let { listOf(it) }
    }
}

private fun set(style: String, name: String, minor: Boolean, chords: String, sevenths: Boolean = false, meter: TimeSignature = TimeSignature(4, 4), threes: Boolean = false, f: LoopSet.() -> Unit) = LoopSet(style, name, minor, chords, sevenths, meter, threes).apply(f).all

/** The kit that suits a style, by name. */
private fun kitFor(s: GrooveStyle) = when (s) {
    GrooveStyle.Metal -> "Big Room Kit"; GrooveStyle.Jazz, GrooveStyle.Blues, GrooveStyle.Latin -> Instrument.JazzKit.label
    GrooveStyle.HipHop, GrooveStyle.Electronic -> Instrument.DrumMachine.label; GrooveStyle.Funk, GrooveStyle.Pop, GrooveStyle.Country, GrooveStyle.Reggae -> Instrument.StudioKit.label
    else -> Instrument.Drums.label
}

/** Every loop that comes with the app. */
val LoopBook: List<SongLoop> by lazy {
    listOf(
        set("Pop", "Daylight", false, "1 5 6 4") {
            chords("Bass", "Clean Studio Bass", 36, "1-----1-1---5-1-")
            chords("Piano", "Grand Piano", 60, "c---c---c---c---")
            chords("Guitar", "Glass Clean Guitar", 48, "1-5-8-x-8-5-8-5-")
            chords("Strings", "Hall Strings", 60, "c---------------", 0.55f)
            tune("Bells", "Music Box Echo", 72, "5---3---2---1--- 2-------5------- 3---1---6---5--- 4-------3---2---", 0.6f)
            tune("Lead", "Hollow Lead", 60, "3--5--8-----7-5- 5--------------- 6--8--a-----9-8- 8-----6-5-------")
        },
        set("Pop", "Paper Boats", false, "4 1 5 6") {
            chords("Bass", "Warm Upright Bass", 36, "1-----5-1-----5-")
            chords("Ukulele", "Ukulele", 60, "c--.c.c-.c-.c.c-")
            chords("Kalimba", "Echo Kalimba", 60, "1-5-x-5-8-5-x-5-", 0.62f)
            tune("Whistle", "Recorder", 72, "4-3-1-------1-2- 3-----------3-4- 5-4-2-------2-3- 1---------------")
            chords("Choir", "Hall Choir Ooh", 60, "c---------------", 0.5f)
        },
        set("Rock", "Highway", false, "1 4 1 5") {
            chords("Bass", "Growling Bass", 36, "1-1-1-1-1-1-1-1-", 0.82f)
            chords("Rhythm Guitar", "Crunch Guitar", 48, "p---p-p-..p-p-p-", 0.85f)
            chords("Clean Guitar", "Glass Clean Guitar", 48, "1-5-8-5-x-8-5-8-")
            chords("Organ", "Overdriven Organ", 60, "c-------c-------", 0.6f)
            tune("Lead Guitar", "Lead Guitar", 60, "5-6-8-------6-5- 6-8-9-----8-6--- 5-6-8---a---9-8- 9---------------", 0.85f)
        },
        set("Rock", "Long Way Down", true, "1 7 6 7") {
            chords("Bass", "Bass Guitar", 36, "1---1-1-..1-5-1-", 0.82f)
            chords("Rhythm Guitar", "Crunch Guitar", 48, "p-------p---p-p-", 0.85f)
            chords("Arpeggio", "Glass Clean Guitar", 48, "1-5-8-x-y-x-8-5-")
            chords("Piano", "Cinematic Piano", 60, "c-------c---c---")
            tune("Lead Guitar", "Lead Guitar", 60, "8-----7-5------- 7-----5-4------- 6-----5-3---4--- 5---------------", 0.85f)
        },
        set("Metal", "Ironworks", true, "1 1 6 7") {
            chords("Bass", "Growling Bass", 36, "1.111.111.111.11", 0.9f)
            chords("Gallop", "Metal Rhythm Guitar", 48, "m.mmm.mmm.mmp---", 0.9f)
            chords("Chugs", "Metal Rhythm Guitar", 48, "p---mmm.mm.mp---", 0.9f)
            tune("Lead Guitar", "Lead Guitar", 60, "8765876587658765 a987a987a987a987 6543654365436543 7654765476547654", 0.85f)
            chords("Choir", "Hall Choir Aah", 60, "c---------------", 0.7f)
        },
        set("Metal", "Slow Collapse", true, "1 6 4 5") {
            chords("Bass", "Growling Bass", 36, "1-----------1---", 0.9f)
            chords("Doom Guitar", "Doom Guitar", 48, "p-----------p---", 0.9f)
            chords("Strings", "Dark Strings", 60, "c---------------", 0.65f)
            tune("Lead Guitar", "Lead Guitar", 60, "5-------8------- 7-----5-3------- 4-------6------- 5---------------", 0.85f)
        },
        set("Hip-hop", "Basement", true, "1 6 3 7", true) {
            chords("Bass", "Deep Sub", 36, "1-----1---..5-1-", 0.85f)
            chords("Keys", "Spacious Electric Piano", 60, "c-----c---------")
            chords("Lo-Fi Piano", "Lo-Fi Piano", 60, "1-5-x---y---x-5-")
            chords("Plucks", "Hall Pizzicato", 60, "..1...3...5...3.")
            tune("Flute", "Hall Flute", 72, "5---4-3-1------- 1---3-4-3------- 5---7-5-4-3----- 2-------7-------", 0.65f)
        },
        set("Hip-hop", "Night Shift", true, "1 1 4 5") {
            chords("808 Bass", "Deep Sub", 36, "1-------..1---1- 1-----8---1-5---", 0.9f)
            chords("Bells", "Glass Bells", 72, "1-.5-.3-.5-.8-.5", 0.62f)
            tune("Keys", "Cinematic Piano", 60, "8---7---5---3--- 8---7---a---8--- 6---8---b---8--- 5---7---9---7---")
            chords("Pad", "Dark Pad", 60, "c---------------", 0.55f)
            tune("Strings", "Pizzicato Strings", 60, "1.1.3.1.5.1.3.1. 1.1.3.1.5.1.7.5. 4.4.6.4.8.4.6.4. 5.5.7.5.9.5.7.5.")
        },
        set("Electronic", "Skyline", true, "6 7 1 3") {
            chords("Bass", "Analog Bass", 36, "..1...1...1...1.", 0.88f)
            chords("Stabs", "Super Saw", 60, "c--c--c---c--c--")
            chords("Piano", "Grand Piano", 60, "c--c--c-..c-..c-")
            chords("Pluck", "Echo Pluck", 60, "1358x85318531358", 0.66f)
            tune("Lead", "Super Saw", 60, "3---5---8---7-5- 7---9---7---5-4- 5-------3-4-5--- 7-------5-------")
        },
        set("Electronic", "Voltage", true, "1 1 1 7") {
            chords("Acid Bass", "Acid Line", 36, "1.181.311.18.317", 0.85f)
            chords("Sub", "Deep Sub", 36, "..1-..1-..1-..1-", 0.9f)
            chords("Stab", "Short Pluck", 60, "...c..c.......c.")
            chords("Drone", "Drifting Pad", 48, "p---------------", 0.6f)
            tune("Sequence", "Glass Bells", 72, "1.5.8.5.7.5.3.5.", 0.6f)
        },
        set("Electronic", "Neon Drive", true, "1 6 3 7") {
            chords("Bass", "Analog Bass", 36, "1-1-8-1-1-1-8-1-", 0.86f)
            chords("Pad", "Wide Pad", 60, "c---------------", 0.6f)
            chords("Arpeggio", "Echo Pluck", 60, "1-5-8-5-x-8-5-3-")
            chords("Brass", "Synth Brass", 60, "c-----c---------")
            tune("Lead", "Hollow Lead", 60, "5-----7-8------- 8-----7-5---3--- 5-----7-9---8-7- 7---------------")
        },
        set("Electronic", "Undertow", true, "1 1 6 7") {
            chords("Reese Bass", "Reese Bass", 36, "1---------1---5-", 0.86f)
            chords("Wobble", "Wobble Bass", 36, "1-----1---1-----", 0.86f)
            chords("Pad", "Overtone Choir", 60, "c---------------", 0.55f)
            tune("Keys", "FM Electric Piano", 60, "8-..7-..5-..7-.. 8-..9-..7-..5-.. a-..8-..6-..8-.. 9-..7-..5-..4-..")
        },
        set("Jazz", "Late Set", false, "2 5 1 6", true, threes = true) {
            tune("Walking Bass", "Upright Bass", 36, "2--4--6--5-- 5--4--3--2-- 1--3--5--6-- 6--5--4--3--", 0.8f)
            chords("Piano", "Grand Piano", 60, "c----c------ ..c-----c---", 0.62f)
            chords("Guitar", "Warm Nylon Guitar", 48, "c-.c-.c-.c-.", 0.6f)
            tune("Tenor Sax", "Tenor Saxophone", 48, "9--8-6-----. 7--6-5-4---- 5--3-1-----. 6--8-a-9----")
            tune("Trumpet", "Trumpet", 60, "....4-6--8-- 9--7-5------ ....3-5--7-- 8--6-3------", 0.68f)
        },
        set("Blues", "Crossroads", true, "1 4 1 5", true, threes = true) {
            chords("Bass", "Bass Guitar", 36, "1-.1-.3-.5-.", 0.82f)
            chords("Shuffle Guitar", "Crunch Guitar", 48, "p-pp-pp-pp-p", 0.8f)
            chords("Organ", "Drawbar Organ", 60, "...c-....c-.", 0.62f)
            tune("Harmonica", "Harmonica", 60, "8--7-5-4-3-- 4--6-8------ 8--a-8-7-5-- 5--4-3-1----")
            tune("Lead Guitar", "Lead Guitar", 60, "5-78--a-87-- 8-64--4-6--- a-87-5-4-3-- 5---7-5-----", 0.8f)
        },
        set("Funk", "Side Street", true, "1 1 4 4", true) {
            chords("Bass", "Clean Studio Bass", 36, "1..1..8-.7.1..5.", 0.86f)
            chords("Guitar", "Glass Clean Guitar", 60, "..cc..c...cc.c..", 0.68f)
            chords("Clav", "Harpsichord", 60, "1.8..71..5.7.8..", 0.68f)
            chords("Organ", "Drawbar Organ", 60, "c---..c...c-----", 0.6f)
            chords("Horns", "Trumpet", 60, "c.........c.c--- ................", 0.75f)
            chords("Baritone Sax", "Baritone Saxophone", 48, "1..1....1..1..8.", 0.8f)
        },
        set("Latin", "Sea Breeze", false, "2 5 1 1", true) {
            chords("Bass", "Upright Bass", 36, "1-----5-5-----1-", 0.78f)
            chords("Nylon Guitar", "Warm Nylon Guitar", 48, "c--c--c---c--c--", 0.62f)
            chords("Keys", "Spacious Electric Piano", 60, "..c---c-..c-----", 0.58f)
            tune("Flute", "Flute", 72, "4-----6-8-----6- 5-----4-2------- 3-----5-7-----5- 3---------------", 0.65f)
            tune("Alto Sax", "Alto Saxophone", 60, "6---4---2---4--- 7-----5-4------- 5---3---7------- 5---------------", 0.68f)
        },
        set("Latin", "Plaza", true, "1 4 5 1") {
            chords("Bass", "Upright Bass", 36, "...1--5-...1--5-", 0.82f)
            chords("Montuno", "Grand Piano", 60, "1.35.8.53.5.8.5.", 0.74f)
            chords("Nylon Guitar", "Classical Guitar", 48, "1-c-c-1-..c-c-5-", 0.7f)
            chords("Trumpets", "Trumpet", 60, "......c.c---....", 0.78f)
            chords("Marimba", "Marimba", 60, "1-3-5-8-5-3-5-3-", 0.7f)
        },
        set("Reggae", "Island Time", false, "1 4 1 5") {
            chords("Bass", "Bass Guitar", 36, "1---3-5-..1-5---", 0.85f)
            chords("Skank", "Glass Clean Guitar", 60, "....c.......c...", 0.7f)
            chords("Organ", "Drawbar Organ", 60, "..c...c...c...c.", 0.58f)
            chords("Steel Drum", "Steel Drum", 60, "1-3-5---8-5-3---", 0.7f)
            tune("Horns", "Trombone", 48, "5---6-5-3------- 6---8-6-4------- 5---6-5-3------- 2---4---5-------", 0.75f)
        },
        set("Country", "Back Porch", false, "1 4 5 1") {
            chords("Bass", "Upright Bass", 36, "1-------5-------", 0.82f)
            chords("Banjo Roll", "Banjo", 60, "1358531815385318", 0.7f)
            chords("Acoustic Guitar", "Acoustic Guitar", 48, "1---c---5---c-c-", 0.72f)
            tune("Fiddle", "Solo Violin", 60, "5-6-8---a---8-6- 8-6-4---6------- 9-8-7---5---7--- 8---------------")
            tune("Harmonica", "Harmonica", 60, "8-----a-----8--- 6-----8--------- 7-----9-----7--- 8---------------", 0.65f)
        },
        set("Cinematic", "Far Shore", true, "1 6 3 7") {
            chords("Ostinato", "String Section", 60, "1.1.5.1.8.1.5.1.", 0.72f)
            chords("Basses", "Dark Strings", 36, "1---------------", 0.75f)
            chords("Horns", "Hall Horn", 48, "1-------5-------", 0.75f)
            chords("Choir", "Hall Choir Aah", 60, "c---------------", 0.66f)
            chords("Piano", "Cinematic Piano", 60, "1---5---8---5---")
            tune("Cello", "Chamber Cello", 48, "5-------4---3--- 3-------1------- 5-------7---5--- 4-------2-------")
        },
        set("Cinematic", "Gathering", true, "1 1 6 5") {
            chords("Pizzicato", "Hall Pizzicato", 60, "1...5...3...5...", 0.7f)
            chords("Pulse", "Slow Strings", 48, "p-------p-------", 0.7f)
            tune("Oboe", "Oboe", 60, "5-----4-3---2--- 1--------------- 3-----4-5---6--- 5---------------", 0.65f)
            chords("Tuba", "Tuba", 36, "1-------1-------", 0.75f)
            chords("Harp", "Harp", 60, "1-3-5-8-x-8-5-3-", 0.62f)
        },
        set("Ambient", "Still Water", false, "1 6 4 1", true) {
            chords("Pad", "Drifting Pad", 60, "c---------------", 0.55f)
            chords("Handpan", "Hall Handpan", 60, "1---5-8---x-5---", 0.65f)
            chords("Harp", "Harp", 60, "1-5-8-x---------", 0.55f)
            tune("Bells", "Glass Garden", 72, "5-------3------- ....6-------5--- 4-------1------- ........2-------", 0.5f)
            tune("Erhu", "Hall Erhu", 60, "5-------6-5-3--- 1-----------3--- 4-------6-8-6--- 5---------------", 0.6f)
        },
        set("World", "Silk Thread", true, "1 1 4 1") {
            chords("Zither", "Dan Tranh", 60, "1-5-8-5-x-8-5-3-", 0.7f)
            tune("Erhu", "Hall Erhu", 60, "8---7-5-4---5--- 3-----4-5------- 4---5-7-8---7--- 5---------------", 0.7f)
            tune("Kalimba", "Kalimba", 60, "1-3-5-3-7-5-3-5-", 0.68f)
            chords("Drone", "Slow Strings", 48, "p---------------", 0.55f)
        },
        set("Classical", "Carousel", false, "1 4 5 1", meter = TimeSignature(3, 4)) {
            chords("Bass", "Hall Pizzicato", 48, "1-----------", 0.75f)
            chords("Piano", "Concert Grand", 60, "1---c---c---", 0.62f)
            chords("Harp", "Harp", 60, "1-3-5-8-5-3-", 0.62f)
            tune("Violin", "Chamber Violin", 60, "a-------9-8- 6-------8--- 9-------b-9- 8-----------")
            tune("Clarinet", "Warm Clarinet", 60, "5---3---5--- 6---4---6--- 7---5---4--- 3-----------", 0.68f)
            chords("Accordion", "Accordion", 60, "....c-..c-..", 0.6f)
        },
    ).flatten() + Beats.map { b ->
        val s = SoundLibrary.first { it.name == kitFor(b.style) }
        // Four bars of it, however long the beat is, or a whole number of times if it is longer.
        val times = maxOf(1, (4 * b.meter!!.barLength / b.beats + 1e-6).toInt())
        SongLoop("${b.name} Drums".replace("drums Drums", "Drums"), b.style.label, Region(0, 0.0, b.beats * times, pattern = b.pattern.on(s.instrument)), s.instrument, s.effects, meter = b.meter, sound = s.name)
    }
}
