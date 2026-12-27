package com.riffforge.audio

import com.riffforge.model.*
import java.io.File

/** Tells one engine about a project: the live one if [target] is 0, else one made for exporting. */
internal class EngineLink(private val target: Long) {

    /** Sends the controls that differ. [neural] is called when a channel's Neural Amp may have changed. */
    fun sendControls(old: Project?, new: Project, neural: (slot: Int, EffectSlot?) -> Unit) {
        if (old?.bpm != new.bpm) NativeEngine.setBpm(target, new.bpm.toDouble())
        if (old?.timeSignature != new.timeSignature) NativeEngine.setTimeSignature(target, new.timeSignature.numerator, new.timeSignature.denominator)
        if (old?.masterGain != new.masterGain) NativeEngine.setMasterGain(target, new.masterGain)
        for (slot in 0..MasterSlot) {
            val before = old?.channels?.find { it.slot == slot }
            val now = new.channels.find { it.slot == slot }
            if (before !== now || old == null) sendChannel(slot, before, now, neural)
        }
    }

    private fun sendChannel(slot: Int, before: Track?, now: Track?, neural: (Int, EffectSlot?) -> Unit) {
        // Only the live engine is played by hand.
        if (target == 0L && before?.arping != now?.arping) NativeEngine.setArp(slot, now?.arping?.encode() ?: 0)
        val was = before?.drums.orEmpty(); val drums = now?.drums.orEmpty()
        if (was != drums) (was.keys + drums.keys).forEach { n ->
            val d = drums[n]
            if (d != was[n]) NativeEngine.setDrum(target, slot, n, d?.kit?.ordinal ?: -1, d?.piece ?: -1, d?.muted == true, d?.let { FloatArray(DrumParam.entries.size) { i -> d[DrumParam.entries[i]] } })
        }
        if (now == null) {
            neural(slot, null)
            NativeEngine.setFxChain(target, slot, 0)
            NativeEngine.setTrackMix(target, slot, 0f, 0f, false, false)
            NativeEngine.setRouting(target, slot, -1, FloatArray(MaxBuses))
            return
        }
        if (before?.instrument != now.instrument) NativeEngine.setInstrument(target, slot, now.instrument.ordinal)
        if (now.instrument.isPatched && (before?.synth != now.synth || before.instrument != now.instrument))
            NativeEngine.setSynth(target, slot, FloatArray(SynthParam.entries.size) { i -> SynthParam.entries[i].let { now.synth[it] ?: AudioController.range(it).default } })
        NativeEngine.setTrackMix(target, slot, now.gain, now.pan, now.muted, now.soloed)
        NativeEngine.setRouting(target, slot, now.output?.minus(MaxTracks) ?: -1, FloatArray(MaxBuses) { (now.sends[MaxTracks + it] ?: 0f) * if (MaxTracks + it in now.preSends) -1 else 1 })
        if (before?.effects == now.effects) return
        // Values first, so a newly added effect never runs with another track's leftovers.
        neural(slot, now.effects.find { it.type == EffectType.Neural })
        now.effects.forEach { e ->
            e.type.params.indices.forEach { p -> NativeEngine.setFxParam(target, slot, e.type.ordinal, p, e.values[p] ?: AudioController.range(e.type, p).default) }
        }
        NativeEngine.setFxChain(target, slot, now.effects.take(MaxInserts).foldIndexed(0L) { i, chain, e ->
            chain or ((e.type.ordinal + 1L or (if (e.bypassed) 0x80L else 0L)) shl (8 * i))
        })
    }

    /** Bends and slides are timed in seconds, so a new tempo needs the notes worked out again. */
    fun sameArrangement(a: Project, b: Project): Boolean {
        val parts = { p: Project -> p.channels.map { listOf(it.slot, it.regions, it.cells, it.strings, it.instrument.isStringed, it.heardAutomation, it.instrument.isKit, it.samples, it.sampleZones, it.bendRange, it.arping) } }
        return a.bpm == b.bpm && a.timeSignature == b.timeSignature && a.tempoChanges == b.tempoChanges && a.meterChanges == b.meterChanges &&
            ((a.tracks === b.tracks && a.buses === b.buses && a.master === b.master) || parts(a) == parts(b))
    }

    /** [flexed] gives the audio to play for a piece with a plan: a name the engine knows and how far in, or null for the file itself. */
    fun sendArrangement(project: Project, audioDir: File, flexed: (Piece, FlexPlan) -> Pair<String, Double>?) {
        val silent = project.tracks.filter { !it.instrument.hasAudio }.map { it.slot }
        val notes = project.flatten().filter { it.slot !in silent }
        val files = ArrayList(project.audioFiles())
        val song = project.encodeSong(files) { p ->
            p.plan?.let { flexed(p, it) }?.also { if (it.first !in files) files += it.first } ?: (p.clip.file to p.source(project.tempo, p.start))
        }
        NativeEngine.setArrangement(
            target,
            DoubleArray(notes.size * 2) { if (it % 2 == 0) notes[it / 2].start else notes[it / 2].end },
            IntArray(notes.size) { notes[it].let { n -> (n.slot shl 16) or (n.pitch shl 8) or n.articulation.ordinal } },
            FloatArray(notes.size) { notes[it].velocity },
            ArrayList<Float>(notes.size * 8).also { out -> notes.forEach { it.technique.encodeTo(out) } }.toFloatArray(),
            song, Array(files.size) { if (files[it].startsWith("flex:")) files[it] else File(audioDir, files[it]).path },
        )
    }
}
