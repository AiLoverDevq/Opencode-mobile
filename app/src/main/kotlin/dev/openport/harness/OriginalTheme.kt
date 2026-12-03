package dev.openport.harness

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Exact 0.8.0 m1/e1 ARGB tokens; no dynamic color, desktop branding or old Design.java. */
object OriginalColors {
    val background = Color(0xff131311)
    val surface = Color(0xff1b1b18)
    val raised = Color(0xff242420)
    val line = Color(0xff35342e)
    val text = Color(0xfff1ede5)
    val muted = Color(0xffaba69b)
    val accent = Color(0xffd49276)
    val success = Color(0xffa5be99)
    val error = Color(0xffe9a399)
}

@Composable fun OriginalTheme(content: @Composable () -> Unit) {
    val c = OriginalColors
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = c.accent, onPrimary = c.background, primaryContainer = c.raised, onPrimaryContainer = c.text,
            secondary = c.muted, onSecondary = c.background, secondaryContainer = c.raised, onSecondaryContainer = c.text,
            tertiary = c.success, onTertiary = c.background, tertiaryContainer = c.raised, onTertiaryContainer = c.text,
            background = c.background, onBackground = c.text, surface = c.surface, onSurface = c.text,
            surfaceVariant = c.raised, onSurfaceVariant = c.muted, outline = c.line, outlineVariant = c.line,
            error = c.error, onError = c.background, errorContainer = c.raised, onErrorContainer = c.error,
            surfaceContainer = c.surface, surfaceContainerLow = c.surface, surfaceContainerHigh = c.raised,
            surfaceContainerHighest = c.raised, surfaceContainerLowest = c.background,
        ),
        typography = Typography(
            headlineMedium = MaterialTheme.typography.headlineMedium.copy(fontFamily = FontFamily.Serif, fontSize = 27.sp),
            titleLarge = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Serif),
            bodyLarge = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.SansSerif, fontSize = 15.sp),
            bodyMedium = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.SansSerif),
        ),
    ) {
        Surface(color = c.background, contentColor = c.text, content = content)
    }
}

enum class OriginalGlyph { MENU, PLUS, SEND, CLOSE, CHAT, FILES, CODE }

/** Port of 0.8.0 m1/e1.c coordinates, 24-unit grid and 1.65dp round stroke. */
@Composable fun OriginalIcon(glyph: OriginalGlyph, color: Color = OriginalColors.muted) {
    Canvas(Modifier.size(24.dp)) {
        fun point(x: Float, y: Float) = Offset(size.width * x / 24, size.height * y / 24)
        val stroke = 1.65.dp.toPx()
        fun line(x: Float, y: Float, x2: Float, y2: Float) = drawLine(color, point(x, y), point(x2, y2), stroke, StrokeCap.Round)
        fun path(vararg coords: Float) {
            val path = Path()
            for (i in coords.indices step 2) {
                val p = point(coords[i], coords[i + 1])
                if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
            }
            drawPath(path, color, style = Stroke(stroke, cap = StrokeCap.Round))
        }
        when (glyph) {
            OriginalGlyph.MENU -> { line(3f, 8f, 21f, 8f); line(3f, 15f, 15f, 15f) }
            OriginalGlyph.PLUS -> { line(12f, 5f, 12f, 19f); line(5f, 12f, 19f, 12f) }
            OriginalGlyph.SEND -> { line(12f, 19f, 12f, 5f); path(6f, 11f, 12f, 5f, 18f, 11f) }
            OriginalGlyph.CLOSE -> { line(6f, 6f, 18f, 18f); line(6f, 18f, 18f, 6f) }
            OriginalGlyph.CODE -> { path(8f, 6f, 3f, 12f, 8f, 18f); path(16f, 6f, 21f, 12f, 16f, 18f); line(14f, 4f, 10f, 20f) }
            OriginalGlyph.FILES -> { path(3f, 8f, 21f, 8f, 21f, 20f, 3f, 20f, 3f, 8f); path(5f, 8f, 5f, 4f, 13f, 4f) }
            OriginalGlyph.CHAT -> { path(3f, 4f, 21f, 4f, 21f, 18f, 3f, 18f, 3f, 4f); path(7f, 18f, 7f, 22f, 12f, 18f) }
        }
    }
}
