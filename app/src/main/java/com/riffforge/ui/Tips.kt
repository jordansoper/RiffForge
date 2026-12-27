package com.riffforge.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** How long a mouse rests before a tip is shown, and how long one stays once the finger is lifted. */
const val TipAfter = 500L
const val TipStays = 1200L

/** The key for the control with a description, on a computer. */
val LocalShortcut = staticCompositionLocalOf<(String) -> String?> { { null } }

/** What is said about one control. Made by [rememberTip], found by [tip] and shown by [TipBubble]. */
class Tip internal constructor(private val scope: CoroutineScope) {
    internal var text by mutableStateOf<String?>(null)
    internal var key by mutableStateOf<String?>(null)
    internal var shown by mutableStateOf(false)
    /** By a finger, so it goes above the control. */
    internal var held = false; private set
    internal var at: LayoutCoordinates? = null
    /** For what is drawn in one piece but has parts: which one is at a place, and where to point. */
    internal var part: ((Offset) -> Pair<Any, Rect>?)? = null
    private var on: Pair<Any, Rect>? = null
    internal var bounds = IntRect.Zero; private set
    private var waiting: Job? = null
    /** Pressed since the mouse came, which has said enough. */
    private var quiet = false

    private fun show(byFinger: Boolean) {
        if (text == null) return
        val whole = at?.takeIf { it.isAttached } ?: return
        val b = if (part == null) whole.boundsInWindow() else (on ?: return).second.translate(whole.positionInWindow()).intersect(whole.boundsInWindow())
        bounds = IntRect(b.left.roundToInt(), b.top.roundToInt(), b.right.roundToInt(), b.bottom.roundToInt()); held = byFinger; shown = true
    }
    internal fun hide() { waiting?.cancel(); shown = false }
    internal fun hideSoon() { waiting?.cancel(); waiting = scope.launch { delay(TipStays); shown = false } }
    internal fun hold() { waiting?.cancel(); show(true) }

    internal fun mouse(e: PointerEvent) = when (e.type) {
        PointerEventType.Enter, PointerEventType.Move -> {
            val time = e.changes.first().uptimeMillis
            // The innermost hears of it first. Those around it stay silent.
            if (time == claimed && by !== this) hide()
            else {
                claimed = time; by = this; val here = found(e.changes.first().position)
                if (here && !shown && !quiet) { waiting?.cancel(); waiting = scope.launch { delay(TipAfter); show(false) } }
                Unit
            }
        }
        PointerEventType.Exit -> { quiet = false; hide() }
        else -> { quiet = true; hide() }
    }

    /** Whether there is anything here to speak of. Forgets what was said about another part. */
    private fun found(p: Offset): Boolean {
        val of = part ?: return true
        val now = of(p); if (now?.first != on?.first) { hide(); quiet = false }
        on = now; return now != null
    }

    private companion object { var claimed = -1L; var by: Tip? = null }
}

@Composable
fun rememberTip(text: String?, description: String = text.orEmpty()): Tip {
    val scope = rememberCoroutineScope(); val key = LocalShortcut.current(description)
    val tip = remember { Tip(scope) }
    SideEffect { tip.text = text; tip.key = key }
    return tip
}

/**
 * Shows [t] once a mouse rests here, or while a finger is held here. Goes before what takes clicks.
 * [hold] is for what has nothing else to do when held; [press] for buttons, which are then not pressed by it.
 */
@Composable
fun Modifier.tip(t: Tip, hold: Boolean = true, press: Boolean = true): Modifier {
    val haptic = LocalHapticFeedback.current
    return onGloballyPositioned { t.at = it }.pointerInput(t) {
        awaitPointerEventScope { while (true) { val e = awaitPointerEvent(PointerEventPass.Main); if (e.changes.first().type.let { it == PointerType.Mouse || it == PointerType.Stylus }) t.mouse(e) } }
    }.then(if (!hold) Modifier else Modifier.pointerInput(t, press) {
        awaitPointerEventScope {
            while (true) {
                val down = awaitPointerEvent(PointerEventPass.Initial).takeIf { it.type == PointerEventType.Press }?.changes?.singleOrNull()?.takeIf { it.type != PointerType.Mouse && it.changedToDownIgnoreConsumed() } ?: continue
                fun left(e: PointerEvent) = e.changes.size > 1 || e.changes.any { !it.pressed || (it.position - down.position).getDistance() > viewConfiguration.touchSlop }
                val done = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { while (!left(awaitPointerEvent(PointerEventPass.Initial))) {}; true }
                if (done != null || t.text == null) continue
                haptic.performHapticFeedback(HapticFeedbackType.LongPress); t.hold()
                while (true) {
                    val e = awaitPointerEvent(PointerEventPass.Initial)
                    // A knob is turned instead.
                    if (!press && left(e) && e.changes.any { it.pressed }) { t.hide(); break }
                    if (press) e.changes.forEach { it.consume() }
                    if (e.changes.none { it.pressed }) { t.hideSoon(); break }
                }
            }
        }
    })
}

/** Belongs inside the control, where it takes no room. */
@Composable
fun TipBubble(t: Tip) {
    DisposableEffect(t) { onDispose { t.hide() } }
    val alpha = remember { Animatable(0f) }
    LaunchedEffect(t.shown) { alpha.animateTo(if (t.shown) 1f else 0f, tween(120)) }
    val there by remember { derivedStateOf { alpha.value > 0f } }
    val text = t.text
    if (text == null || !t.shown && !there) return
    val gap = with(LocalDensity.current) { 8.dp.roundToPx() }
    val place = remember(t.bounds, t.held, gap) { TipPlace(t.bounds, t.held, gap) }
    Popup(place, properties = PopupProperties(focusable = false, dismissOnBackPress = false, dismissOnClickOutside = false, clippingEnabled = true)) {
        Row(
            // The control has said the same to a screen reader.
            Modifier.graphicsLayer { this.alpha = alpha.value }.padding(4.dp).shadow(6.dp, RoundedCornerShape(7.dp)).background(Color(0xFFEDEDF0), RoundedCornerShape(7.dp))
                .clearAndSetSemantics { testTag = "tip"; this.text = AnnotatedString(text) }.padding(horizontal = 10.dp, vertical = if (t.held) 7.dp else 5.dp).widthIn(max = 280.dp),
            Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
        ) {
            Text(text, Modifier.weight(1f, fill = false), color = Color(0xFF1B1B1D), style = if (t.held) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.labelMedium)
            t.key?.takeIf { !t.held }?.let {
                Text(it, Modifier.background(Color(0xFFC9C9D0), RoundedCornerShape(4.dp)).padding(horizontal = 5.dp, vertical = 1.dp), color = Color(0xFF3B3B3F), style = MaterialTheme.typography.labelSmall, maxLines = 1)
            }
        }
    }
}

/** Below the control [of] for a mouse and [above] it for a finger, unless there is no room. */
internal class TipPlace(private val of: IntRect, private val above: Boolean, private val gap: Int) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val x = (of.center.x - popupContentSize.width / 2).coerceIn(0, maxOf(0, windowSize.width - popupContentSize.width))
        val up = of.top - gap - popupContentSize.height; val down = of.bottom + gap / 2
        val fits = down + popupContentSize.height <= windowSize.height
        return IntOffset(x, if (up >= 0 && (above || !fits)) up else if (fits) down else maxOf(0, windowSize.height - popupContentSize.height))
    }
}
