package com.wristplayer.protocol

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest

/** Capability the watch app advertises so the phone can find it. */
const val WATCH_CAPABILITY = "wrist_player_watch"

/** What the watch answers once it has dealt with a song. */
enum class Reply(val code: Int) {
    SAVED(1),
    NO_SPACE(2),
    INCOMPLETE(3),
    FAILED(4);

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

        /**
         * Makes a name safe to use as a file: no folders, not hidden, not too long.
         * Both sides run it, so running it twice must change nothing.
         */
        fun safeName(raw: String): String {
            var clean = raw.replace(Regex("[/\\\\\\p{Cntrl}]"), "_")
                .trimStart { it == '.' || it.isWhitespace() }.trimEnd()
            // The watch deletes files ending in PART_SUFFIX as cut-off transfers, so "a.part" becomes "a_part".
            val trimmed = clean.trimEnd { it == '.' || it.isWhitespace() }
            if (trimmed.endsWith(PART_SUFFIX, ignoreCase = true)) {
                val dot = trimmed.length - PART_SUFFIX.length
                clean = trimmed.replaceRange(dot, dot + 1, "_")
            }
            val ext = extensionOf(clean)
            var base = if (ext.isEmpty()) {
                clean.trimEnd { it == '.' || it.isWhitespace() }
            } else {
                clean.dropLast(ext.length + 1)
            }
            if (base.length > MAX_NAME) {
                // The hash keeps long names that start the same from landing on one file.
                val hash = MessageDigest.getInstance("SHA-1").digest(clean.toByteArray())
                    .take(4).joinToString("") { "%02x".format(it) }
                var cut = base.take(MAX_NAME - hash.length - 1)
                if (cut.last().isHighSurrogate()) cut = cut.dropLast(1)
                base = "$cut~$hash"
            }
            base = base.ifBlank { "song" }
            return if (ext.isEmpty()) base else "$base.$ext"
        }

        // File systems allow 255 bytes; 60 characters stays below that in any script.
        private const val MAX_NAME = 60
    }
}

/** "Mr. Brightside" has a dot but no extension, so only short plain endings count. */
private fun extensionOf(name: String): String =
    name.substringAfterLast('.', "").takeIf { it.matches(Regex("[A-Za-z0-9]{1,5}")) }.orEmpty()

/** "name.mp3", then "name (2).mp3" and so on. */
private fun numbered(name: String, n: Int): String {
    if (n == 1) return name
    val ext = extensionOf(name)
    return if (ext.isEmpty()) "$name ($n)" else "${name.dropLast(ext.length + 1)} ($n).$ext"
}

private fun isCopyOf(id: String, name: String): Boolean {
    if (id == name) return true
    val stem = id.removeSuffix(extensionOf(name).let { if (it.isEmpty()) "" else ".$it" })
    val n = stem.substringAfterLast(" (", "").removeSuffix(")").toIntOrNull() ?: return false
    return n > 1 && id == numbered(name, n)
}

/**
 * Whether the watch already holds this song, given the (file name, size) of what's there.
 * A different song with the same name is saved under a number, so those count too.
 */
fun isOnWatch(name: String, size: Long, existing: Iterable<Pair<String, Long>>): Boolean =
    existing.any { (id, length) -> length == size && isCopyOf(id, name) }

/** The file to save to: the same song's old slot, so a retry doesn't duplicate it, else a free name. */
private fun slotFor(name: String, size: Long, dir: File): String {
    val files = dir.listFiles().orEmpty().associate { it.name to it.length() }
    files.entries.firstOrNull { it.value == size && isCopyOf(it.key, name) }?.let { return it.key }
    return generateSequence(1) { it + 1 }.map { numbered(name, it) }.first { it !in files }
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
    header: SongHeader,
    input: InputStream,
    dir: File,
    freeBytes: Long,
    onProgress: (Long) -> Unit = {}
): Reply {
    if (freeBytes < header.size + SPARE_BYTES) {
        // Take the song anyway: replying early makes the phone's write fail before it hears why.
        val buffer = ByteArray(32 * 1024)
        while (input.read(buffer) >= 0) Unit
        return Reply.NO_SPACE
    }
    dir.mkdirs()
    val part = File.createTempFile("incoming", PART_SUFFIX, dir)
    try {
        var received = 0L
        part.outputStream().use { out ->
            sendSong(input, out) {
                received = it
                onProgress(it)
            }
        }
        if (received != header.size) return Reply.INCOMPLETE
        val target = File(dir, slotFor(header.name, header.size, dir))
        return if (part.renameTo(target)) Reply.SAVED else Reply.FAILED
    } finally {
        part.delete()
    }
}

const val PART_SUFFIX = ".part"

/** Always leave the watch some room to breathe. */
const val SPARE_BYTES = 100L * 1024 * 1024
