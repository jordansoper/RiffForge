package com.riffforge.model

/** What to write when a song is exported in parts. */
enum class StemKind(val label: String, val about: String) {
    Tracks("Every track", "One file for each track, after its own plug-ins, volume and pan. Buses, sends and the stereo output's plug-ins are left out."),
    Outputs("Stems for mixing", "One file for each track, stack or bus that plays into the stereo output. Together they make the whole mix, before the stereo output's plug-ins and volume."),
}

/** An engine channel, and the file to put it in. */
data class Stem(val slot: Int, val file: String)

/** What there is to write. Tracks that are muted, empty, or silent because of a solo are left out. */
fun Project.stems(kind: StemKind): List<Stem> {
    val p = mixed()
    val solo = p.tracks.any { it.soloed }
    val heard = p.tracks.filter { t -> t.instrument.hasAudio && !t.muted && (!solo || t.soloed) && t.sounding.isNotEmpty() }
    val chosen = if (kind == StemKind.Tracks) heard else {
        val fed = heard.flatMap { t -> listOfNotNull(t.output) + t.sends.filterValues { it > 0f }.keys }.toSet()
        heard.filter { it.output == null } + p.buses.filter { it.slot in fed && !it.muted }
    }
    return chosen.mapIndexed { i, t -> Stem(t.slot, "%02d %s.wav".format(i + 1, t.name.fileName())) }
}

/** With nothing in it that a file system could object to. */
fun String.fileName() = replace(Regex("[^\\p{L}\\p{N} ._()-]"), "_").trim(' ', '.').take(60).ifEmpty { "Untitled" }
