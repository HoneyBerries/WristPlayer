package com.wristplayer.wear

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.annotation.OptIn
import androidx.core.content.edit
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.ui.WearUnsuitableOutputPlaybackSuppressionResolverListener
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.wristplayer.protocol.strings
import kotlin.random.Random
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import org.json.JSONArray

/** Plays music with the screen off and the app closed. */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    companion object {
        /** When to stop playing, in [System.currentTimeMillis] time; null when the timer is off. */
        val sleepAt = MutableStateFlow<Long?>(null)

        /** The title of the unplayable song just passed over, for a short while; null otherwise. */
        val skipped = MutableStateFlow<String?>(null)
        private const val SKIPPED_MS = 8_000L
    }

    private val scope = MainScope()
    private var session: MediaSession? = null
    private lateinit var player: ExoPlayer

    /** The last move was to an earlier song, so an unplayable one is skipped that way too. */
    private var backwards = false

    /** Unplayable songs passed over since one last played or the user last asked for something. */
    private var errorsInARow = 0

    /** An undecodable song, not the user, paused the player. */
    private var pausedByBadSong = false
    private var forgetSkipped: Job? = null

    /** Goes up when playback resumes, to restart the sleep timer's wait. */
    private val resumes = MutableStateFlow(0)

    override fun onCreate() {
        super.onCreate()
        val music = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
        player = ExoPlayer.Builder(this)
            .setAudioAttributes(music, true) // true: handle audio focus
            .setHandleAudioBecomingNoisy(true) // pause when the earbuds disconnect
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .setSuppressPlaybackOnUnsuitableOutput(!BuildConfig.ALLOW_SPEAKER)
            .build()
        // No earbuds connected: open the system's Bluetooth picker, then start once connected.
        player.addListener(WearUnsuitableOutputPlaybackSuppressionResolverListener(this))
        player.addListener(KeepGoing())

        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        session = MediaSession.Builder(this, NoteDirection(player))
            .setSessionActivity(openApp)
            .setCallback(FindSongs())
            .build()

        scope.launch {
            restore(Library.load(this@PlaybackService))
            // Songs deleted here or from the phone also leave the queue.
            Library.songs.filterNotNull().collect { songs ->
                val ids = songs.mapTo(HashSet()) { it.id }
                // With "This song", removing the current song would end playback: there is no
                // "next" to move on to. Turn repeat off while the queue changes.
                val repeat = player.repeatMode
                if (repeat == Player.REPEAT_MODE_ONE) player.repeatMode = Player.REPEAT_MODE_OFF
                for (i in player.mediaItemCount - 1 downTo 0) {
                    if (player.getMediaItemAt(i).mediaId !in ids) player.removeMediaItem(i)
                }
                player.repeatMode = repeat
            }
        }
        scope.launch {
            while (true) {
                delay(15_000)
                if (player.isPlaying) savePosition()
            }
        }
        scope.launch {
            combine(sleepAt, resumes) { at, _ -> at }.collectLatest { at ->
                if (at == null) return@collectLatest
                delay(at - System.currentTimeMillis())
                pausedByBadSong = false // stay paused, even if the user skips on
                player.pause()
                sleepAt.value = null
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onDestroy() {
        savePosition()
        scope.cancel()
        sleepAt.value = null
        skipped.value = null
        session?.release()
        session = null
        player.release()
        super.onDestroy()
    }

    // ---- Picking up where you left off ----

    private val prefs by lazy { getSharedPreferences("queue", Context.MODE_PRIVATE) }

    private fun saveQueue() = prefs.edit {
        putString("songs", JSONArray(List(player.mediaItemCount) { player.getMediaItemAt(it).mediaId }).toString())
        putBoolean("shuffle", player.shuffleModeEnabled)
        putInt("repeat", player.repeatMode)
    }

    private fun savePosition() {
        val current = player.currentMediaItem ?: return
        prefs.edit {
            putString("current", current.mediaId)
            putLong("position", player.currentPosition)
        }
    }

    private fun restore(songs: List<Song>) {
        if (player.mediaItemCount > 0) return // something was already started
        val byId = songs.associateBy { it.id }
        val queue = JSONArray(prefs.getString("songs", "[]")).strings().mapNotNull(byId::get)
        val current = queue.indexOfFirst { it.id == prefs.getString("current", null) }
        val position = if (current >= 0) prefs.getLong("position", 0) else 0
        player.shuffleModeEnabled = prefs.getBoolean("shuffle", false)
        player.repeatMode = prefs.getInt("repeat", Player.REPEAT_MODE_OFF)
        if (queue.isNotEmpty()) {
            player.setMediaItems(queue.map(Song::toMediaItem), maxOf(current, 0), position)
            if (player.shuffleModeEnabled) shuffleFromCurrent()
            player.prepare()
        }
    }

    /** A new shuffle order with the current song first, so that all the others still follow. */
    private fun shuffleFromCurrent() {
        if (player.mediaItemCount == 0) return
        val current = player.currentMediaItemIndex
        val rest = (0 until player.mediaItemCount).filter { it != current }.shuffled()
        player.setShuffleOrder(DefaultShuffleOrder((listOf(current) + rest).toIntArray(), Random.nextLong()))
    }

    /** delay() stands still while the watch sleeps, so go by the clock when playback resumes. */
    private fun checkSleepTimer() {
        val at = sleepAt.value ?: return
        // Ran out while paused: the user just pressed play, so let the music carry on.
        if (System.currentTimeMillis() >= at) sleepAt.value = null else resumes.value++
    }

    private inner class KeepGoing : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying && !player.currentTracks.cantPlayAudio) {
                errorsInARow = 0
                backwards = false
            }
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            if (shuffleModeEnabled) shuffleFromCurrent()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (playWhenReady) {
                pausedByBadSong = false
                checkSleepTimer()
            }
        }

        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
            if (playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE) checkSleepTimer()
        }

        override fun onEvents(p: Player, events: Player.Events) {
            if (events.containsAny(
                    Player.EVENT_TIMELINE_CHANGED,
                    Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                    Player.EVENT_REPEAT_MODE_CHANGED
                )
            ) {
                saveQueue()
            }
            if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_IS_PLAYING_CHANGED)) savePosition()
            // Also checked on ready and on play, in case the same unplayable song comes round again.
            if (events.containsAny(
                    Player.EVENT_TRACKS_CHANGED,
                    Player.EVENT_PLAYBACK_STATE_CHANGED,
                    Player.EVENT_PLAY_WHEN_READY_CHANGED
                ) && p.currentTracks.cantPlayAudio && !skipOn() && p.playWhenReady
            ) {
                pausedByBadSong = true
                p.pause()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            skipOn()
        }

        /** One broken file shouldn't end the music, but don't spin through a whole broken library. */
        private fun skipOn(): Boolean {
            if (++errorsInARow > 5 || player.repeatMode == Player.REPEAT_MODE_ONE) return false
            if (!player.hasPreviousMediaItem()) backwards = false // nothing earlier: go forwards
            if (!backwards && !player.hasNextMediaItem()) return false
            showSkipped(player.currentMediaItem?.mediaMetadata?.title?.toString().orEmpty())
            if (backwards) player.seekToPreviousMediaItem() else player.seekToNextMediaItem()
            player.prepare()
            return true
        }
    }

    /** Replaces any message still showing, so several broken songs don't pile up. */
    private fun showSkipped(title: String) {
        skipped.value = title
        forgetSkipped?.cancel()
        forgetSkipped = scope.launch {
            delay(SKIPPED_MS)
            skipped.value = null
        }
    }

    /**
     * What the screen, earbuds and notification control: notes what the user asked for, and which
     * way they last moved.
     */
    private inner class NoteDirection(player: Player) : ForwardingPlayer(player) {
        override fun play() {
            errorsInARow = 0
            super.play()
        }

        override fun pause() {
            pausedByBadSong = false // now the user wants it paused
            super.pause()
        }

        override fun setPlayWhenReady(playWhenReady: Boolean) {
            if (playWhenReady) errorsInARow = 0 else pausedByBadSong = false
            super.setPlayWhenReady(playWhenReady)
        }

        override fun seekToPrevious() = back { super.seekToPrevious() }
        override fun seekToPreviousMediaItem() = back { super.seekToPreviousMediaItem() }
        override fun seekToNext() = forward { super.seekToNext() }
        override fun seekToNextMediaItem() = forward { super.seekToNextMediaItem() }

        private fun back(seek: () -> Unit) {
            val before = backwards
            val from = currentMediaItemIndex
            backwards = true
            move(seek)
            // Previous may only have restarted the current song.
            if (currentMediaItemIndex == from) backwards = before
        }

        private fun forward(seek: () -> Unit) {
            backwards = false
            move(seek)
        }

        /** Seeks, and gets going again if an unplayable song had stopped the music. */
        private fun move(seek: () -> Unit) {
            errorsInARow = 0
            val from = currentMediaItemIndex
            val position = currentPosition
            seek()
            if (currentMediaItemIndex == from && currentPosition == position) return // nowhere to go
            if (playerError != null) prepare()
            // Not play(), which would also undo a pause the user asked for.
            if (pausedByBadSong) super.play()
        }
    }

    /** Controllers only pass media IDs; look the songs up here. */
    private inner class FindSongs : MediaSession.Callback {
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>
        ): ListenableFuture<List<MediaItem>> {
            // A new queue.
            backwards = false
            errorsInARow = 0
            val byId = Library.songs.value.orEmpty().associateBy { it.id }
            return Futures.immediateFuture(mediaItems.mapNotNull { byId[it.mediaId]?.toMediaItem() })
        }
    }
}
