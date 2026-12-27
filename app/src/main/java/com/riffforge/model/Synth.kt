package com.riffforge.model

import kotlin.math.roundToInt

/**
 * What the synthesizer and the sampler can be set to. The order is shared with cpp/core/Synth.h, which also owns the
 * ranges, and the names are saved in projects: append only.
 */
enum class SynthParam(val spec: ParamSpec) {
    Osc1Shape(ParamSpec("Wave", choices = Choices.Waves)), Osc1Tune(ParamSpec("Tune", "st")), Osc1Fine(ParamSpec("Fine", "ct")), Osc1Width(ParamSpec("Pulse width", "%")), Osc1Level(ParamSpec("Level", "%")),
    Osc2Shape(ParamSpec("Wave", choices = Choices.Waves)), Osc2Tune(ParamSpec("Tune", "st")), Osc2Fine(ParamSpec("Fine", "ct")), Osc2Width(ParamSpec("Pulse width", "%")), Osc2Level(ParamSpec("Level", "%")),
    SubLevel(ParamSpec("Sub", "%")), NoiseLevel(ParamSpec("Noise", "%")), Fm(ParamSpec("FM", "%")), Unison(ParamSpec("Unison", "×")), Detune(ParamSpec("Detune", "ct")), Spread(ParamSpec("Spread", "%")),
    FilterType(ParamSpec("Type", choices = listOf("Low 24", "Low 12", "Band", "High"))), Cutoff(ParamSpec("Cutoff", "Hz", log = true)), Resonance(ParamSpec("Resonance", "%")), Drive(ParamSpec("Drive", "%")),
    FilterEnv(ParamSpec("Envelope", "oct")), KeyTrack(ParamSpec("Key follow", "%")), FilterVelocity(ParamSpec("Velocity", "%")),
    FilterAttack(ParamSpec("Attack", "ms", log = true)), FilterDecay(ParamSpec("Decay", "ms", log = true)), FilterSustain(ParamSpec("Sustain", "%")), FilterRelease(ParamSpec("Release", "ms", log = true)), EnvPitch(ParamSpec("To pitch", "st")),
    Attack(ParamSpec("Attack", "ms", log = true)), Decay(ParamSpec("Decay", "ms", log = true)), Sustain(ParamSpec("Sustain", "%")), Release(ParamSpec("Release", "ms", log = true)), Velocity(ParamSpec("Velocity", "%")),
    Lfo1Shape(ParamSpec("Wave", choices = Choices.LfoWaves)), Lfo1Rate(ParamSpec("Rate", "Hz", log = true)), Lfo1Sync(ParamSpec("Sync", choices = Choices.Sweeps)), Lfo1Target(ParamSpec("Moves", choices = Choices.LfoTargets)), Lfo1Amount(ParamSpec("Amount", "%")), Lfo1Fade(ParamSpec("Fade-in", "ms")),
    Lfo2Shape(ParamSpec("Wave", choices = Choices.LfoWaves)), Lfo2Rate(ParamSpec("Rate", "Hz", log = true)), Lfo2Sync(ParamSpec("Sync", choices = Choices.Sweeps)), Lfo2Target(ParamSpec("Moves", choices = Choices.LfoTargets)), Lfo2Amount(ParamSpec("Amount", "%")), Lfo2Fade(ParamSpec("Fade-in", "ms")),
    Mode(ParamSpec("Keys", choices = listOf("Poly", "Mono", "Legato"))), Glide(ParamSpec("Glide", "ms")), Volume(ParamSpec("Volume", "dB")),
    OneShot(ParamSpec("Plays", choices = listOf("While held", "To the end"))), Turns(ParamSpec("Same key", choices = listOf("Together", "In turn"))),
    Engine(ParamSpec("Kind", choices = listOf("Analog", "Wavetable", "FM"))),
    Table(ParamSpec("Table", choices = listOf("Basic", "Pulse", "Overtones", "Vowels", "Drawbars", "Glass", "Climber", "Folded", "Pushed", "Steps"))), Position(ParamSpec("Position", "%")), PositionEnv(ParamSpec("Envelope", "%")),
    Warp(ParamSpec("Warp", choices = listOf("Off", "Sync", "Bend", "Mirror"))), WarpAmount(ParamSpec("Warp amount", "%")),
    /** What bends what: "2 > 1" is operator 2 bending operator 1. Of each chain only the last is heard. */
    Algorithm(ParamSpec("Order", choices = listOf("4 > 3 > 2 > 1", "3 + 4 > 2 > 1", "3 > 2 > 1, 4 > 1", "4 > 2 + 3 > 1", "2 > 1, 4 > 3", "4 > 1 + 2 + 3", "1, 2, 4 > 3", "1, 2, 3, 4"))), Feedback(ParamSpec("Feedback", "%")), FmVelocity(ParamSpec("Velocity", "%")),
    Op1Ratio(ParamSpec("Ratio", "×")), Op1Fine(ParamSpec("Fine", "ct")), Op1Level(ParamSpec("Level", "%")), Op1Attack(ParamSpec("Attack", "ms", log = true)), Op1Decay(ParamSpec("Decay", "ms", log = true)), Op1Sustain(ParamSpec("Sustain", "%")),
    Op2Ratio(ParamSpec("Ratio", "×")), Op2Fine(ParamSpec("Fine", "ct")), Op2Level(ParamSpec("Level", "%")), Op2Attack(ParamSpec("Attack", "ms", log = true)), Op2Decay(ParamSpec("Decay", "ms", log = true)), Op2Sustain(ParamSpec("Sustain", "%")),
    Op3Ratio(ParamSpec("Ratio", "×")), Op3Fine(ParamSpec("Fine", "ct")), Op3Level(ParamSpec("Level", "%")), Op3Attack(ParamSpec("Attack", "ms", log = true)), Op3Decay(ParamSpec("Decay", "ms", log = true)), Op3Sustain(ParamSpec("Sustain", "%")),
    Op4Ratio(ParamSpec("Ratio", "×")), Op4Fine(ParamSpec("Fine", "ct")), Op4Level(ParamSpec("Level", "%")), Op4Attack(ParamSpec("Attack", "ms", log = true)), Op4Decay(ParamSpec("Decay", "ms", log = true)), Op4Sustain(ParamSpec("Sustain", "%")),
    Grains(ParamSpec("Plays", choices = listOf("The recording", "Grains"))), GrainPosition(ParamSpec("Position", "%")), GrainSpeed(ParamSpec("Speed", "%")), GrainSize(ParamSpec("Length", "ms", log = true)), GrainRate(ParamSpec("A second", log = true)),
    GrainSpray(ParamSpec("Spray", "%")), GrainPitch(ParamSpec("Pitch ±", "st")), GrainSpread(ParamSpec("Spread", "%")), GrainBack(ParamSpec("Backwards", "%"));

