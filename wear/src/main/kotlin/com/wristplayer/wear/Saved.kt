package com.wristplayer.wear

import android.content.Context
import com.wristplayer.protocol.Playlist
import com.wristplayer.protocol.strings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

data class SavedData(val favourites: Set<String> = emptySet(), val playlists: List<Playlist> = emptyList())

/** Favourites and playlists, kept across restarts. Both refer to songs by [Song.id]. */
object Saved {
    private var state: MutableStateFlow<SavedData>? = null

    fun data(context: Context): StateFlow<SavedData> = flow(context)

    @Synchronized
    fun update(context: Context, change: (SavedData) -> SavedData) {
        val flow = flow(context)
        val new = change(flow.value)
        prefs(context).edit()
            .putString("favourites", JSONArray(new.favourites).toString())
            .putString("playlists", JSONArray(new.playlists.map { it.toJson() }).toString())
            .apply()
        flow.value = new
    }

    fun toggleFavourite(context: Context, id: String) = update(context) {
        it.copy(favourites = if (id in it.favourites) it.favourites - id else it.favourites + id)
    }

    @Synchronized
    private fun flow(context: Context) = state ?: MutableStateFlow(
        SavedData(
            favourites = JSONArray(prefs(context).getString("favourites", "[]")).strings().toSet(),
            playlists = JSONArray(prefs(context).getString("playlists", "[]")).let { all ->
                List(all.length()) { Playlist.fromJson(all.getJSONObject(it) as JSONObject) }
            }
        )
    ).also { state = it }

    private fun prefs(context: Context) = context.getSharedPreferences("saved", Context.MODE_PRIVATE)
}
