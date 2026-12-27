package com.riffforge.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import com.riffforge.platform.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.riffforge.R
import com.riffforge.audio.ParamRange
import com.riffforge.model.Instrument
import com.riffforge.model.MaxGain
import com.riffforge.ui.theme.Studio
import kotlin.math.*

val Instrument.icon: Int
    @DrawableRes get() = when (this) {
        Instrument.Guitar, Instrument.Bass, Instrument.NylonGuitar, Instrument.UprightBass, Instrument.SteelGuitar, Instrument.Ukulele, Instrument.Banjo -> R.drawable.ic_guitar
        Instrument.Drums, Instrument.JazzKit, Instrument.DrumMachine, Instrument.StudioKit -> R.drawable.ic_drums
        Instrument.Piano, Instrument.ElectricPiano, Instrument.UprightPiano, Instrument.PipeOrgan, Instrument.DrawbarOrgan, Instrument.Harpsichord, Instrument.Accordion, Instrument.Plugin -> R.drawable.ic_piano
        Instrument.Strings, Instrument.Pizzicato, Instrument.Violin, Instrument.Harp, Instrument.Cello, Instrument.Erhu, Instrument.DanTranh -> R.drawable.ic_strings
        Instrument.Trumpet, Instrument.Trombone, Instrument.FrenchHorn, Instrument.Tuba, Instrument.Flute, Instrument.Clarinet, Instrument.Oboe, Instrument.Bassoon,
        Instrument.SopranoSax, Instrument.AltoSax, Instrument.TenorSax, Instrument.BaritoneSax, Instrument.Recorder, Instrument.Harmonica -> R.drawable.ic_horn
        Instrument.Marimba, Instrument.Glockenspiel, Instrument.Kalimba, Instrument.SteelDrum, Instrument.Handpan -> R.drawable.ic_mallet
        Instrument.Audio, Instrument.ChoirAah, Instrument.ChoirOoh -> R.drawable.ic_mic
        Instrument.Bus, Instrument.Master -> R.drawable.ic_mixer
        Instrument.ExternalMidi -> R.drawable.ic_midi
        else -> R.drawable.ic_synth
    }

/** Flat rounded button that lights up in [active] colour while on. */
/**
 * For a tall dialog with a text field, together with [wideDialog]. Android otherwise tries such a dialog at two widths
 * each time it is laid out, and the field asks for another layout whenever its width changes, without end.
 */
val WideDialog = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
fun Modifier.wideDialog() = padding(horizontal = 24.dp, vertical = 24.dp)

@Composable
fun StudioButton(
    @DrawableRes icon: Int, description: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    on: Boolean = false, active: Color = Studio.Accent, enabled: Boolean = true, size: Dp = 40.dp,
    onHold: (() -> Unit)? = null,
) {
    val tip = rememberTip(tipFor(description), description)
    Box(
        modifier.size(size).tip(tip, onHold == null).clip(RoundedCornerShape(8.dp)).background(if (on) active else Studio.Raised)
            .then(if (onHold == null) Modifier.clickable(enabled, role = Role.Button, onClick = onClick) else Modifier.holdable("$description settings", Role.Button, onHold, onClick))
            .semantics { contentDescription = description; if (on) stateDescription = "On" }
            .alpha(if (enabled) 1f else 0.35f),
        contentAlignment = Alignment.Center,
    ) { TipBubble(tip); Icon(painterResource(icon), null, Modifier.size(size * 0.55f), tint = if (on) Color.Black else Studio.Text) }
}

