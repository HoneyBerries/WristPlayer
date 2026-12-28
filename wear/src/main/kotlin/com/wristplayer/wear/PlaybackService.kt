package com.wristplayer.wear

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.annotation.OptIn
import androidx.core.content.edit
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.ui.WearUnsuitableOutputPlaybackSuppressionResolverListener
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.wristplayer.protocol.strings
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import org.json.JSONArray

/** Plays music with the screen off and the app closed. */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    companion object {
        /** When to stop playing, in [System.currentTimeMillis] time; null when the timer is off. */
        val sleepAt = MutableStateFlow<Long?>(null)
    }

    private val scope = MainScope()
    private var session: MediaSession? = null
    private lateinit var player: ExoPlayer

    override fun onCreate() {
        super.onCreate()
        val music = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
        player = ExoPlayer.Builder(this)
            .setAudioAttributes(music, /* handleAudioFocus= */ true)
            .setHandleAudioBecomingNoisy(true) // pause when the earbuds disconnect
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .setSuppressPlaybackOnUnsuitableOutput(!BuildConfig.ALLOW_SPEAKER)
            .build()
        // No earbuds connected: open the system's Bluetooth picker, then start once connected.
        player.addListener(WearUnsuitableOutputPlaybackSuppressionResolverListener(this))
        player.addListener(KeepGoing())

        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        session = MediaSession.Builder(this, player)
            .setSessionActivity(openApp)
            .setCallback(FindSongs())
            .build()

        scope.launch {
            restore(Library.load(this@PlaybackService))
            // Songs deleted here or from the phone also leave the queue.
            Library.songs.filterNotNull().collect { songs ->
                val ids = songs.mapTo(HashSet()) { it.id }
                for (i in player.mediaItemCount - 1 downTo 0)
                    if (player.getMediaItemAt(i).mediaId !in ids) player.removeMediaItem(i)
            }
        }
        scope.launch {
            while (true) { delay(15_000); if (player.isPlaying) savePosition() }
        }
        scope.launch {
            sleepAt.collectLatest { at ->
                if (at == null) return@collectLatest
                delay(at - System.currentTimeMillis())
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
            player.prepare()
        }
    }

    private inner class KeepGoing : Player.Listener {
        private var errorsInARow = 0

        override fun onIsPlayingChanged(isPlaying: Boolean) { if (isPlaying) errorsInARow = 0 }

        override fun onEvents(p: Player, events: Player.Events) {
            if (events.containsAny(
                    Player.EVENT_TIMELINE_CHANGED, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED, Player.EVENT_REPEAT_MODE_CHANGED
                )
            ) saveQueue()
            if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_IS_PLAYING_CHANGED)) savePosition()
        }

        /** One broken file shouldn't end the music, but don't spin through a whole broken library. */
        override fun onPlayerError(error: PlaybackException) {
            if (++errorsInARow <= 5 && player.hasNextMediaItem() && player.repeatMode != Player.REPEAT_MODE_ONE) {
                player.seekToNextMediaItem()
                player.prepare()
            }
        }
    }

    /** Controllers only pass media IDs; look the songs up here. */
    private inner class FindSongs : MediaSession.Callback {
        override fun onAddMediaItems(
            mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: List<MediaItem>
        ): ListenableFuture<List<MediaItem>> {
            val byId = Library.songs.value.orEmpty().associateBy { it.id }
            return Futures.immediateFuture(mediaItems.mapNotNull { byId[it.mediaId]?.toMediaItem() })
        }
    }
}
