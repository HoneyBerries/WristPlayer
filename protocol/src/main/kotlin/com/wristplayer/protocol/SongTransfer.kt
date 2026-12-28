package com.wristplayer.protocol

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.URLDecoder
import java.net.URLEncoder

/** Capability the watch app advertises so the phone can find it. */
const val WATCH_CAPABILITY = "wrist_player_watch"

/** What the watch answers once it has dealt with a song. */
enum class Reply(val code: Int) {
    SAVED(1), NO_SPACE(2), INCOMPLETE(3), FAILED(4);

    companion object {
        fun of(code: Int) = entries.firstOrNull { it.code == code } ?: FAILED
    }
}

/** Describes one song; travels as the path of the channel its bytes are sent on. */
data class SongHeader(val name: String, val size: Long) {
    fun toPath() = "$PREFIX$size/${URLEncoder.encode(name, "UTF-8")}"

    companion object {
        private const val PREFIX = "/song/"

        fun parse(path: String): SongHeader? {
            if (!path.startsWith(PREFIX)) return null
            val parts = path.removePrefix(PREFIX).split("/")
            val size = parts[0].toLongOrNull() ?: return null
            if (parts.size != 2 || size <= 0) return null
            return SongHeader(safeName(URLDecoder.decode(parts[1], "UTF-8")), size)
        }

        /** Makes a name safe to use as a file: no folders, not hidden, not too long. */
        fun safeName(raw: String): String {
            val clean = raw.replace(Regex("[/\\\\\\p{Cntrl}]"), "_").trim().trimStart('.')
            val ext = clean.substringAfterLast('.', "").take(8)
            val base = if (ext.isEmpty()) clean.trimEnd('.') else clean.substringBeforeLast('.')
            // File systems allow 255 bytes; 60 characters stays below that in any script.
            val short = base.take(60).ifBlank { "song" }
            return if (ext.isEmpty()) short else "$short.$ext"
        }
    }
}

/** Copies the song, reporting the bytes sent so far. */
fun sendSong(song: InputStream, out: OutputStream, onProgress: (Long) -> Unit) {
    val buffer = ByteArray(32 * 1024)
    var sent = 0L
    while (true) {
        val n = song.read(buffer)
        if (n < 0) break
        out.write(buffer, 0, n)
        sent += n
        onProgress(sent)
    }
    out.flush()
}

/**
 * Watch side: saves the song into [dir]. It only appears under its real name once every
 * byte has arrived, so a dropped connection never leaves a half song in the library.
 */
fun receiveSong(
    header: SongHeader, input: InputStream, dir: File, freeBytes: Long, onProgress: (Long) -> Unit = {},
): Reply {
    if (freeBytes < header.size + SPARE_BYTES) return Reply.NO_SPACE
    dir.mkdirs()
    val part = File.createTempFile("incoming", PART_SUFFIX, dir)
    try {
        var received = 0L
        part.outputStream().use { out -> sendSong(input, out) { received = it; onProgress(it) } }
        if (received != header.size) return Reply.INCOMPLETE
        return if (part.renameTo(File(dir, header.name))) Reply.SAVED else Reply.FAILED
    } finally {
        part.delete()
    }
}

const val PART_SUFFIX = ".part"

/** Always leave the watch some room to breathe. */
private const val SPARE_BYTES = 100L * 1024 * 1024
