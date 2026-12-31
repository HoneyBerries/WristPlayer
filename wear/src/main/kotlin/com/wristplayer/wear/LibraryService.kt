package com.wristplayer.wear

import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.WearableListenerService
import com.wristplayer.protocol.LibraryRequest
import com.wristplayer.protocol.Playlist
import com.wristplayer.protocol.strings
import com.wristplayer.protocol.unpack
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/** Lets the phone app see and tidy up the songs and playlists on this watch. */
class LibraryService : WearableListenerService() {

    // Runs on a background thread, so it may block.
    override fun onRequest(nodeId: String, path: String, data: ByteArray): Task<ByteArray>? {
        return try {
            val text = unpack(data)
            runBlocking {
                val context = applicationContext
                when (path) {
                    LibraryRequest.GET -> Unit

                    LibraryRequest.DELETE_SONGS -> Library.delete(context, JSONArray(text).strings().toSet())

                    LibraryRequest.SAVE_PLAYLIST -> {
                        val new = Playlist.fromJson(JSONObject(text))
                        Saved.update(context) { saved ->
                            val exists = saved.playlists.any { it.id == new.id }
                            saved.copy(
                                playlists = if (exists) {
                                    saved.playlists.map {
                                        if (it.id ==
                                            new.id
                                        ) {
                                            new
                                        } else {
                                            it
                                        }
                                    }
                                } else {
                                    saved.playlists + new
                                }
                            )
                        }
                    }

                    LibraryRequest.DELETE_PLAYLIST ->
                        Saved.update(context) { saved ->
                            saved.copy(playlists = saved.playlists.filter { it.id != text })
                        }

                    else -> return@runBlocking null
                }
                Tasks.forResult(Library.describe(context).encode())
            }
        } catch (e: Exception) {
            Tasks.forException(e)
        }
    }
}
