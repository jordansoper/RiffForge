package com.riffforge.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Neutral studio greys with colour reserved for state and tracks. */
object Studio {
    val Window = Color(0xFF1B1B1D)
    val Panel = Color(0xFF2A2A2D)
    val Raised = Color(0xFF3B3B3F)
    val Line = Color(0xFF121213)
    val Lane = Color(0xFF232325)
    val LaneAlt = Color(0xFF1F1F21)
    val Text = Color(0xFFEDEDF0)
    val Dim = Color(0xFFA6A6AD)
    val Lcd = Color(0xFF0E1216)
    val LcdText = Color(0xFFD4E9F7)
    val Accent = Color(0xFF3D9BFF)
    val Play = Color(0xFF35C759)
    val Record = Color(0xFFFF453A)
    val Cycle = Color(0xFFE9B824)
    val Click = Color(0xFF9B7BFF)
    val Mute = Color(0xFF4FB6E8)
    val Solo = Color(0xFFF2CF3B)

    private val tracks = listOf(
        Color(0xFFE5703F), Color(0xFF4C8DF0), Color(0xFFD9A92F), Color(0xFF4DB86A),
        Color(0xFF9A6BE8), Color(0xFF35B3B0), Color(0xFFD9588E), Color(0xFF8FAE3C),
    )
    val colors = tracks + listOf(Color(0xFFD94A4A), Color(0xFFB08A6A), Color(0xFFB9BCC4), Color(0xFF5E7CA8))
    fun track(slot: Int) = tracks[slot % tracks.size]
    fun track(t: com.riffforge.model.Track) = t.color?.let(colors::getOrNull) ?: track(t.slot)
}

private val Colors = darkColorScheme(
    primary = Studio.Accent, onPrimary = Color.White,
    secondaryContainer = Studio.Raised, onSecondaryContainer = Studio.Text,
    background = Studio.Window, onBackground = Studio.Text,
    surface = Studio.Panel, onSurface = Studio.Text, onSurfaceVariant = Studio.Dim,
    surfaceContainer = Studio.Raised, surfaceContainerHigh = Studio.Panel, surfaceContainerHighest = Studio.Raised,
    outline = Studio.Dim, outlineVariant = Studio.Raised, error = Studio.Record,
)

private val Type = Typography(
    bodyLarge = TextStyle(fontSize = 15.sp), bodyMedium = TextStyle(fontSize = 13.sp), bodySmall = TextStyle(fontSize = 11.sp),
    labelLarge = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 10.sp, fontWeight = FontWeight.Medium),
    titleMedium = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
)

/** Dark only: a DAW is used in dim rooms, and track colours are tuned for this surface. */
@Composable
fun RiffForgeTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = Colors, typography = Type, content = content)