/** A button with its name under the picture. */
@Composable
fun NamedButton(@DrawableRes icon: Int, name: String, enabled: Boolean, onClick: () -> Unit) {
  val tip = rememberTip(tipFor(name, name), name)
  Column(
    Modifier.size(40.dp).tip(tip).clip(RoundedCornerShape(8.dp)).background(Studio.Raised).clickable(enabled, role = Role.Button, onClick = onClick)
        .clearAndSetSemantics { contentDescription = name; role = Role.Button; if (enabled) onClick { onClick(); true } else disabled() }.alpha(if (enabled) 1f else 0.4f),
    Arrangement.Center, Alignment.CenterHorizontally,
) {
    TipBubble(tip)
    Icon(painterResource(icon), null, Modifier.size(20.dp), tint = Studio.Text)
    Text(name, style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, lineHeight = 11.sp), color = Studio.Text, maxLines = 1)
  }
}

@Composable
fun TextToggle(
    text: String, description: String, on: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier,
    active: Color = Studio.Accent, height: Dp = 32.dp, padding: Dp = 8.dp,
    about: String = description, tip: String? = tipFor(about, text),
) {
    val said = rememberTip(tip, about)
    Box(
        modifier.tip(said).height(height).widthIn(min = height).clip(RoundedCornerShape(6.dp)).background(if (on) active else Studio.Raised)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description; selected = on }
            .padding(horizontal = padding),
        contentAlignment = Alignment.Center,
    ) { TipBubble(said); Text(text, style = MaterialTheme.typography.labelMedium, color = if (on) Color.Black else Studio.Text, maxLines = 1) }
}

fun toNorm(v: Float, r: ParamRange, log: Boolean) =
    if (log) ln(v / r.min) / ln(r.max / r.min) else (v - r.min) / (r.max - r.min)
fun fromNorm(n: Float, r: ParamRange, log: Boolean) =
    if (log) r.min * (r.max / r.min).pow(n) else r.min + n * (r.max - r.min)

/** Rotary control: drag up or down, double-tap to reset. */
@Composable
fun Knob(
    label: String, value: Float, range: ParamRange, text: String, onChange: (Float) -> Unit, modifier: Modifier = Modifier,
    log: Boolean = false, color: Color = Studio.Accent, size: Dp = 52.dp,
    /** Where to draw it, if something else can move it. */
    shown: () -> Float = { value }, onTouch: (Boolean) -> Unit = {}, tip: String? = knobTip(label),
) {
    val said = rememberTip(tip, label)
    val change by rememberUpdatedState(onChange)
    val current by rememberUpdatedState(shown)
    val touch by rememberUpdatedState(onTouch)
    val put = { v: Float -> touch(true); change(v); touch(false) }
    Column(
        modifier.width(maxOf(size + 12.dp, 64.dp)).tip(said, press = false).semantics(mergeDescendants = true) {
            contentDescription = "$label, $text"
            progressBarRangeInfo = ProgressBarRangeInfo(value, range.min..range.max)
            setProgress { put(it.coerceIn(range.min, range.max)); true }
        },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Box { TipBubble(said); Canvas(
            Modifier.size(size)
                .pointerInput(range, log) {
                    var norm = 0f
                    detectVerticalDragGestures(onDragStart = { touch(true); norm = toNorm(current(), range, log) }, onDragEnd = { touch(false) }, onDragCancel = { touch(false) }) { c, dy ->
                        c.consume()
                        norm = (norm - dy / 180.dp.toPx()).coerceIn(0f, 1f)
                        change(fromNorm(norm, range, log))
                    }
                }
                .pointerInput(range) { detectTapGestures(onDoubleTap = { put(range.default) }) },
        ) {
            val stroke = 3.5.dp.toPx()
            val arc = Size(this.size.width - stroke, this.size.height - stroke)
            val at = Offset(stroke / 2, stroke / 2)
            val n = toNorm(shown(), range, log).coerceIn(0f, 1f)
            val zero = if (range.min < 0 && range.max > 0) toNorm(0f, range, false) else 0f
            drawArc(Color(0xFF17171A), 135f, 270f, false, at, arc, style = Stroke(stroke, cap = StrokeCap.Round))
            drawArc(color, 135f + 270f * min(zero, n), 270f * abs(n - zero), false, at, arc, style = Stroke(stroke, cap = StrokeCap.Round))
            val rad = this.size.width / 2 - stroke * 1.9f
            drawCircle(Color(0xFF58585E), rad)
            drawCircle(Color(0xFF46464B), rad * 0.88f)
            val a = Math.toRadians(135.0 + 270.0 * n)
            val dir = Offset(cos(a).toFloat(), sin(a).toFloat())
            drawLine(Color.White, center + dir * (rad * 0.35f), center + dir * (rad * 0.9f), 2.dp.toPx(), StrokeCap.Round)
        } }
        Text(label, style = MaterialTheme.typography.labelSmall, color = Studio.Dim, maxLines = 1)
        Text(text, style = MaterialTheme.typography.labelSmall, color = Studio.Text, maxLines = 1)
    }
}