    /** As a control that automation can move. */
    val target: Pair<EffectType?, Int> get() = null to SynthControls + ordinal
}

/** Channel controls from here on are [SynthParam]s, by ordinal. */
const val SynthControls = 100

fun synthParam(target: Pair<EffectType?, Int>) = if (target.first == null) SynthParam.entries.getOrNull(target.second - SynthControls) else null

/** [engines] of the synthesizer it belongs to; null is a section for the sampler too. */
class SynthSection(val name: String, val params: List<SynthParam>, val engines: Set<Int>? = null)
const val AnalogEngine = 0
const val WaveEngine = 1
const val FmEngine = 2
private val AnyEngine = setOf(AnalogEngine, WaveEngine, FmEngine)

private fun span(from: SynthParam, to: SynthParam) = SynthParam.entries.subList(from.ordinal, to.ordinal + 1)
val SynthSections = listOf(
    SynthSection("Sound", listOf(SynthParam.Engine), AnyEngine),
    SynthSection("Grains", span(SynthParam.Grains, SynthParam.GrainBack)),
    SynthSection("Wavetable", span(SynthParam.Table, SynthParam.WarpAmount), setOf(WaveEngine)),
    SynthSection("Operators", span(SynthParam.Algorithm, SynthParam.FmVelocity), setOf(FmEngine)),
    SynthSection("Operator 1", span(SynthParam.Op1Ratio, SynthParam.Op1Sustain), setOf(FmEngine)),
    SynthSection("Operator 2", span(SynthParam.Op2Ratio, SynthParam.Op2Sustain), setOf(FmEngine)),
    SynthSection("Operator 3", span(SynthParam.Op3Ratio, SynthParam.Op3Sustain), setOf(FmEngine)),
    SynthSection("Operator 4", span(SynthParam.Op4Ratio, SynthParam.Op4Sustain), setOf(FmEngine)),
    SynthSection("Oscillator 1", span(SynthParam.Osc1Shape, SynthParam.Osc1Level), AnyEngine),
    SynthSection("Oscillator 2", span(SynthParam.Osc2Shape, SynthParam.Osc2Level), setOf(AnalogEngine, WaveEngine)),
    SynthSection("Mix and unison", span(SynthParam.SubLevel, SynthParam.Spread), AnyEngine),
    SynthSection("Volume envelope", span(SynthParam.Attack, SynthParam.Velocity)),
    SynthSection("Filter", span(SynthParam.FilterType, SynthParam.FilterVelocity)),
    SynthSection("Filter envelope", span(SynthParam.FilterAttack, SynthParam.EnvPitch)),
    SynthSection("LFO 1", span(SynthParam.Lfo1Shape, SynthParam.Lfo1Fade)),
    SynthSection("LFO 2", span(SynthParam.Lfo2Shape, SynthParam.Lfo2Fade)),
    SynthSection("Playing", span(SynthParam.Mode, SynthParam.Turns)),
)

