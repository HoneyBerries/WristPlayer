package com.wristplayer.phone

import android.content.Context
import android.os.SystemClock
import com.google.android.gms.wearable.Wearable
import com.wristplayer.protocol.LibraryRequest
import com.wristplayer.protocol.Playlist
import com.wristplayer.protocol.WatchLibrary
import com.wristplayer.protocol.pack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import org.json.JSONArray

data class WatchState(
    /** Null while still looking. */
    val status: WatchStatus? = null,
    /** The last known contents; kept while the watch is away. */
    val library: WatchLibrary? = null,
    val busy: Boolean = false,
    val problem: String? = null
)

/** Everything the phone knows about the watch. */
object WatchRepo {
    private val _state = MutableStateFlow(WatchState())
    val state: StateFlow<WatchState> = _state
    private val oneAtATime = Mutex()

    /** For changes that must finish even if the screen that asked is closed. */
    private val appScope = MainScope()

    /** The latest playlist save or delete, so an editor recreated meanwhile can still learn how it went. */
    private var playlistChange: Pair<String, Deferred<Boolean>>? = null

    /** When a request last failed, unless one has worked or the connection has changed since. */
    private var failedAt: Long? = null

    /** A failure has been shown for this connection, so automatic refreshes stay quiet. */
    private var reported = false
    private const val RETRY_MS = 60_000L

    /** [reload] also re-reads the watch's library when it was already connected. */
    suspend fun checkConnection(context: Context, reload: Boolean = false) {
        val status = try {
            findWatch(context)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            WatchStatus.NotConnected
        }
        val reconnected = setStatus(status)
        if (status !is WatchStatus.Ready) return
        // Without a library keep trying, but not on every check if the watch isn't answering.
        val retry =
            _state.value.library == null &&
                failedAt.let { it == null || SystemClock.elapsedRealtime() - it >= RETRY_MS }
        if (reload || reconnected || retry) refresh(context, automatic = true)
    }

    /** Returns whether this is a different connection from before. */
    private fun setStatus(status: WatchStatus): Boolean {
        val changed = (_state.value.status as? WatchStatus.Ready)?.node?.id != (status as? WatchStatus.Ready)?.node?.id
        if (changed) {
            failedAt = null
            reported = false
        }
        _state.update { it.copy(status = status) }
        return changed
    }

    /** An [automatic] refresh, one the user didn't ask for, reports failure only once per connection. */
    suspend fun refresh(context: Context, automatic: Boolean = false) =
        request(context, LibraryRequest.GET, automatic = automatic)

    /** For the sender, which may find the watch before any screen has looked. */
    suspend fun refresh(context: Context, watch: WatchStatus.Ready): Boolean {
        setStatus(watch)
        return refresh(context, automatic = true)
    }

    fun deleteSongs(context: Context, ids: Collection<String>) =
        change(context, LibraryRequest.DELETE_SONGS, JSONArray(ids).toString())

    fun savePlaylist(context: Context, playlist: Playlist) {
        playlistChange = playlist.id to change(context, LibraryRequest.SAVE_PLAYLIST, playlist.toJson().toString())
    }

    fun deletePlaylist(context: Context, id: String) {
        playlistChange = id to change(context, LibraryRequest.DELETE_PLAYLIST, id)
    }

    /** Whether the latest save or delete of this playlist worked, or null if there hasn't been one. */
    fun playlistResult(id: String): Deferred<Boolean>? = playlistChange?.takeIf { it.first == id }?.second

    private fun change(context: Context, path: String, data: String): Deferred<Boolean> {
        val app = context.applicationContext
        return appScope.async { request(app, path, data) }
    }

    fun clearProblem() = _state.update { it.copy(problem = null) }

    /** Returns whether it worked; if not, [WatchState.problem] says why. */
    private suspend fun request(
        context: Context,
        path: String,
        data: String = "",
        automatic: Boolean = false
    ): Boolean = oneAtATime.withLock {
        val node = (_state.value.status as? WatchStatus.Ready)?.node
        if (node == null) {
            if (!automatic) _state.update { it.copy(problem = "Your watch isn't connected") }
            return@withLock false
        }
        _state.update { it.copy(busy = true) }
        try {
            val answer = withTimeout(30_000) {
                Wearable.getMessageClient(context).sendRequest(node.id, path, pack(data)).await()
            }
            val library = WatchLibrary.decode(answer)
            failedAt = null
            _state.update { it.copy(library = library, problem = null) }
            true
        } catch (e: Exception) {
            if (e is CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) throw e
            android.util.Log.w("WristPlayer", "Request $path failed", e)
            failedAt = SystemClock.elapsedRealtime()
            if (!automatic || !reported) {
                reported = true
                _state.update {
                    it.copy(
                        problem = "The watch didn't answer. Keep it close and " +
                            "make sure Wrist Player there is up to date."
                    )
                }
            }
            false
        } finally {
            _state.update { it.copy(busy = false) }
        }
    }
}
