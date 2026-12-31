package com.wristplayer.wear

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.Player
import androidx.wear.compose.foundation.requestFocusOnHierarchyActive
import androidx.wear.compose.material3.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

@Composable
fun PlayerScreen(player: Player?, openOptions: () -> Unit) {
    val context = LocalContext.current
    val now = rememberPlayback(player)
    val songs by Library.songs.collectAsState()
    val saved by Saved.data(context).collectAsState()
    val song = songs?.find { it.id == now.id }
    val skipped by PlaybackService.skipped.collectAsState()
    val volume = rememberVolume()
    // At the largest fonts on a small watch the title would run into the clock.
    val noClock = LocalDensity.current.fontScale > 1.15f && LocalConfiguration.current.screenHeightDp < 210
    var turned by remember { mutableFloatStateOf(0f) }
    var showVolume by remember { mutableStateOf(false) }
    LaunchedEffect(volume.changes) {
        if (volume.changes > 0) {
            showVolume = true
            delay(1500)
            showVolume = false
        }
    }
    // A State, because the ring keeps the first progress lambda it is given.
    val ring by rememberUpdatedState(if (showVolume) volume.level else now.progress)

    ScreenScaffold(timeText = if (noClock) ({}) else null) {
        Box(
            Modifier.fillMaxSize()
                // The crown changes the volume here.
                .onRotaryScrollEvent {
                    turned += it.verticalScrollPixels
                    val steps = (turned / 40f).toInt()
                    if (steps != 0) {
                        turned -= steps * 40f
                        volume.change(steps)
                    }
                    true
                }
                .requestFocusOnHierarchyActive()
                .focusable(),
            contentAlignment = Alignment.Center
        ) {
            Backdrop(now.title, song)
            CircularProgressIndicator(
                progress = { ring },
                modifier = Modifier.fillMaxSize().padding(4.dp),
                strokeWidth = 6.dp,
                colors = ProgressIndicatorDefaults.colors(
                    indicatorBrush = if (showVolume) {
                        Brush.linearGradient(
                            listOf(Sunset.Violet, Sunset.Pink)
                        )
                    } else {
                        Sunset.glow
                    },
                    trackBrush = Brush.linearGradient(listOf(Color(0x40FFFFFF), Color(0x40FFFFFF)))
                )
            )
            Column(
                // Sized for a 192 dp round watch: the buttons stay inside the ring, and the text,
                // nearer the narrow top, scrolls when it doesn't fit (long titles, big fonts).
                Modifier.fillMaxSize().padding(horizontal = 14.dp),
                Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
                Alignment.CenterHorizontally
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        now.title.ifEmpty { "Nothing playing" },
                        Modifier.padding(horizontal = 34.dp).basicMarquee(iterations = Int.MAX_VALUE),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1
                    )
                    Text(
                        when {
                            showVolume -> "Volume ${(volume.level * 100).toInt()}%"
                            now.needsEarbuds -> "Connect earbuds"
                            now.failed -> "Can't play this file"
                            skipped != null -> "Skipped $skipped: can't play this file"
                            else -> now.artist
                        },
                        Modifier.padding(horizontal = 18.dp).basicMarquee(iterations = Int.MAX_VALUE),
                        style = MaterialTheme.typography.bodySmall,
                        color = Sunset.Amber,
                        maxLines = 1
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = {
                        player?.seekToPrevious()
                    }, modifier = Modifier.size(48.dp)) { Icon(painterResource(R.drawable.ic_previous), "Previous") }
                    IconButton(
                        onClick = { player?.playOrPause(now.playing) },
                        modifier = Modifier.size(56.dp).background(Sunset.glow, CircleShape),
                        colors = IconButtonDefaults.iconButtonColors(contentColor = Color(0xFF2B0700))
                    ) {
                        Icon(
                            painterResource(if (now.playing) R.drawable.ic_pause else R.drawable.ic_play),
                            if (now.playing) "Pause" else "Play",
                            Modifier.size(30.dp)
                        )
                    }
                    IconButton(onClick = {
                        player?.seekToNext()
                    }, modifier = Modifier.size(48.dp)) { Icon(painterResource(R.drawable.ic_next), "Next") }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val liked = now.id in saved.favourites
                    IconButton(onClick = {
                        now.id?.let { Saved.toggleFavourite(context, it) }
                    }, modifier = Modifier.size(44.dp)) {
                        Icon(
                            painterResource(if (liked) R.drawable.ic_heart else R.drawable.ic_heart_outline),
                            if (liked) "Remove from favourites" else "Add to favourites",
                            tint = if (liked) Sunset.Pink else Color.White
                        )
                    }
                    // Always this wide, so the buttons don't move when repeat changes.
                    Box(Modifier.width(16.dp), contentAlignment = Alignment.Center) {
                        if (now.repeat != Player.REPEAT_MODE_OFF) {
                            val one = now.repeat == Player.REPEAT_MODE_ONE
                            Icon(
                                painterResource(if (one) R.drawable.ic_repeat_one else R.drawable.ic_repeat),
                                if (one) "Repeating this song" else "Repeating all songs",
                                Modifier.size(16.dp),
                                tint = Sunset.Coral
                            )
                        }
                    }
                    IconButton(onClick = openOptions, modifier = Modifier.size(44.dp)) {
                        Icon(painterResource(R.drawable.ic_more), "More")
                    }
                }
            }
        }
    }
}

