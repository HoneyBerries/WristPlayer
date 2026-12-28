package com.wristplayer.wear

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.provider.Settings
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.foundation.requestFocusOnHierarchyActive
import androidx.wear.compose.material3.*
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun WristPlayerApp(player: Player?) = MaterialTheme {
    AppScaffold {
        val nav = rememberSwipeDismissableNavController()
        // The nav host holds on to the content it was first given, when the player had not
        // connected yet, so the screens must read the current one through a State.
        val current by rememberUpdatedState(player)
        SwipeDismissableNavHost(nav, startDestination = "songs") {
            composable("songs") { SongsScreen(current) { nav.navigate("player") { launchSingleTop = true } } }
            composable("player") { PlayerScreen(current) }
        }
    }
}

@Composable
private fun SongsScreen(player: Player?, openPlayer: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val songs by Library.songs.collectAsState()
    val now = rememberPlayback(player)
    val list = rememberScalingLazyListState()
    var toDelete by remember { mutableStateOf<Song?>(null) }

    fun play(all: List<Song>, start: Int, shuffle: Boolean) {
        val p = player ?: return
        p.shuffleModeEnabled = shuffle
        p.setMediaItems(all.map(Song::toMediaItem), start, C.TIME_UNSET)
        p.prepare()
        p.play()
        openPlayer()
    }

    ScreenScaffold(scrollState = list) { padding ->
        val all = songs
        ScalingLazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = padding) {
            item { ListHeader { Text(if (all.isNullOrEmpty()) "Wrist Player" else "${all.size} song${if (all.size == 1) "" else "s"}") } }
            if (all == null) {
                item { CircularProgressIndicator() }
            } else if (all.isEmpty()) {
                item {
                    Text(
                        "No songs yet. Open Wrist Player on your phone to send some.",
                        Modifier.fillMaxWidth(), textAlign = TextAlign.Center
                    )
                }
            } else {
                if (now.title.isNotEmpty()) item {
                    Button(onClick = openPlayer, modifier = Modifier.fillMaxWidth(),
                        icon = { Icon(painterResource(R.drawable.ic_note), null) },
                        secondaryLabel = { Text(now.title, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    ) { Text("Now playing") }
                }
                item {
                    FilledTonalButton(onClick = { play(all, all.indices.random(), true) },
                        modifier = Modifier.fillMaxWidth(),
                        icon = { Icon(painterResource(R.drawable.ic_shuffle), null) }
                    ) { Text("Shuffle all") }
                }
                items(all, key = { it.file.name }) { song ->
                    FilledTonalButton(
                        onClick = { play(all, all.indexOf(song), false) },
                        onLongClick = { toDelete = song },
                        onLongClickLabel = "Delete",
                        modifier = Modifier.fillMaxWidth(),
                        secondaryLabel = if (song.artist.isEmpty()) null else ({
                            Text(song.artist, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        })
                    ) { Text(song.title, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                }
            }
        }
    }

    // Keep the last song around so its name does not vanish while the dialog animates away.
    var shown by remember { mutableStateOf<Song?>(null) }
    toDelete?.let { shown = it }
    AlertDialog(
        visible = toDelete != null,
        onDismissRequest = { toDelete = null },
        title = { Text("Delete from watch?") },
        text = { Text(shown?.title.orEmpty(), textAlign = TextAlign.Center) },
        confirmButton = {
            AlertDialogDefaults.ConfirmButton(onClick = {
                val song = toDelete
                toDelete = null
                if (song != null) {
                    player?.let { p ->
                        (p.mediaItemCount - 1 downTo 0)
                            .filter { p.getMediaItemAt(it).mediaId == song.file.name }
                            .forEach(p::removeMediaItem)
                    }
                    scope.launch { Library.delete(context.applicationContext, song) }
                }
            })
        },
        dismissButton = { AlertDialogDefaults.DismissButton(onClick = { toDelete = null }) }
    )
}

@Composable
private fun PlayerScreen(player: Player?) {
    val context = LocalContext.current
    val now = rememberPlayback(player)
    val audio = remember { context.getSystemService(AudioManager::class.java) }
    val maxVolume = remember { audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }
    var volume by remember { mutableIntStateOf(0) }
    var volumeTurns by remember { mutableIntStateOf(0) }
    var showVolume by remember { mutableStateOf(false) }
    var turned by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(volumeTurns) {
        if (volumeTurns > 0) { showVolume = true; delay(1500); showVolume = false }
    }

    // A State, because the ring keeps the first progress lambda it is given.
    val ring by rememberUpdatedState(if (showVolume) volume / maxVolume.toFloat() else now.progress)

    // The crown changes the volume here.
    ScreenScaffold {
        Box(
            Modifier.fillMaxSize()
                .onRotaryScrollEvent {
                    turned += it.verticalScrollPixels
                    val steps = (turned / 60f).toInt()
                    if (steps != 0) {
                        turned -= steps * 60f
                        repeat(kotlin.math.abs(steps)) {
                            audio.adjustStreamVolume(
                                AudioManager.STREAM_MUSIC,
                                if (steps > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, 0
                            )
                        }
                        volume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                        volumeTurns++
                    }
                    true
                }
                .requestFocusOnHierarchyActive()
                .focusable(),
            contentAlignment = Alignment.Center
        ) {
            CircularProgressIndicator(
                progress = { ring },
                modifier = Modifier.fillMaxSize().padding(4.dp), strokeWidth = 5.dp
            )
            Column(
                Modifier.fillMaxSize().padding(horizontal = 22.dp),
                Arrangement.spacedBy(6.dp, Alignment.CenterVertically), Alignment.CenterHorizontally
            ) {
                Column(Modifier.padding(horizontal = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(now.title.ifEmpty { "Nothing playing" }, Modifier.basicMarquee(),
                        style = MaterialTheme.typography.titleMedium, maxLines = 1)
                    Text(
                        when {
                            showVolume -> "Volume ${volume * 100 / maxVolume}%"
                            now.needsEarbuds -> "Connect earbuds"
                            now.failed -> "Can't play this file"
                            else -> now.artist
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { player?.seekToPrevious() }) { Icon(painterResource(R.drawable.ic_previous), "Previous") }
                    FilledIconButton(
                        onClick = {
                            player?.run {
                                if (now.playing) pause()
                                else {
                                    if (playbackState == Player.STATE_IDLE) prepare()
                                    if (playbackState == Player.STATE_ENDED) seekToDefaultPosition(0)
                                    // Toggling again reopens the earbuds picker if it was dismissed.
                                    pause(); play()
                                }
                            }
                        },
                        modifier = Modifier.size(60.dp)
                    ) {
                        if (now.playing) Icon(painterResource(R.drawable.ic_pause), "Pause", Modifier.size(32.dp))
                        else Icon(painterResource(R.drawable.ic_play), "Play", Modifier.size(32.dp))
                    }
                    IconButton(onClick = { player?.seekToNext() }) { Icon(painterResource(R.drawable.ic_next), "Next") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    IconToggleButton(
                        checked = now.shuffle,
                        onCheckedChange = { player?.shuffleModeEnabled = it },
                        modifier = Modifier.size(40.dp)
                    ) { Icon(painterResource(R.drawable.ic_shuffle), "Shuffle") }
                    IconButton(onClick = { openEarbudsPicker(context) }, modifier = Modifier.size(40.dp)) {
                        Icon(painterResource(R.drawable.ic_earbuds), "Connect earbuds")
                    }
                }
            }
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

private data class Playback(
    val title: String = "", val artist: String = "", val playing: Boolean = false, val shuffle: Boolean = false,
    val needsEarbuds: Boolean = false, val failed: Boolean = false, val progress: Float = 0f,
)

/** What the player is doing, kept up to date while on screen. */
@Composable
private fun rememberPlayback(player: Player?): Playback {
    var state by remember { mutableStateOf(Playback()) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onEvents(p: Player, events: Player.Events) { state = p.snapshot() }
        }
        player?.addListener(listener)
        state = player?.snapshot() ?: Playback()
        onDispose { player?.removeListener(listener) }
    }
    LaunchedEffect(player, state.playing) {
        while (state.playing && player != null) { delay(1000); state = player.snapshot() }
    }
    return state
}

private fun Player.snapshot() = Playback(
    title = currentMediaItem?.mediaMetadata?.title?.toString().orEmpty(),
    artist = currentMediaItem?.mediaMetadata?.artist?.toString().orEmpty(),
    // Counts brief buffering as playing, so the button doesn't flicker.
    playing = playWhenReady && (playbackState == Player.STATE_READY || playbackState == Player.STATE_BUFFERING) &&
        playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_UNSUITABLE_AUDIO_OUTPUT,
    shuffle = shuffleModeEnabled,
    needsEarbuds = playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_UNSUITABLE_AUDIO_OUTPUT,
    failed = playerError != null,
    progress = if (duration > 0) (currentPosition.toFloat() / duration).coerceIn(0f, 1f) else 0f,
)