/** What there is to set with the settings at [value]: the sampler has no oscillators, and each way of making sound its own. */
fun Instrument.synthParams(s: SynthSection, value: (SynthParam) -> Float): List<SynthParam> {
    val on = { p: SynthParam -> value(p) > 0.5f }; val engine = value(SynthParam.Engine).roundToInt()
    return when {
        !isPatched -> emptyList()
        this == Instrument.Sampler -> if (s.engines != null) emptyList() else s.params.filter { it != SynthParam.Glide && (it !in GrainKnobs || on(SynthParam.Grains)) && (it != SynthParam.OneShot || !on(SynthParam.Grains)) }
        s.engines != null && engine !in s.engines -> emptyList()
        // These have waves of their own, but the oscillator's pitch and level still count.
        engine == WaveEngine && SynthParam.Osc1Shape in s.params -> listOf(SynthParam.Osc1Tune, SynthParam.Osc1Fine, SynthParam.Osc1Level)
        engine == FmEngine && SynthParam.Osc1Shape in s.params -> listOf(SynthParam.Osc1Tune, SynthParam.Osc1Fine)
        SynthParam.WarpAmount in s.params -> if (on(SynthParam.Warp)) s.params else s.params - SynthParam.WarpAmount
        else -> s.params - setOf(SynthParam.OneShot, SynthParam.Turns) - (if (engine == FmEngine) setOf(SynthParam.Fm) else emptySet()) - span(SynthParam.Grains, SynthParam.GrainBack)
    }
}
private val GrainKnobs = span(SynthParam.GrainPosition, SynthParam.GrainBack).toSet()

/** Settings by name; what is not in it is at its default. */
class SynthPatch(val name: String, val values: Map<SynthParam, Float>)

private fun patch(name: String, vararg v: Pair<SynthParam, Number>) = SynthPatch(name, v.associate { it.first to it.second.toFloat() })

