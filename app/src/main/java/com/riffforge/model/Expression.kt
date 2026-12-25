package com.riffforge.model

import kotlinx.serialization.Serializable

enum class Bend(val label: String, val tag: String) {
    None("None", ""), Up("Bend", "B"), UpDown("Bend and release", "BR"), Pre("Pre-bend", "PB"), PreDown("Pre-bend and release", "PBR")
}
enum class Vibrato(val label: String, val tag: String) { None("None", ""), Slight("Slight", "~"), Wide("Wide", "~~") }
enum class SlideIn(val label: String, val tag: String) { None("None", ""), Below("From below", "↗"), Above("From above", "↘") }
enum class SlideOut(val label: String, val tag: String) { None("None", ""), Down("Downwards", "⤵"), Up("Upwards", "⤴") }
enum class Whammy(val label: String, val tag: String) { None("None", ""), Dip("Dip", "dip"), Dive("Dive", "dive"), DiveReturn("Dive and return", "dive↩") }
/** Ordinals are shared with Technique::Stroke in cpp/core/Types.h. */
enum class Stroke(val label: String, val tag: String) { Auto("Auto", ""), Down("Down", "↓"), Up("Up", "↑") }

/** For playing by hand: a trill only between two fingers on a string, however far apart they are. */
const val HeldTrill = -1
val TrillSpeeds = 2f..30f

/** What happens to a guitar or bass note besides how it is struck ([Articulation]). */
@Serializable
data class Expression(
    val bend: Bend = Bend.None,
    /** Semitones. A whole-step "full" bend is 2. */
    val bendBy: Float = 2f,
    val vibrato: Vibrato = Vibrato.None,
    val slideIn: SlideIn = SlideIn.None,
    val slideOut: SlideOut = SlideOut.None,
    val whammy: Whammy = Whammy.None,
    /** Semitones up to the trilled note, 0 for none, or [HeldTrill]. */
    val trill: Int = 0,
    /** Picks per beat, 0 for none. */
    val tremolo: Int = 0,
    val stroke: Stroke = Stroke.Auto,
    /** Palm mutes only: 0 barely touching, 1 choked. */
    val muteDepth: Float = 0.5f,
    val letRing: Boolean = false,
    val rake: Boolean = false,
    /** Milliseconds between the strings of a chord, 0 for all at once. */
    val strum: Int = 0,
    /** Notes a second. */
    val trillSpeed: Float = 12f,
) {
    /** As a note can have it. */
    val written get() = if (trill < 0) copy(trill = 0) else this

    /** Short marks for the editors, in reading order. */
    val marks: String get() = listOfNotNull(
        stroke.tag, "rake".takeIf { rake }, "strum".takeIf { strum > 0 }, slideIn.tag,
        if (bend == Bend.None) null else bend.tag + bendLabel(bendBy),
        vibrato.tag, whammy.tag, "tr$trill".takeIf { trill > 0 }, "trem$tremolo".takeIf { tremolo > 0 }, slideOut.tag, "ring".takeIf { letRing },
    ).filter { it.isNotEmpty() }.joinToString(" ")
}

val BendSizes = listOf(0.5f, 1f, 2f, 3f, 4f)
/** In whole steps, as tab writes it. */
fun bendLabel(semitones: Float) = when (semitones) { 0.5f -> "¼"; 1f -> "½"; 2f -> "1"; 3f -> "1½"; 4f -> "2"; else -> "%.1f".format(semitones / 2) }

/** Alternates down and up strokes over the notes in time order. Notes of a chord share a stroke. */
fun Project.alternateStrokes(regionId: Long, ids: Set<Long>): Project {
    val starts = regionOf(regionId)?.notes.orEmpty().filter { it.id in ids }.map { it.start }.sorted()
        .fold(emptyList<Double>()) { all, s -> if (all.isEmpty() || s - all.last() >= Strum) all + s else all }
    return mapNotes(regionId, ids) { n ->
        val i = starts.indexOfLast { it <= n.start }
        n.copy(expression = n.expression.copy(stroke = if (i % 2 == 0) Stroke.Down else Stroke.Up))
    }
}
