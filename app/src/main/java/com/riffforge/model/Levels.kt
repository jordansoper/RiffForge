package com.riffforge.model

import kotlinx.serialization.Serializable
import kotlin.math.max
import kotlin.math.pow

/*
 * A line drawn over a recording that makes parts of it louder or softer. It belongs to the sound rather than to the
 * song: points are kept by the moment of the file they are over, so they go along with whatever is done to the region.
 */

/** [at] seconds into the file, by [db] decibels. In between are straight lines, and before the first and after the last it stays. */
@Serializable data class LevelPoint(val at: Double, val db: Float)

/** As low as the line goes, which is silence. Known to Level::kSilent in cpp/core/Arrangement.h. */
const val Silent = -60f
const val Loudest = 12f

fun List<LevelPoint>.dbAt(source: Double): Float {
    if (isEmpty()) return 0f
    val i = indexOfFirst { it.at > source }
    if (i < 0) return last().db
    if (i == 0) return first().db
    val a = this[i - 1]; val b = this[i]
    return a.db + (b.db - a.db) * ((source - a.at) / (b.at - a.at)).toFloat()
}

/** How much louder than in the file a moment of it is played. */
fun AudioClip.gainAt(source: Double): Float = if (levels.isEmpty()) gain else levels.dbAt(source).let { if (it <= Silent) 0f else gain * 10f.pow(it / 20) }

/** With a point there, in place of any other within a hundredth of a second. */
fun List<LevelPoint>.withPoint(p: LevelPoint) = (filter { kotlin.math.abs(it.at - p.at) >= 0.01 } + p.copy(at = max(0.0, p.at), db = p.db.coerceIn(Silent, Loudest))).sortedBy { it.at }

fun Project.setLevels(id: Long, points: List<LevelPoint>): Project = updateRegion(id) { r -> r.copy(clip = r.clip?.copy(levels = points)) }

/** The beat of the song on which a moment of the file is heard, as [Piece.source] the other way around. */
fun Piece.beat(tempo: TempoMap, source: Double): Double = clip.flex?.let { origin + it.beat(source) } ?: tempo.beat(tempo.seconds(origin) + source - clip.offset)
/** All of a region with one recording. */
fun Region.piece(): Piece? = clip?.let { Piece(id, start, end, it) }

/** The line over a piece for the engine: seconds from where it starts, and decibels. */
internal fun Piece.encodeLevels(tempo: TempoMap): List<Double> {
    if (clip.levels.isEmpty()) return emptyList()
    val zero = tempo.seconds(start); val end = tempo.seconds(end) - zero
    // Where Flex or the tempo bends time, a line that is straight in the file is not straight as it is heard.
    val bends = clip.flex?.let { f -> f.markers.map { it.at } + tempo.changesBetween(start, this.end).map { source(tempo, it) } }.orEmpty()
    val all = (clip.levels + bends.map { LevelPoint(it, clip.levels.dbAt(it)) }).sortedBy { it.at }.map { tempo.seconds(beat(tempo, it.at)) - zero to it.db }
    // Of what lies outside only the nearest on either side matters.
    val first = max(0, all.indexOfLast { it.first <= 0 }); val last = all.indexOfFirst { it.first >= end }.let { if (it < 0) all.lastIndex else it }
    return all.subList(minOf(first, last), max(first, last) + 1).flatMap { listOf(it.first, it.second.toDouble()) }
}
