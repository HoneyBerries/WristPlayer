package com.wristplayer.phone

import android.content.Context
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
    val problem: String? = null,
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

    /** [reload] also re-reads the watch's library when it was already connected. */
    suspend fun checkConnection(context: Context, reload: Boolean = false) {
        val status = try {
            findWatch(context)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            WatchStatus.NotConnected
        }
        val before = _state.value.status
        _state.update { it.copy(status = status) }
        if (status is WatchStatus.Ready && (reload || before !is WatchStatus.Ready || _state.value.library == null)) refresh(context)
    }

    suspend fun refresh(context: Context) = request(context, LibraryRequest.GET)

    /** For the sender, which may find the watch before any screen has looked. */
    suspend fun refresh(context: Context, watch: WatchStatus.Ready): Boolean {
        _state.update { it.copy(status = watch) }
        return refresh(context)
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
    private suspend fun request(context: Context, path: String, data: String = ""): Boolean = oneAtATime.withLock {
        val node = (_state.value.status as? WatchStatus.Ready)?.node
        if (node == null) {
            _state.update { it.copy(problem = "Your watch isn't connected") }
            return@withLock false
        }
        _state.update { it.copy(busy = true) }
        try {
            val answer = withTimeout(30_000) {
                Wearable.getMessageClient(context).sendRequest(node.id, path, pack(data)).await()
            }
            val library = WatchLibrary.decode(answer)
            _state.update { it.copy(library = library, problem = null) }
            true
        } catch (e: Exception) {
            if (e is CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) throw e
            android.util.Log.w("WristPlayer", "Request $path failed", e)
            _state.update { it.copy(problem = "The watch didn't answer. Keep it close and make sure Wrist Player there is up to date.") }
            false
        } finally {
            _state.update { it.copy(busy = false) }
        }
    }
}
