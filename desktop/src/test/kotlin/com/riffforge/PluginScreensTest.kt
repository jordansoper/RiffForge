package com.riffforge

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.Density
import com.riffforge.audio.AudioController
import com.riffforge.model.*
import com.riffforge.platform.Host
import com.riffforge.ui.*
import com.riffforge.ui.theme.RiffForgeTheme
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/** Every plug-in's page, with the engine's own ranges. */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class)
class PluginScreensTest {
    private fun page(size: Size, body: SkikoComposeUiTest.(DawViewModel, Long) -> Unit) = runSkikoComposeUiTest(size, Density(2f)) {
        System.setProperty("riffforge.home", File(System.getProperty("riffforge.tests"), "plugins ${System.nanoTime()}").path)
        val vm = runOnUiThread { DawViewModel(Host()) }
        runOnUiThread { vm.addingTrack = false; vm.edit { it.addTrack(Instrument.Guitar) }; vm.selectTrack(vm.project.tracks[0].id) }
        setContent { RiffForgeTheme { PluginView(vm) } }
        waitForIdle()
        body(vm, vm.project.tracks[0].id)
    }
    private fun SkikoComposeUiTest.picture(name: String) = File(System.getProperty("riffforge.pictures")).run { mkdirs(); ImageIO.write(onRoot().captureToImage().toAwtImage(), "png", File(this, "$name.png")) }

    private fun all(where: String, size: Size) = page(size) { vm, id ->
        EffectType.entries.forEach { t ->
            runOnUiThread { vm.setEffects(id) { listOf(newEffect(t)) }; vm.effect = t }
            waitForIdle(); onNodeWithContentDescription("Remove ${t.label}").assertIsDisplayed()
            picture("plugin-$where-$t")
        }
    }
    @Test fun folded() = all("folded", Size(768f, 1664f))
    @Test fun unfolded() = all("unfolded", Size(1680f, 1300f))

    @Test fun settingsAreInRange() {
        for (c in ChainPresets.flatMap { it.effects }.map { it.type to it.values } + EffectPresets.flatMap { (t, l) -> l.map { t to it.values } }) c.second.forEach { (p, v) ->
            val r = AudioController.range(c.first, p); assertTrue("${c.first} ${c.first.params[p].name} $v", v in r.min..r.max)
            if (c.first.params[p].choices != null) assertEquals(c.first.params[p].choices!!.size - 1f, r.max)
        }
        for (t in EffectType.entries) t.params.forEachIndexed { p, s -> val r = AudioController.range(t, p); assertTrue("$t ${s.name}", r.max > r.min && (!s.log || r.min > 0)); s.choices?.let { assertEquals("$t ${s.name}", it.size - 1f, r.max) } }
    }

    @Test fun choosesSettingsAndDragsTheCurve() = page(Size(768f, 1664f)) { vm, id ->
        onNodeWithContentDescription("Add plug-in").performClick(); waitForIdle()
        onNodeWithText("Channel EQ").performScrollTo().performClick(); waitForIdle()
        onNodeWithContentDescription("Channel EQ settings").performClick(); waitForIdle()
        onNodeWithText("Kick").performClick(); waitForIdle()
        val eq = { vm.project.tracks[0].effects.single { it.type == EffectType.Eq }.values }
        assertEquals(EffectPresets[EffectType.Eq]!!.first { it.name == "Kick" }.values, eq())
        // The second band, from 3500 Hz and 3 dB up to the right.
        onNodeWithContentDescription("EQ curve", substring = true).performTouchInput {
            val x = (kotlin.math.ln(3500 / 20.0) / kotlin.math.ln(1000.0) * width).toFloat(); val y = height * (0.5f - 3 / 48f)
            down(Offset(x, y)); repeat(5) { moveBy(Offset(width * 0.01f, -height / 48f)) }; up()
        }
        waitForIdle()
        assertEquals(8f, eq()[5]!!, 0.5f); assertTrue("${eq()[4]}", eq()[4]!! in 4700f..5200f); assertEquals(4f, eq()[1]!!)
        picture("eq-dragged")
        runOnUiThread { vm.undo() }; assertEquals(3f, eq()[5]!!)
        // Knobs with nothing to do are not there.
        runOnUiThread { vm.setEffects(id) { listOf(newEffect(EffectType.Delay)) }; vm.effect = EffectType.Delay }; waitForIdle()
        onNodeWithContentDescription("Time 1/8 .").assertExists(); onNodeWithContentDescription("Sync Free").performClick(); waitForIdle()
        onNodeWithContentDescription("Time 1/8 .").assertDoesNotExist(); onNode(hasContentDescription("Time, 350 ms")).assertExists()
    }
}
