package com.wristplayer.wear

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** "Sunset": amber, coral, pink and violet over black, which saves power on an OLED watch. */
object Sunset {
    val Amber = Color(0xFFFFB547)
    val Coral = Color(0xFFFF7A5C)
    val Pink = Color(0xFFFF4F8B)
    val Violet = Color(0xFF9B6BFF)
    val glow = Brush.linearGradient(listOf(Amber, Coral, Pink))

    /** Cover colours for songs without art; the same song always gets the same pair. */
    private val covers = listOf(
        Color(0xFFF08A1C) to Color(0xFFF03A6A),
        Color(0xFFFF7A5C) to Color(0xFF9B3FF2),
        Color(0xFFFF4F8B) to Color(0xFF5B3FF2),
        Color(0xFF1FA8A0) to Color(0xFF5661F0),
        Color(0xFFE0A020) to Color(0xFF168A64),
        Color(0xFF5590F0) to Color(0xFFB83FDC)
    )

    fun cover(text: String): Brush {
        val (from, to) = covers[Math.floorMod(text.hashCode(), covers.size)]
        return Brush.linearGradient(listOf(from, to))
    }
}

private val colors = ColorScheme(
    primary = Sunset.Coral, primaryDim = Color(0xFFE8654A), primaryContainer = Color(0xFF6B2418),
    onPrimary = Color(0xFF2B0700), onPrimaryContainer = Color(0xFFFFDAD1),
    secondary = Sunset.Pink, secondaryDim = Color(0xFFE03E77), secondaryContainer = Color(0xFF64173A),
    onSecondary = Color(0xFF30000F), onSecondaryContainer = Color(0xFFFFD9E3),
    tertiary = Sunset.Amber, tertiaryDim = Color(0xFFE59E33), tertiaryContainer = Color(0xFF5C3B00),
    onTertiary = Color(0xFF2A1800), onTertiaryContainer = Color(0xFFFFDEAD),
    surfaceContainerLow = Color(
        0xFF1C1226
    ),
    surfaceContainer = Color(0xFF2A1B38), surfaceContainerHigh = Color(0xFF3A274C),
    onSurface = Color(0xFFFFF5F2), onSurfaceVariant = Color(0xFFD9C6DE),
    outline = Color(0xFFA08BA8), outlineVariant = Color(0xFF55425F)
)

@Composable
fun SunsetTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = colors, content = content)

private val artCache = LruCache<File, ImageBitmap>(16)

@Composable
fun rememberArt(file: File?): ImageBitmap? {
    var art by remember(file) { mutableStateOf(file?.let(artCache::get)) }
    LaunchedEffect(file) {
        if (file != null && art == null) {
            art = withContext(Dispatchers.IO) {
                BitmapFactory.decodeFile(file.path)?.asImageBitmap()?.also { artCache.put(file, it) }
            }
        }
    }
    return art
}

/** A song's cover, or a colourful stand-in with its first letter. */
@Composable
fun Cover(title: String, art: File?, size: Dp, modifier: Modifier = Modifier) {
    val image = rememberArt(art)
    Box(
        modifier.size(size).clip(RoundedCornerShape(size / 4)).background(Sunset.cover(title)),
        contentAlignment = Alignment.Center
    ) {
        if (image != null) {
            Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Text(
                title.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "♪",
                color = Color.White,
                fontSize = (size.value / 2).sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}
