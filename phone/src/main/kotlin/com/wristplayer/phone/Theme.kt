package com.wristplayer.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The same "Sunset" colours as the watch app. */
object Sunset {
    val Amber = Color(0xFFFFB547)
    val Coral = Color(0xFFFF7A5C)
    val Pink = Color(0xFFFF4F8B)
    val Violet = Color(0xFF7B3FF2)

    /** Dark enough for white text. */
    val banner = Brush.linearGradient(listOf(Color(0xFFCF432B), Color(0xFFD42E6C), Color(0xFF6B35D9)))

    private val covers = listOf(
        Color(0xFFF08A1C) to Color(0xFFF03A6A),
        Color(0xFFFF7A5C) to Color(0xFF9B3FF2),
        Color(0xFFFF4F8B) to Color(0xFF5B3FF2),
        Color(0xFF1FA8A0) to Color(0xFF5661F0),
        Color(0xFFE0A020) to Color(0xFF168A64),
        Color(0xFF5590F0) to Color(0xFFB83FDC)
    )

    /** The same text always gets the same colours, on the watch too. */
    fun cover(text: String): Brush {
        val (from, to) = covers[Math.floorMod(text.hashCode(), covers.size)]
        return Brush.linearGradient(listOf(from, to))
    }
}

private val dark = darkColorScheme(
    primary = Color(
        0xFFFF8A6E
    ),
    onPrimary = Color(0xFF3A0B00), primaryContainer = Color(0xFF7A2C1B), onPrimaryContainer = Color(0xFFFFDAD1),
    secondary = Color(
        0xFFFF85AC
    ),
    onSecondary = Color(
        0xFF45001E
    ),
    secondaryContainer = Color(0xFF6B2244), onSecondaryContainer = Color(0xFFFFD9E3),
    tertiary = Sunset.Amber,
    onTertiary = Color(
        0xFF402A00
    ),
    tertiaryContainer = Color(0xFF5C3F00), onTertiaryContainer = Color(0xFFFFDEAD),
    background = Color(
        0xFF160E1E
    ),
    onBackground = Color(0xFFF3E6F2), surface = Color(0xFF160E1E), onSurface = Color(0xFFF3E6F2),
    surfaceVariant = Color(0xFF3B2B48), onSurfaceVariant = Color(0xFFD4C1DA),
    surfaceContainerLowest = Color(
        0xFF100917
    ),
    surfaceContainerLow = Color(0xFF1E1428), surfaceContainer = Color(0xFF241930),
    surfaceContainerHigh = Color(0xFF2F223D), surfaceContainerHighest = Color(0xFF3A2C49),
    outline = Color(0xFF9C89A5), outlineVariant = Color(0xFF4D3D58)
)

private val light = lightColorScheme(
    primary = Color(
        0xFFB93A22
    ),
    onPrimary = Color.White, primaryContainer = Color(0xFFFFDAD1), onPrimaryContainer = Color(0xFF3F0900),
    secondary = Color(
        0xFFB02259
    ),
    onSecondary = Color.White, secondaryContainer = Color(0xFFFFD9E3), onSecondaryContainer = Color(0xFF3E001B),
    tertiary = Color(
        0xFF805600
    ),
    onTertiary = Color.White, tertiaryContainer = Color(0xFFFFDEAD), onTertiaryContainer = Color(0xFF281800),
    background = Color(
        0xFFFFF7F5
    ),
    onBackground = Color(0xFF241724), surface = Color(0xFFFFF7F5), onSurface = Color(0xFF241724),
    surfaceVariant = Color(0xFFF3DEE8), onSurfaceVariant = Color(0xFF574152),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFFFF0EE), surfaceContainer = Color(0xFFFCE9EA),
    surfaceContainerHigh = Color(0xFFF7E2E6), surfaceContainerHighest = Color(0xFFF1DBE2),
    outline = Color(0xFF897184), outlineVariant = Color(0xFFDCC0D2)
)

@Composable
fun SunsetTheme(content: @Composable () -> Unit) =
    MaterialTheme(if (isSystemInDarkTheme()) dark else light, content = content)

@Composable
fun Cover(title: String, size: Dp = 44.dp) = Box(
    Modifier.size(size).background(Sunset.cover(title), RoundedCornerShape(size / 4)),
    contentAlignment = Alignment.Center
) {
    Text(
        title.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "♪",
        color = Color.White,
        fontSize = (size.value / 2.2f).sp,
        fontWeight = FontWeight.Bold
    )
}