/** The cover, dark enough that the controls stay readable even over a white one. */
@Composable
private fun Backdrop(title: String, song: Song?) {
    val art = rememberArt(song?.art)
    if (art != null) {
        Image(art, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = 0.2f)
    } else if (title.isNotEmpty()) {
        Box(Modifier.fillMaxSize().background(Sunset.cover(title), alpha = 0.28f))
    }
}

@Composable
fun OptionsScreen(player: Player?) {
    val context = LocalContext.current
    val now = rememberPlayback(player)
    val volume = rememberVolume()
    val sleepAt by PlaybackService.sleepAt.collectAsState()
    var minutesLeft by remember { mutableIntStateOf(0) }
    LaunchedEffect(sleepAt) {
        while (true) {
            minutesLeft =
                sleepAt?.let { ((it - System.currentTimeMillis() + 59_999) / 60_000).toInt().coerceAtLeast(0) } ?: 0
            delay(5000)
        }
    }
    ListScreen {
        item { ListHeader { Text("Options", color = Sunset.Amber) } }
        item {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilledTonalIconButton(onClick = {
                    volume.change(-1)
                }) { Icon(painterResource(R.drawable.ic_minus), "Volume down") }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(painterResource(R.drawable.ic_volume), null, tint = Sunset.Violet)
                    Text("${(volume.level * 100).toInt()}%")
                }
                FilledTonalIconButton(onClick = {
                    volume.change(1)
                }) { Icon(painterResource(R.drawable.ic_plus), "Volume up") }
            }
        }
        item {
            SwitchButton(
                checked = now.shuffle,
                onCheckedChange = {
                    player?.shuffleModeEnabled = it
                },
                modifier = Modifier.fillMaxWidth(),
                icon = { Icon(painterResource(R.drawable.ic_shuffle), null) }
            ) { Text("Shuffle") }
        }
        item {
            val (label, next) = when (now.repeat) {
                Player.REPEAT_MODE_OFF -> "Off" to Player.REPEAT_MODE_ALL
                Player.REPEAT_MODE_ALL -> "All songs" to Player.REPEAT_MODE_ONE
                else -> "This song" to Player.REPEAT_MODE_OFF
            }
            Option("Repeat", label, R.drawable.ic_repeat, Sunset.Coral) { player?.repeatMode = next }
        }
        item {
            Option(
                "Sleep timer",
                if (sleepAt ==
                    null
                ) {
                    "Off"
                } else {
                    "$minutesLeft min left"
                },
                R.drawable.ic_timer,
                Sunset.Amber
            ) {
                // Off, 15, 30, 45, 60 minutes, then off again.
                val next = if (sleepAt == null) 15 else (minutesLeft + 14) / 15 * 15 + 15
                PlaybackService.sleepAt.value = if (next > 60) null else System.currentTimeMillis() + next * 60_000L
            }
        }
        item {
            Option("Earbuds", "Connect or switch", R.drawable.ic_earbuds, Sunset.Pink) { openEarbudsPicker(context) }
        }
    }
}

@Composable
private fun Option(title: String, value: String, icon: Int, tint: Color, onClick: () -> Unit) = FilledTonalButton(
    onClick = onClick,
    modifier = Modifier.fillMaxWidth(),
    icon = { Icon(painterResource(icon), null, tint = tint) },
    secondaryLabel = { Text(value) }
) { Text(title) }

/** The music volume, kept up to date while on screen. */
@Composable
private fun rememberVolume(): Volume {
    val context = LocalContext.current
    val volume = remember { Volume(context) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(volume, lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { volume.sync() } }
    return volume
}

/** The music volume, as a State. Talking to the system can block, so [sync] does it in the background. */
private class Volume(context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    private var index by mutableIntStateOf(audio.getStreamVolume(AudioManager.STREAM_MUSIC))
    val level: Float get() = index / max.toFloat()

    /** Goes up on every change, even if the volume was already at its limit. */
    var changes by mutableIntStateOf(0)
        private set

    /** The newest volume asked for and not yet set, so fast turns don't queue up. */
    private var wanted: Int? = null
    private val turned = Channel<Unit>(Channel.CONFLATED)

    fun change(steps: Int) {
        index = (index + steps).coerceIn(0, max)
        wanted = index
        changes++
        turned.trySend(Unit)
    }

    /** Sets what was asked for, and once a second picks up changes made elsewhere (earbud buttons). */
    suspend fun sync() {
        while (true) {
            val set = wanted.also { wanted = null }
            val asked = changes
            val actual = withContext(Dispatchers.IO) {
                if (set != null) runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, set, 0) }
                audio.getStreamVolume(AudioManager.STREAM_MUSIC)
            }
            // Turned again meanwhile: what was just read is already out of date.
            if (changes == asked) index = actual
            withTimeoutOrNull(1000) { turned.receive() }
        }
    }
}

private fun openEarbudsPicker(context: Context) {
    // Extras documented for Wear OS: only audio devices, and close once one is connected.
    val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
        .putExtra("EXTRA_CONNECTION_ONLY", true)
        .putExtra("EXTRA_CLOSE_ON_CONNECT", true)
        .putExtra("android.bluetooth.devicepicker.extra.FILTER_TYPE", 1)
    runCatching { context.startActivity(intent) }
}
