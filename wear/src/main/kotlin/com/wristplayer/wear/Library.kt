package com.wristplayer.wear

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.wristplayer.protocol.PART_SUFFIX
import com.wristplayer.protocol.WatchLibrary
import com.wristplayer.protocol.WatchSong
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class Song(
    val file: File,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val art: File?,
    val albumArtist: String = "",
    val track: Int = 0,
    val disc: Int = 0
) {
    /** The file name: unique, and the same across restarts. */
    val id: String get() = file.name

    /** Tells albums apart: two artists' "Greatest Hits" are two albums. Empty without an album tag. */
    val albumKey: String get() = if (album.isEmpty()) "" else "${albumArtist.ifEmpty { artist }}\n$album"

    fun toMediaItem(): MediaItem = MediaItem.Builder()
        .setMediaId(id)
        .setUri(Uri.fromFile(file))
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title).setArtist(artist.ifEmpty { null }).setAlbumTitle(album.ifEmpty { null })
                .setArtworkUri(art?.let(Uri::fromFile))
                .setIsPlayable(true).setIsBrowsable(false).build()
        )
        .build()
}

/** The songs stored on this watch. */
object Library {
    private val _songs = MutableStateFlow<List<Song>?>(null)

    /** Null until the first scan has finished. */
    val songs: StateFlow<List<Song>?> = _songs
    private val scan = Mutex()

    /** For work that must finish even if the screen that asked for it is swiped away. */
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    fun dir(context: Context) = File(context.filesDir, "music").apply { mkdirs() }
    private fun artDir(context: Context) = File(context.filesDir, "art").apply { mkdirs() }

    /** The songs, scanning first if that hasn't happened yet. */
    suspend fun load(context: Context): List<Song> = songs.value ?: refresh(context)

    suspend fun refresh(context: Context): List<Song> = withContext(Dispatchers.IO) {
        scan.withLock {
            // Reading tags is slow on a watch, so remember them between runs.
            val tags = context.getSharedPreferences("tags", Context.MODE_PRIVATE)
            val files = dir(context).listFiles { f -> f.isFile && !f.name.endsWith(PART_SUFFIX) }.orEmpty()
            val byKey = files.associateBy { "v3|${it.name}|${it.length()}|${it.lastModified()}" }
            val edit = tags.edit()
            (tags.all.keys - byKey.keys).forEach(edit::remove)
            var newlyRead = 0
            val found = byKey.map { (key, file) ->
                val art = File(artDir(context), hash(key) + ".jpg")
                val json = tags.getString(key, null) ?: readTags(file, art).also {
                    edit.putString(key, it)
                    // Save as we go, so being killed partway doesn't mean starting over.
                    if (++newlyRead % 25 == 0) edit.apply()
                }
                val tag = JSONObject(json)
                Song(
                    file, tag.getString("title"), tag.getString("artist"), tag.getString("album"),
                    tag.getLong("duration"), art.takeIf { it.exists() },
                    tag.getString("albumArtist"), tag.getInt("track"), tag.getInt("disc")
                )
            }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
            edit.apply()
            val artInUse = found.mapNotNull { it.art }.toSet()
            artDir(context).listFiles()?.filter { it !in artInUse }?.forEach { it.delete() }
            _songs.value = found
            found
        }
    }

    fun deleteInBackground(context: Context, ids: Set<String>) {
        background.launch { delete(context, ids) }
    }

    suspend fun delete(context: Context, ids: Set<String>) {
        withContext(Dispatchers.IO) {
            dir(context).listFiles()?.filter { it.name in ids }?.forEach { it.delete() }
            Saved.update(context) { data ->
                data.copy(
                    favourites = data.favourites - ids,
                    playlists = data.playlists.map { it.copy(songs = it.songs - ids) }
                )
            }
        }
        refresh(context)
    }

    /** What the phone gets to see. */
    suspend fun describe(context: Context) = WatchLibrary(
        // Scans again: the phone asks right after sending a song, maybe before the receiver's own scan.
        songs = refresh(context).map {
            WatchSong(it.id, it.title, it.artist, it.album, it.durationMs, it.file.length())
        },
        playlists = Saved.data(context).value.playlists,
        freeBytes = dir(context).usableSpace,
        totalBytes = dir(context).totalSpace
    )

    private fun hash(text: String) =
        MessageDigest.getInstance("SHA-1").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun readTags(file: File, art: File): String {
        val json = JSONObject().put("title", file.nameWithoutExtension)
            .put("artist", "").put("album", "").put("duration", 0L)
            .put("albumArtist", "").put("track", 0).put("disc", 0)
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.path)
            fun tag(key: Int) = retriever.extractMetadata(key)?.trim().orEmpty()
            tag(MediaMetadataRetriever.METADATA_KEY_TITLE).takeIf { it.isNotEmpty() }?.let { json.put("title", it) }
            json.put("artist", tag(MediaMetadataRetriever.METADATA_KEY_ARTIST))
            json.put("album", tag(MediaMetadataRetriever.METADATA_KEY_ALBUM))
            json.put("duration", tag(MediaMetadataRetriever.METADATA_KEY_DURATION).toLongOrNull() ?: 0L)
            json.put("albumArtist", tag(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST))
            // These can look like "3/12".
            fun number(key: Int) = tag(key).substringBefore('/').trim().toIntOrNull() ?: 0
            json.put("track", number(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER))
            json.put("disc", number(MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER))
            retriever.embeddedPicture?.let { saveArt(it, art) }
        } catch (e: Exception) {
            // No readable tags or cover: what we have, or the file name, has to do.
            Log.w("WristPlayer", "Could not read ${file.name}", e)
            art.delete() // it may be half written
        } catch (e: OutOfMemoryError) {
            Log.w("WristPlayer", "Cover of ${file.name} is too big", e)
            art.delete()
        } finally {
            runCatching { retriever.release() }
        }
        return json.toString()
    }

    /** Covers can be huge; keep one no bigger than the watch's screen. */
    private fun saveArt(bytes: ByteArray, to: File) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val side = minOf(bounds.outWidth, bounds.outHeight)
        if (side <= 0) return
        var sample = 1
        while (side / (sample * 2) >= ART_SIZE) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return
        to.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        bitmap.recycle()
    }

    private const val ART_SIZE = 400
}
