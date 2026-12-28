package com.wristplayer.wear

import android.content.Context
import android.media.MediaMetadataRetriever
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.wristplayer.protocol.PART_SUFFIX
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

data class Song(val file: File, val title: String, val artist: String) {
    /** Media ID is the file name; [PlaybackService] turns it back into the file. */
    fun toMediaItem(): MediaItem = MediaItem.Builder()
        .setMediaId(file.name)
        .setUri(android.net.Uri.fromFile(file))
        .setMediaMetadata(
            MediaMetadata.Builder().setTitle(title).setArtist(artist.ifEmpty { null })
                .setIsPlayable(true).setIsBrowsable(false).build()
        )
        .build()
}

/** The songs stored on this watch. Null until the first scan has finished. */
object Library {
    private val _songs = MutableStateFlow<List<Song>?>(null)
    val songs: StateFlow<List<Song>?> = _songs
    private val scan = Mutex()

    fun dir(context: Context) = File(context.filesDir, "music").apply { mkdirs() }

    suspend fun refresh(context: Context) = withContext(Dispatchers.IO) {
        scan.withLock {
            // Reading tags is slow on a watch, so remember them between runs.
            val tags = context.getSharedPreferences("tags", Context.MODE_PRIVATE)
            val files = dir(context).listFiles { f -> f.isFile && !f.name.endsWith(PART_SUFFIX) }.orEmpty()
            val keys = files.associateBy { "${it.name}|${it.length()}|${it.lastModified()}" }
            val edit = tags.edit()
            (tags.all.keys - keys.keys).forEach(edit::remove)
            _songs.value = keys.map { (key, file) ->
                val json = tags.getString(key, null) ?: readTags(file).also { edit.putString(key, it) }
                val tag = JSONObject(json)
                Song(file, tag.getString("title"), tag.getString("artist"))
            }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
            edit.apply()
        }
    }

    suspend fun delete(context: Context, song: Song) {
        withContext(Dispatchers.IO) { song.file.delete() }
        refresh(context)
    }

    private fun readTags(file: File): String {
        var title: String? = null
        var artist: String? = null
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.path)
            title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
            artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
        } catch (_: RuntimeException) {
            // No readable tags: fall back to the file name.
        } finally {
            retriever.release()
        }
        return JSONObject()
            .put("title", title?.takeIf { it.isNotBlank() } ?: file.nameWithoutExtension)
            .put("artist", artist.orEmpty())
            .toString()
    }
}
