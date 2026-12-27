package com.riffforge.model

import kotlinx.serialization.Serializable

/** Ordinals are shared with cpp/core/EngineCore.h, names are saved. Append only. */
enum class ClickSound(val label: String) { Beep("Beep"), Wood("Woodblock"), Tick("Tick"), Bell("Cowbell") }

/** How the metronome sounds, in every project: [division] clicks to a beat, and whether the first beat of a bar [accent] stands out. */
@Serializable data class Click(
    val level: Float = 1f, val sound: ClickSound = ClickSound.Beep, val division: Int = 1, val accent: Boolean = true,
    /** Silent unless something is being recorded. */
    val onlyRecording: Boolean = false,
    /** The bars that are counted in. */
    val countBars: Int = 1,
)

val ClickDivisions = listOf("Beats" to 1, "Halves" to 2, "Triplets" to 3, "Quarters" to 4)