/** Fader scale: more travel around unity, silence at the bottom. */
fun gainToFader(g: Float) = (g / MaxGain).coerceIn(0f, 1f).pow(1f / 2.2f)
fun faderToGain(f: Float) = MaxGain * f.coerceIn(0f, 1f).pow(2.2f)
fun gainText(g: Float) = if (g < 0.001f) "-∞" else "%.1f".format(20 * log10(g))

@Composable
fun MiniFader(gain: Float, color: Color, description: String, onChange: (Float) -> Unit, modifier: Modifier = Modifier, shown: () -> Float = { gain }, onTouch: (Boolean) -> Unit = {}) {
    val change by rememberUpdatedState(onChange)
    val touch by rememberUpdatedState(onTouch)
    val tip = rememberTip(tipFor(description))
    Box(modifier.height(28.dp).tip(tip, hold = false)) { TipBubble(tip); Canvas(
        Modifier.fillMaxSize().semantics {
            contentDescription = description
            progressBarRangeInfo = ProgressBarRangeInfo(gainToFader(gain), 0f..1f)
            setProgress { touch(true); change(faderToGain(it)); touch(false); true }
        }.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown()
                val set = { x: Float -> change(faderToGain(x / size.width)) }
                down.consume(); touch(true)
                try { set(down.position.x); drag(down.id) { it.consume(); set(it.position.x) } } finally { touch(false) }
            }
        },
    ) {
        val y = center.y; val h = 5.dp.toPx(); val x = gainToFader(shown()) * size.width
        drawRoundRect(Color(0xFF151517), Offset(0f, y - h / 2), Size(size.width, h), CornerRadius(h))
        drawRoundRect(color, Offset(0f, y - h / 2), Size(x, h), CornerRadius(h))
        drawCircle(Color(0xFFD8D8DC), 7.dp.toPx(), Offset(x.coerceIn(7.dp.toPx(), size.width - 7.dp.toPx()), y))
    } }
}

/** Single-line text that never overflows its box; draws nothing if there is no room. */
fun DrawScope.label(m: TextMeasurer, text: String, at: Offset, maxWidth: Float, style: TextStyle, color: Color, centered: Boolean = false) {
    if (maxWidth < 8f) return
    val l = m.measure(text, style, TextOverflow.Clip, softWrap = false, maxLines = 1,
        constraints = androidx.compose.ui.unit.Constraints(maxWidth = maxWidth.toInt()))
    drawText(l, color, if (centered) Offset(at.x + (maxWidth - l.size.width) / 2, at.y) else at)
}

@Composable
fun EmptyHint(text: String, modifier: Modifier = Modifier) = Box(modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
    Text(text, color = Studio.Dim, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
}

/** A button showing the current choice, which opens the others. */
@Composable
fun <T> Choice(description: String, shown: String, options: List<Pair<String, T>>, onChoose: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextToggle("$shown ▾", description, false, { open = true }, height = 36.dp, padding = 10.dp)
        DropdownMenu(open, { open = false }) { options.forEach { (name, value) -> DropdownMenuItem({ Text(name) }, { open = false; onChoose(value) }) } }
    }
}