val SynthPatches: List<SynthPatch> = buildList {
    val sine = 0; val triangle = 1; val saw = 2; val square = 3
    add(patch("Super Saw", SynthParam.Unison to 7, SynthParam.Detune to 22, SynthParam.Spread to 100, SynthParam.Osc2Level to 45, SynthParam.Osc2Tune to 12, SynthParam.Cutoff to 9000, SynthParam.Release to 350))
    add(patch("Analog Bass", SynthParam.Osc2Shape to square, SynthParam.Osc2Level to 50, SynthParam.SubLevel to 45, SynthParam.Cutoff to 260, SynthParam.Resonance to 25, SynthParam.FilterEnv to 3.2, SynthParam.FilterDecay to 350, SynthParam.Drive to 15, SynthParam.Mode to 1, SynthParam.Release to 90))
    add(patch("Acid Line", SynthParam.Cutoff to 300, SynthParam.Resonance to 82, SynthParam.FilterEnv to 3.5, SynthParam.FilterDecay to 300, SynthParam.FilterVelocity to 40, SynthParam.Drive to 35, SynthParam.Mode to 2, SynthParam.Glide to 60, SynthParam.Volume to -3))
    add(patch("Reese Bass", SynthParam.Unison to 3, SynthParam.Detune to 28, SynthParam.Spread to 40, SynthParam.Osc2Level to 70, SynthParam.Osc2Fine to -18, SynthParam.SubLevel to 40, SynthParam.Cutoff to 900, SynthParam.Resonance to 15, SynthParam.Mode to 1, SynthParam.Glide to 50, SynthParam.Release to 120))
    add(patch("Wobble Bass", SynthParam.Osc2Shape to square, SynthParam.Osc2Level to 60, SynthParam.SubLevel to 50, SynthParam.Cutoff to 500, SynthParam.Resonance to 45, SynthParam.Drive to 40, SynthParam.Lfo1Target to 1, SynthParam.Lfo1Sync to 4, SynthParam.Lfo1Amount to 45, SynthParam.Mode to 1))
    add(patch("Deep Sub", SynthParam.Osc1Shape to sine, SynthParam.Osc1Level to 100, SynthParam.Drive to 20, SynthParam.EnvPitch to 12, SynthParam.FilterDecay to 60, SynthParam.Mode to 1, SynthParam.Release to 150))
    add(patch("Slow Strings", SynthParam.Unison to 5, SynthParam.Detune to 14, SynthParam.Spread to 90, SynthParam.Osc2Level to 50, SynthParam.Osc2Fine to 9, SynthParam.Cutoff to 3200, SynthParam.FilterType to 1, SynthParam.Attack to 450, SynthParam.Release to 1400, SynthParam.Volume to -2))
    add(patch("Drifting Pad", SynthParam.Osc1Shape to triangle, SynthParam.Osc2Shape to saw, SynthParam.Osc2Level to 40, SynthParam.Unison to 4, SynthParam.Detune to 18, SynthParam.Spread to 100, SynthParam.NoiseLevel to 3, SynthParam.Cutoff to 1100, SynthParam.Resonance to 20,
        SynthParam.Attack to 900, SynthParam.Release to 2500, SynthParam.Lfo2Amount to 22, SynthParam.Lfo2Rate to 0.12))
    add(patch("Synth Brass", SynthParam.Osc2Level to 75, SynthParam.Unison to 2, SynthParam.Detune to 8, SynthParam.Cutoff to 500, SynthParam.FilterEnv to 3, SynthParam.FilterAttack to 45, SynthParam.FilterDecay to 700, SynthParam.FilterSustain to 45, SynthParam.FilterVelocity to 40, SynthParam.Attack to 20, SynthParam.Release to 160))
    add(patch("Hollow Lead", SynthParam.Osc1Shape to square, SynthParam.Osc1Width to 35, SynthParam.Lfo2Target to 3, SynthParam.Lfo2Amount to 30, SynthParam.Lfo2Rate to 0.7, SynthParam.Lfo1Amount to 12, SynthParam.Lfo1Fade to 600, SynthParam.Cutoff to 4500, SynthParam.Mode to 2, SynthParam.Glide to 70, SynthParam.Release to 150))
    add(patch("FM Sweep Lead", SynthParam.Osc2Shape to sine, SynthParam.Osc2Tune to 7, SynthParam.Fm to 25, SynthParam.Lfo2Target to 5, SynthParam.Lfo2Amount to 20, SynthParam.Lfo2Rate to 0.3, SynthParam.Cutoff to 6000, SynthParam.Mode to 1, SynthParam.Glide to 40, SynthParam.Release to 200))
    add(patch("Tine Piano", SynthParam.Osc1Shape to sine, SynthParam.Osc2Shape to sine, SynthParam.Osc2Fine to 0, SynthParam.Osc2Tune to 0, SynthParam.Fm to 32, SynthParam.Decay to 2600, SynthParam.Sustain to 0, SynthParam.Release to 250, SynthParam.Volume to 3))
    add(patch("Glass Bells", SynthParam.Osc1Shape to sine, SynthParam.Osc2Shape to sine, SynthParam.Osc2Tune to 19, SynthParam.Osc2Fine to 4, SynthParam.Fm to 45, SynthParam.Decay to 4500, SynthParam.Sustain to 0, SynthParam.Release to 2500))
    add(patch("Short Pluck", SynthParam.Unison to 3, SynthParam.Detune to 10, SynthParam.Cutoff to 350, SynthParam.FilterEnv to 4.5, SynthParam.FilterDecay to 220, SynthParam.Resonance to 20, SynthParam.Decay to 900, SynthParam.Sustain to 0, SynthParam.Release to 300))
    add(patch("Pocket Console", SynthParam.Osc1Shape to square, SynthParam.Osc1Width to 25, SynthParam.Decay to 300, SynthParam.Sustain to 55, SynthParam.Release to 20, SynthParam.Lfo1Amount to 14, SynthParam.Lfo1Rate to 6, SynthParam.Lfo1Fade to 250))
    add(patch("Random Steps", SynthParam.Osc2Level to 50, SynthParam.Osc2Tune to -12, SynthParam.Cutoff to 900, SynthParam.Resonance to 60, SynthParam.Lfo1Shape to 4, SynthParam.Lfo1Sync to 6, SynthParam.Lfo1Target to 1, SynthParam.Lfo1Amount to 40, SynthParam.Release to 200))
    add(patch("Wind", SynthParam.Osc1Level to 0, SynthParam.NoiseLevel to 70, SynthParam.FilterType to 2, SynthParam.Cutoff to 900, SynthParam.Resonance to 70, SynthParam.KeyTrack to 100, SynthParam.Lfo2Rate to 0.2, SynthParam.Lfo2Amount to 25, SynthParam.Attack to 700, SynthParam.Release to 1800, SynthParam.Volume to 12))
    add(patch("Moving Vowels", SynthParam.Engine to 1, SynthParam.Table to 3, SynthParam.Position to 10, SynthParam.Lfo2Target to 7, SynthParam.Lfo2Amount to 45, SynthParam.Lfo2Rate to 0.15, SynthParam.Unison to 4, SynthParam.Detune to 12, SynthParam.Spread to 100, SynthParam.Attack to 500, SynthParam.Release to 1500, SynthParam.Cutoff to 7000))
    add(patch("Glass Garden", SynthParam.Engine to 1, SynthParam.Table to 5, SynthParam.Position to 20, SynthParam.PositionEnv to 60, SynthParam.FilterDecay to 2500, SynthParam.Unison to 3, SynthParam.Detune to 8, SynthParam.Decay to 5000, SynthParam.Sustain to 20, SynthParam.Release to 2200))
    add(patch("Climbing Bass", SynthParam.Engine to 1, SynthParam.Table to 6, SynthParam.Position to 5, SynthParam.PositionEnv to 55, SynthParam.FilterDecay to 320, SynthParam.SubLevel to 45, SynthParam.Mode to 1, SynthParam.Drive to 20, SynthParam.Release to 110))
    add(patch("Folded Growl", SynthParam.Engine to 1, SynthParam.Table to 7, SynthParam.Position to 25, SynthParam.Lfo1Target to 7, SynthParam.Lfo1Sync to 4, SynthParam.Lfo1Amount to 60, SynthParam.SubLevel to 50, SynthParam.Mode to 1, SynthParam.Drive to 30, SynthParam.Cutoff to 5000, SynthParam.Release to 120))
    add(patch("Sync Lead", SynthParam.Engine to 1, SynthParam.Table to 0, SynthParam.Position to 66, SynthParam.Warp to 1, SynthParam.WarpAmount to 45, SynthParam.Lfo1Amount to 10, SynthParam.Lfo1Fade to 500, SynthParam.Lfo1Rate to 5.5, SynthParam.Mode to 2, SynthParam.Glide to 60, SynthParam.Cutoff to 9000, SynthParam.Release to 200))
    add(patch("Overtone Choir", SynthParam.Engine to 1, SynthParam.Table to 2, SynthParam.Position to 15, SynthParam.Lfo2Target to 7, SynthParam.Lfo2Amount to 30, SynthParam.Lfo2Rate to 0.08, SynthParam.Unison to 5, SynthParam.Detune to 16, SynthParam.Spread to 100, SynthParam.Attack to 900, SynthParam.Release to 2600))
    add(patch("Broken Steps", SynthParam.Engine to 1, SynthParam.Table to 9, SynthParam.Position to 60, SynthParam.Lfo1Target to 7, SynthParam.Lfo1Shape to 4, SynthParam.Lfo1Sync to 6, SynthParam.Lfo1Amount to 70, SynthParam.Decay to 1200, SynthParam.Sustain to 40, SynthParam.Release to 250))
    add(patch("FM Electric Piano", SynthParam.Engine to 2, SynthParam.Algorithm to 4, SynthParam.Op2Ratio to 14, SynthParam.Op2Level to 28, SynthParam.Op2Decay to 350, SynthParam.Op2Sustain to 0, SynthParam.Op3Ratio to 1, SynthParam.Op3Level to 75, SynthParam.Op3Decay to 3200, SynthParam.Op3Sustain to 0, SynthParam.Op4Ratio to 1, SynthParam.Op4Level to 34, SynthParam.Op4Decay to 2200, SynthParam.Op4Sustain to 0, SynthParam.Op1Level to 70, SynthParam.Op1Decay to 2600, SynthParam.Op1Sustain to 0, SynthParam.FmVelocity to 70, SynthParam.Release to 250, SynthParam.Volume to 2))
    add(patch("FM Bell", SynthParam.Engine to 2, SynthParam.Algorithm to 4, SynthParam.Op2Ratio to 3.5, SynthParam.Op2Level to 48, SynthParam.Op2Decay to 4000, SynthParam.Op2Sustain to 0, SynthParam.Op3Ratio to 2, SynthParam.Op3Level to 45, SynthParam.Op3Decay to 2500, SynthParam.Op3Sustain to 0, SynthParam.Op4Ratio to 7.1, SynthParam.Op4Level to 35, SynthParam.Op4Decay to 1500, SynthParam.Op4Sustain to 0, SynthParam.Decay to 6000, SynthParam.Sustain to 0, SynthParam.Release to 3500))
    add(patch("FM Bass", SynthParam.Engine to 2, SynthParam.Algorithm to 0, SynthParam.Op2Ratio to 1, SynthParam.Op2Level to 52, SynthParam.Op2Decay to 380, SynthParam.Op2Sustain to 25, SynthParam.Op3Ratio to 2, SynthParam.Op3Level to 30, SynthParam.Op3Decay to 160, SynthParam.Op3Sustain to 0, SynthParam.Op4Ratio to 1, SynthParam.Op4Level to 20, SynthParam.Feedback to 40, SynthParam.Mode to 1, SynthParam.FmVelocity to 60, SynthParam.Release to 80))
    add(patch("FM Brass", SynthParam.Engine to 2, SynthParam.Algorithm to 0, SynthParam.Op2Ratio to 1, SynthParam.Op2Level to 50, SynthParam.Op2Attack to 70, SynthParam.Op2Decay to 900, SynthParam.Op2Sustain to 75, SynthParam.Op3Level to 0, SynthParam.Op4Level to 0, SynthParam.Attack to 35, SynthParam.FmVelocity to 60, SynthParam.Lfo1Amount to 8, SynthParam.Lfo1Fade to 700, SynthParam.Release to 180))
    add(patch("FM Organ", SynthParam.Engine to 2, SynthParam.Algorithm to 7, SynthParam.Op1Ratio to 0.5, SynthParam.Op2Ratio to 1, SynthParam.Op2Level to 90, SynthParam.Op2Sustain to 100, SynthParam.Op3Ratio to 2, SynthParam.Op3Level to 60, SynthParam.Op3Sustain to 100, SynthParam.Op4Ratio to 3, SynthParam.Op4Level to 45, SynthParam.Op4Sustain to 100, SynthParam.Feedback to 15, SynthParam.Release to 40))
    add(patch("FM Marimba", SynthParam.Engine to 2, SynthParam.Algorithm to 4, SynthParam.Op2Ratio to 4, SynthParam.Op2Level to 35, SynthParam.Op2Decay to 90, SynthParam.Op2Sustain to 0, SynthParam.Op3Ratio to 4, SynthParam.Op3Level to 25, SynthParam.Op3Decay to 250, SynthParam.Op3Sustain to 0, SynthParam.Decay to 900, SynthParam.Sustain to 0, SynthParam.Release to 500))
}

fun Project.setSynth(trackId: Long, values: Map<SynthParam, Float>) = updateTrack(trackId) { it.copy(synth = values) }
