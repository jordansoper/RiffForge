package com.riffforge

import androidx.compose.ui.test.*
import com.riffforge.model.*
import com.riffforge.ui.Pane
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private val synth = Hosted(PluginFormat.Vst3, "ABCD", "Big Synth", "Someone", plays = true, state = "AAEC", knobs = listOf(HostedKnob("7", "Cutoff"), null, HostedKnob("9", "Steps", 4)))
private val verb = Hosted(PluginFormat.Clap, "org.verb", "Big Verb")

/** Plug-ins from other makers, as a project has them. */
class HostedModelTest {
    private val p = Project().addTrack(Instrument.Synth).addTrack(Instrument.Lead)

    @Test fun `there is room for as many as a channel takes, and they are in no menu`() {
        assertEquals(MaxInserts, HostedTypes.size); assertTrue(OwnTypes.none { it.isHosted }); assertTrue(HostedTypes.all { it.params.size == HostedKnobs })
        val full = (1..10).fold(p.tracks[0]) { t, _ -> t.withHosted(verb) }
        assertEquals(HostedTypes, full.effects.map { it.type }); assertNull(full.freeHosted())
    }

    @Test fun `one plays a track in place of its instrument`() {
        val t = p.tracks[0].copy(effects = listOf(newEffect(EffectType.Eq))).playedBy(synth)
        assertEquals(Instrument.Plugin, t.instrument); assertEquals("Big Synth", t.player!!.label); assertEquals(1, t.effects.size)
        val more = t.copy(effects = t.effects + newEffect(EffectType.Delay)).withHosted(verb)
        assertEquals(listOf("Big Synth", "Delay", "Big Verb"), more.effects.map { it.label })
        val other = more.playedBy(synth.copy(id = "EF", name = "Other")); assertEquals(listOf("Other", "Delay", "Big Verb"), other.effects.map { it.label }); assertEquals(3, other.effects.map { it.type }.toSet().size)
        // A chain from elsewhere, with one of the same number.
        val chain = listOf(EffectSlot(more.player!!.type, hosted = verb), newEffect(EffectType.Gate), EffectSlot(EffectType.Guest4, hosted = synth))
        val now = more.withChain(chain); assertEquals(listOf("Big Synth", "Big Verb", "Noise Gate"), now.effects.map { it.label }); assertEquals(3, now.effects.map { it.type }.toSet().size)
        assertEquals(chain, p.tracks[1].withChain(chain).effects)
    }

    @Test fun `knobs are named, moved and taken away`() {
        val t = p.tracks[0].playedBy(synth); val type = t.player!!.type
        assertEquals("Cutoff", t.paramName(type, 0)); assertEquals(listOf(0, 2), t.player!!.automatable())
        val set = t.copy(effects = t.effects.map { it.copy(values = mapOf(0 to 0.5f, 2 to 1f)) }).withAutomation(type to 0, listOf(AutomationPoint(0.0, 1f)))
        val off = set.withKnob(type, 0, null); assertEquals(mapOf(2 to 1f), off.player!!.values); assertTrue(off.automation.isEmpty())
        val on = off.withKnob(type, 5, HostedKnob("11", "Drive")); assertEquals(listOf(null, null, "Steps", null, null, "Drive"), on.player!!.hosted!!.knobs.map { it?.name })
    }

    @Test fun `it moves beside those there, with its automation and controllers`() {
        val q = p.updateTrack(p.tracks[0].id) { it.withHosted(verb).withAutomation(EffectType.Guest1 to 3, listOf(AutomationPoint(0.0, 1f))) }.updateTrack(p.tracks[1].id) { it.withHosted(synth) }
            .let { it.copy(midi = listOf(MidiLink(MidiSource(MidiKind.Control, 0, 7), MidiTarget.control(it.tracks[0].id, EffectType.Guest1 to 3)))) }
        val (a, b) = q.tracks.map { it.id }; val r = q.putEffect(a, EffectType.Guest1, b, true)
        assertEquals(listOf("Big Synth", "Big Verb"), r.tracks[1].effects.map { it.label }); assertEquals(EffectType.Guest2, r.tracks[1].automation.single().effect)
        assertEquals(EffectType.Guest2 to b, r.midi.single().target.let { it.effect to it.id }); assertTrue(r.tracks[0].effects.isEmpty())
    }

    @Test fun `it is saved with the project`() {
        val q = p.updateTrack(p.tracks[0].id) { it.playedBy(synth) }
        val json = Json { ignoreUnknownKeys = true }; assertEquals(q, json.decodeFromString(Project.serializer(), json.encodeToString(Project.serializer(), q)))
    }
}

/** On a device that has none. */
@RunWith(RobolectricTestRunner::class) @Config(sdk = [36], qualifiers = "w840dp-h920dp-xhdpi")
class HostedPageTest : AppTest() {
    @Test fun theProjectKeepsThemAndSaysWhatIsMissing() {
        app.runOnUiThread { vm.addingTrack = false; vm.edit { p -> p.copy(tracks = emptyList()).addTrack(Instrument.Lead).let { q -> q.updateTrack(q.tracks[0].id) { it.playedBy(synth).withHosted(verb) } } }; vm.selectTrack(vm.project.tracks[0].id); vm.pane = Pane.Plugins }
        settle()
        assertTrue(app.onAllNodes(hasText("run on computers only", substring = true)).fetchSemanticsNodes().isNotEmpty()); picture("hosted")
        assertTrue(app.onAllNodes(hasText("The track is silent", substring = true)).fetchSemanticsNodes().isNotEmpty())
        tap("Big Verb"); assertTrue(app.onAllNodes(hasText("Sound goes past it unchanged", substring = true)).fetchSemanticsNodes().isNotEmpty())
        tap("Add plug-in"); assertTrue(app.onAllNodes(hasText("From other makers…")).fetchSemanticsNodes().isEmpty())
        assertEquals(listOf(synth, verb), vm.project.tracks[0].effects.map { it.hosted })
    }
}
