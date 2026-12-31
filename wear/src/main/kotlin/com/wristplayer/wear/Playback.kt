package com.wristplayer.wear

import androidx.compose.runtime.*
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import kotlinx.coroutines.delay

data class Playback(
    val id: String? = null,
    val title: String = "",
    val artist: String = "",
    val playing: Boolean = false,
    val shuffle: Boolean = false,
    val repeat: Int = Player.REPEAT_MODE_OFF,
    val needsEarbuds: Boolean = false,
    val failed: Boolean = false,
    val progress: Float = 0f
)

/** What the player is doing, kept up to date while on screen. */
@Composable
fun rememberPlayback(player: Player?): Playback {
    var state by remember { mutableStateOf(player?.snapshot() ?: Playback()) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onEvents(p: Player, events: Player.Events) {
                state = p.snapshot()
            }
        }
        player?.addListener(listener)
        state = player?.snapshot() ?: Playback()
        onDispose { player?.removeListener(listener) }
    }
    LaunchedEffect(player, state.playing) {
        while (state.playing && player != null) {
            delay(1000)
            state = player.snapshot()
        }
    }
    return state
}

private fun Player.snapshot() = Playback(
    id = currentMediaItem?.mediaId,
    title = currentMediaItem?.mediaMetadata?.title?.toString().orEmpty(),
    artist = currentMediaItem?.mediaMetadata?.artist?.toString().orEmpty(),
    // Counts brief buffering as playing, so the button doesn't flicker.
    playing = playWhenReady && (playbackState == Player.STATE_READY || playbackState == Player.STATE_BUFFERING) &&
        playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_UNSUITABLE_AUDIO_OUTPUT,
    shuffle = shuffleModeEnabled,
    repeat = repeatMode,
    needsEarbuds = playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_UNSUITABLE_AUDIO_OUTPUT,
    failed = playerError != null || (currentTracks.cantPlayAudio && !playWhenReady),
    progress = if (duration > 0) (currentPosition.toFloat() / duration).coerceIn(0f, 1f) else 0f
)

/** A format the watch can't decode: it would just play as silence, with no error. */
val Tracks.cantPlayAudio: Boolean
    get() {
        val audio = groups.filter { it.type == C.TRACK_TYPE_AUDIO } // none while still loading
        return audio.isNotEmpty() && audio.none { it.isSupported(true) } // true: allow exceeding capabilities
    }

/** Plays [songs] in order from [start], or shuffled when it is null. */
fun Player.playSongs(songs: List<Song>, start: Int? = null) {
    shuffleModeEnabled = start == null
    val items = songs.map(Song::toMediaItem)
    // Without a start index the player begins where the shuffle order does, so every song gets a turn.
    if (start == null) setMediaItems(items) else setMediaItems(items, start, C.TIME_UNSET)
    prepare()
    play()
}

fun Player.playOrPause(playing: Boolean) {
    if (playing) return pause()
    if (playbackState == Player.STATE_IDLE) prepare()
    if (playbackState == Player.STATE_ENDED && mediaItemCount > 0) {
        seekToDefaultPosition(currentTimeline.getFirstWindowIndex(shuffleModeEnabled))
    }
    // Toggling again reopens the earbuds picker if it was dismissed.
    pause()
    play()
}
