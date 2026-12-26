package com.riffforge.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.riffforge.model.isBlackKey
import com.riffforge.model.noteName
import com.riffforge.ui.DawViewModel
import com.riffforge.ui.TextToggle
import com.riffforge.ui.theme.Studio

/** What each piano key is called on the computer's, from the left. */
private const val Letters = "AWSEDFTGYHUJKOLP;'"
/** Where the white ones lie, as steps from the first. The first is always a C. */
private val Whites = Letters.indices.filter { !isBlackKey(it) }

/** The piano that the letters play, along the bottom of the window. It can be played with the mouse as well. */
@Composable
internal fun TypingKeyboard(vm: DawViewModel, keys: Shortcuts, modifier: Modifier = Modifier) {
    val track = vm.track?.takeIf { it.instrument.hasNotes }
    val lit = track?.let { Studio.track(it.slot) } ?: Studio.Accent
    val m = rememberTextMeasurer(64)
    val style = MaterialTheme.typography.labelLarge; val small = MaterialTheme.typography.labelSmall
    Column(modifier.fillMaxWidth().background(Studio.Panel).padding(6.dp).semantics { contentDescription = "Musical typing keyboard" }, Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
            Text(track?.name ?: "Select an instrument track", Modifier.weight(1f).padding(horizontal = 6.dp), color = if (track == null) Studio.Dim else lit, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            TextToggle("Z  Oct −", "Typing octave down", false, { keys.octave(-1) }, height = 32.dp)
            Text(noteName(keys.lowest), style = style, color = Studio.Text)
            TextToggle("X  Oct +", "Typing octave up", false, { keys.octave(1) }, height = 32.dp)
            TextToggle("C  Vel −", "Typing velocity down", false, { keys.louder(-10) }, height = 32.dp)
            Text("${keys.velocity}", style = style, color = Studio.Text)
            TextToggle("V  Vel +", "Typing velocity up", false, { keys.louder(10) }, height = 32.dp)
            TextToggle("✕", "Close the keyboard", false, { keys.togglePiano() }, height = 32.dp)
        }
        fun at(p: Offset, s: IntSize): Int? {
            if (p.x < 0 || p.y < 0 || p.x >= s.width || p.y >= s.height) return null
            val w = s.width.toFloat() / Whites.size
            if (p.y < s.height * 0.6f) Letters.indices.firstOrNull { isBlackKey(it) && p.x in blackAt(it, w)..blackAt(it, w) + w * 0.64f }?.let { return it }
            return Whites[(p.x / w).toInt().coerceIn(Whites.indices)]
        }
        Canvas(Modifier.fillMaxWidth().height(128.dp).semantics { contentDescription = "Typing piano" }.pointerInput(keys) {
            awaitEachGesture {
                val first = awaitFirstDown(); first.consume()
                var now = at(first.position, size); now?.let { keys.strike("mouse", it) }
                try { drag(first.id) { c -> c.consume(); val k = at(c.position, size); if (k != now) { keys.lift("mouse"); now = k; k?.let { keys.strike("mouse", it) } } } } finally { keys.lift("mouse") }
            }
        }) {
            val down = keys.down
            val w = size.width / Whites.size; val r = CornerRadius(5.dp.toPx())
            fun name(text: String, x: Float, width: Float, y: Float, color: Color, s: androidx.compose.ui.text.TextStyle) { val t = m.measure(text, s); drawText(t, color, Offset(x + (width - t.size.width) / 2, y)) }
            Whites.forEachIndexed { i, k ->
                val p = keys.lowest + k; val on = p in down
                drawRoundRect(if (on) lit else if (p <= 127) Color(0xFFEDEDF0) else Color(0xFF6A6A70), Offset(i * w + 1f, 0f), Size(w - 2f, size.height), r)
                name("${Letters[k]}", i * w, w, size.height - 40.dp.toPx(), Color(0xFF26262A), style)
                if (k % 12 == 0) name(noteName(p), i * w, w, size.height - 19.dp.toPx(), Color(0xFF66666C), small)
            }
            Letters.indices.filter { isBlackKey(it) }.forEach { k ->
                val x = blackAt(k, w)
                drawRoundRect(if (keys.lowest + k in down) lit else Color(0xFF18181A), Offset(x, 0f), Size(w * 0.64f, size.height * 0.6f), r)
                name("${Letters[k]}", x, w * 0.64f, size.height * 0.6f - 24.dp.toPx(), Color.White, style)
            }
        }
    }
}

private fun blackAt(k: Int, w: Float) = (Whites.indexOf(k - 1) + 0.68f) * w
