package com.riffforge.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.exp

/* What a mouse or a trackpad does, on a computer or plugged into a phone. */

/** As awaitFirstDown, which on a computer leaves out every button but the first. */
suspend fun AwaitPointerEventScope.awaitPress(): PointerInputChange {
    while (true) { val e = awaitPointerEvent(); if (e.changes.all { it.changedToDown() }) return e.changes[0] }
}

/** The next event while a finger waits, or null once it has been held for long. A right click is held from the start. */
suspend fun AwaitPointerEventScope.awaitUnlessHeld(down: PointerInputChange, now: Long): PointerEvent? =
    if (currentEvent.buttons.isSecondaryPressed) null else withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis - (now - down.uptimeMillis)) { awaitPointerEvent() }

val PointerInputChange.isMouse get() = type == PointerType.Mouse
/** Ctrl, Command or Shift: what is clicked joins what is selected. */
val PointerEvent.isAdding get() = keyboardModifiers.run { isCtrlPressed || isMetaPressed || isShiftPressed }

/** Opens the options of something small, where holding a finger would. */
fun Modifier.rightClick(onClick: () -> Unit) = pointerInput(onClick) {
    awaitEachGesture {
        val e = awaitPointerEvent(PointerEventPass.Initial)
        if (e.type == PointerEventType.Press && e.buttons.isSecondaryPressed) { e.changes.forEach { it.consume() }; onClick() }
    }
}

/**
 * The wheel over something with a time axis: it scrolls sideways where the wheel does, or with Shift, and zooms
 * with Ctrl or Command. The rest is given to [onUp], in pixels, if there is one, and otherwise to what is under this.
 * With Alt it goes to [onTaller] as a factor and the height of the pointer.
 */
fun Modifier.wheelTime(view: TimeViewport, left: Float = 0f, onTaller: ((Float, Float) -> Unit)? = null, onUp: ((Float) -> Unit)? = null) = pointerInput(view, left) {
    val step = 48.dp.toPx()
    awaitPointerEventScope {
        while (true) {
            val e = awaitPointerEvent(PointerEventPass.Initial)
            if (e.type != PointerEventType.Scroll) continue
            val c = e.changes[0]; val keys = e.keyboardModifiers
            var d = c.scrollDelta
            if (keys.isShiftPressed && d.x == 0f) d = Offset(d.y, 0f)
            when {
                keys.isCtrlPressed || keys.isMetaPressed -> { view.zoom(exp(-0.15f * (d.y + d.x)), (c.position.x - left).coerceAtLeast(0f)); c.consume() }
                keys.isAltPressed && onTaller != null -> { onTaller(exp(-0.1f * (d.y + d.x)), c.position.y); c.consume() }
                abs(d.x) > abs(d.y) -> { view.pan(-d.x * step); c.consume() }
                onUp != null -> { onUp(-d.y * step); c.consume() }
            }
        }
    }
}
