package com.pl8maker.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pl8maker.model.MAX_DB
import com.pl8maker.model.MIN_DB
import kotlin.math.log10
import kotlin.math.sqrt

object Pl8Colors {
    val background = Color(0xFF121418)
    val surface = Color(0xFF1B1E24)
    val surfaceHigh = Color(0xFF252932)
    val gridBar = Color(0xFF3A3F4B)
    val gridBeat = Color(0xFF262A33)
    val text = Color(0xFFE8EAF0)
    val textDim = Color(0xFF9AA1B1)
    val accent = Color(0xFF7CF29C)
    val playhead = Color(0xFFFFFFFF)
    val mute = Color(0xFFFFB13B)
    val solo = Color(0xFF4DA3FF)
    val sidechain = Color(0xFFB07CFF)
    val loop = Color(0x334DA3FF)
    val meterLow = Color(0xFF4CD964)
    val meterMid = Color(0xFFFFD60A)
    val meterHigh = Color(0xFFFF453A)
}

val Pl8ColorScheme = darkColorScheme(
    primary = Pl8Colors.accent,
    onPrimary = Color.Black,
    secondary = Pl8Colors.solo,
    background = Pl8Colors.background,
    surface = Pl8Colors.surface,
    surfaceVariant = Pl8Colors.surfaceHigh,
    onBackground = Pl8Colors.text,
    onSurface = Pl8Colors.text,
    onSurfaceVariant = Pl8Colors.textDim,
)

@Composable
fun Pl8Theme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = Pl8ColorScheme, content = content)

// ---- Fader curve: fine control near 0 dB, like a mixing desk -------------

fun dbToFader(db: Float): Float {
    if (db <= MIN_DB) return 0f
    val x = ((MAX_DB - db) / (MAX_DB - MIN_DB)).coerceIn(0f, 1f)
    return 1f - sqrt(x)
}

fun faderToDb(f: Float): Float {
    if (f <= 0.001f) return MIN_DB
    val inv = 1f - f.coerceIn(0f, 1f)
    return MAX_DB - (MAX_DB - MIN_DB) * inv * inv
}

fun gainToDb(g: Float): Float = if (g <= 1e-6f) MIN_DB else (20f * log10(g)).coerceAtLeast(MIN_DB)

fun formatDb(db: Float): String = when {
    db <= MIN_DB -> "-∞"
    db > 0.05f -> "+%.1f".format(db)
    else -> "%.1f".format(db)
}

/** Vertical channel fader. Drag to move, double-tap for 0 dB. */
@Composable
fun Fader(db: Float, color: Color, onChange: (Float) -> Unit, modifier: Modifier = Modifier) {
    val current by rememberUpdatedState(db)
    val change by rememberUpdatedState(onChange)
    Canvas(
        modifier
            .pointerInput(Unit) {
                var pos = 0f
                detectVerticalDragGestures(
                    onDragStart = { pos = dbToFader(current) },
                    onVerticalDrag = { ch, dy ->
                        ch.consume()
                        pos = (pos - dy / size.height).coerceIn(0f, 1f)
                        change(faderToDb(pos))
                    },
                )
            }
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = { change(0f) })
            },
    ) {
        val trackW = 4.dp.toPx()
        val cx = size.width / 2
        drawRoundRect(Pl8Colors.gridBar, Offset(cx - trackW / 2, 0f), Size(trackW, size.height), CornerRadius(trackW))
        // 0 dB mark
        val zeroY = size.height * (1 - dbToFader(0f))
        drawLine(Pl8Colors.textDim, Offset(cx - 10.dp.toPx(), zeroY), Offset(cx + 10.dp.toPx(), zeroY), 1.dp.toPx())
        val f = dbToFader(current)
        val y = size.height * (1 - f)
        drawRoundRect(color.copy(alpha = 0.5f), Offset(cx - trackW / 2, y), Size(trackW, size.height - y), CornerRadius(trackW))
        val capH = 14.dp.toPx()
        val capW = size.width * 0.8f
        drawRoundRect(Color(0xFFDDE1EA), Offset(cx - capW / 2, y - capH / 2), Size(capW, capH), CornerRadius(3.dp.toPx()))
        drawLine(color, Offset(cx - capW / 2 + 3, y), Offset(cx + capW / 2 - 3, y), 2.dp.toPx())
    }
}

/** Stereo level meter (vertical when tall, horizontal when wide). */
@Composable
fun LevelMeter(level: () -> Pair<Float, Float>, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val (l, r) = level()
        val vertical = size.height > size.width
        drawRect(Color(0xFF0B0C0F))
        listOf(l, r).forEachIndexed { i, v ->
            val f = dbToFader(gainToDb(v)).coerceIn(0f, 1f)
            val c = when {
                v >= 0.99f -> Pl8Colors.meterHigh
                v >= 0.5f -> Pl8Colors.meterMid
                else -> Pl8Colors.meterLow
            }
            if (vertical) {
                val w = size.width / 2
                val h = size.height * f
                drawRect(c, Offset(i * w + 0.5f, size.height - h), Size(w - 1f, h))
            } else {
                val h = size.height / 2
                drawRect(c, Offset(0f, i * h + 0.5f), Size(size.width * f, h - 1f))
            }
        }
    }
}

/**
 * Sidechain button. When on, it lights up with each duck, so you can see the
 * pump. [duck] is read while drawing only, so it doesn't recompose.
 */
@Composable
fun SidechainChip(on: Boolean, duck: () -> Float, modifier: Modifier = Modifier, label: String = "SC", onClick: () -> Unit) {
    val duckNow by rememberUpdatedState(duck)
    Box(
        modifier
            .clip(RoundedCornerShape(4.dp))
            .background(Pl8Colors.surfaceHigh)
            .drawBehind {
                if (on) drawRect(Pl8Colors.sidechain.copy(alpha = 0.35f + 0.65f * duckNow().coerceIn(0f, 1f)))
            }
            .border(1.dp, if (on) Pl8Colors.sidechain else Pl8Colors.gridBar, RoundedCornerShape(4.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = if (on) Color.Black else Pl8Colors.textDim, maxLines = 1)
    }
}

/** Small square toggle, used for Mute and Solo. */
@Composable
fun ToggleChip(label: String, on: Boolean, onColor: Color, size: Dp = 22.dp, onClick: () -> Unit) {
    Box(
        Modifier
            .size(size)
            .clip(RoundedCornerShape(4.dp))
            .background(if (on) onColor else Pl8Colors.surfaceHigh)
            .border(1.dp, if (on) onColor else Pl8Colors.gridBar, RoundedCornerShape(4.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = if (on) Color.Black else Pl8Colors.textDim)
    }
}

/** Rounded pill button used across toolbars. */
@Composable
fun Pill(
    text: String,
    selected: Boolean = false,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) Pl8Colors.accent else Pl8Colors.surfaceHigh)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = when {
                !enabled -> Pl8Colors.gridBar
                selected -> Color.Black
                else -> Pl8Colors.text
            },
        )
    }
}
