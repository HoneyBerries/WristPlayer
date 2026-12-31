package com.wristplayer.protocol

import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import org.json.JSONArray
import org.json.JSONObject

/** Requests the phone makes about the watch's library. Every answer is a fresh [WatchLibrary]. */
object LibraryRequest {
    const val GET = "/library/get"

    /** Data: JSON array of song IDs. */
    const val DELETE_SONGS = "/library/delete-songs"

    /** Data: a [Playlist]; creates it, or replaces the one with the same ID. */
    const val SAVE_PLAYLIST = "/library/save-playlist"

    /** Data: the playlist ID. */
    const val DELETE_PLAYLIST = "/library/delete-playlist"
}

/** [id] is the file name on the watch. */
data class WatchSong(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val size: Long
)

data class Playlist(val id: String, val name: String, val songs: List<String>) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("songs", JSONArray(songs))

    companion object {
        fun fromJson(json: JSONObject) =
            Playlist(json.getString("id"), json.getString("name"), json.getJSONArray("songs").strings())
    }
}

data class WatchLibrary(
    val songs: List<WatchSong>,
    val playlists: List<Playlist>,
    val freeBytes: Long,
    val totalBytes: Long
) {
    fun encode(): ByteArray {
        val json = JSONObject()
            .put("free", freeBytes).put("total", totalBytes)
            .put("playlists", JSONArray(playlists.map { it.toJson() }))
            .put(
                "songs",
                JSONArray(
                    songs.map {
                        JSONArray(listOf(it.id, it.title, it.artist, it.album, it.durationMs, it.size))
                    }
                )
            )
        return pack(json.toString())
    }

    companion object {
        fun decode(bytes: ByteArray): WatchLibrary {
            val json = JSONObject(unpack(bytes))
            return WatchLibrary(
                songs = json.getJSONArray("songs").let { all ->
                    List(all.length()) { i ->
                        val s = all.getJSONArray(i)
                        WatchSong(
                            s.getString(0),
                            s.getString(1),
                            s.getString(2),
                            s.getString(3),
                            s.getLong(4),
                            s.getLong(5)
                        )
                    }
                },
                playlists = json.getJSONArray("playlists").let { all ->
                    List(all.length()) { Playlist.fromJson(all.getJSONObject(it)) }
                },
                freeBytes = json.getLong("free"),
                totalBytes = json.getLong("total")
            )
        }
    }
}

/** Request and answer data is compressed text, because a message may only be about 100 KB. */
fun pack(text: String): ByteArray {
    val out = ByteArrayOutputStream()
    GZIPOutputStream(out).use { it.write(text.toByteArray()) }
    return out.toByteArray()
}

fun unpack(bytes: ByteArray): String = GZIPInputStream(bytes.inputStream()).use { it.readBytes().decodeToString() }

fun JSONArray.strings(): List<String> = List(length()) { getString(it) }
