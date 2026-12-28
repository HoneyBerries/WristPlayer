package com.wristplayer.protocol

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.*
import kotlin.concurrent.thread

class SongTransferTest {
    @get:Rule val tmp = TemporaryFolder()
    private val lots = Long.MAX_VALUE

    @Test fun headerSurvivesAwkwardNames() {
        for (name in listOf("a b+c%2F.mp3", "Beyoncé – Déjà Vu #1?.m4a", "夜に駆ける.flac", "noextension"))
            assertEquals(SongHeader(name, 42), SongHeader.parse(SongHeader(name, 42).toPath()))
    }

    @Test fun rejectsForeignPaths() {
        for (p in listOf("/other/1/a", "/song/x/a", "/song/0/a", "/song/5", "/song/5/a/b"))
            assertNull(p, SongHeader.parse(p))
    }

    @Test fun namesCannotEscapeTheMusicFolder() {
        val dir = tmp.root.canonicalFile
        for (n in listOf("../../etc/x.mp3", "..", "/abs.mp3", ".hidden", "a\u0000b.mp3", "", "é".repeat(500) + ".mp3")) {
            val safe = SongHeader.safeName(n)
            assertEquals(dir, File(dir, safe).canonicalFile.parentFile)
            assertTrue(safe, safe.isNotBlank() && !safe.startsWith(".") && safe.toByteArray().size < 255)
        }
    }

    @Test fun songArrivesIntact() {
        val song = ByteArray(3_000_001) { (it * 31).toByte() }
        val out = PipedOutputStream(); val input = PipedInputStream(out)
        var last = 0L
        val sender = thread { out.use { o -> sendSong(song.inputStream(), o) { last = it } } }
        assertEquals(Reply.SAVED, receiveSong(SongHeader("a.mp3", song.size.toLong()), input, tmp.root, lots))
        sender.join()
        assertEquals(song.size.toLong(), last)
        assertArrayEquals(song, File(tmp.root, "a.mp3").readBytes())
        assertEquals(listOf("a.mp3"), tmp.root.list()!!.toList())
    }

    @Test fun cutOffSongLeavesNothingBehind() {
        assertEquals(Reply.INCOMPLETE, receiveSong(SongHeader("a.mp3", 100), ByteArray(60).inputStream(), tmp.root, lots))
        assertEquals(0, tmp.root.list()!!.size)
    }

    @Test fun droppedConnectionKeepsTheOldCopy() {
        File(tmp.root, "a.mp3").writeText("old")
        val broken = object : InputStream() { override fun read(): Int = throw IOException("gone") }
        assertThrows(IOException::class.java) { receiveSong(SongHeader("a.mp3", 100), broken, tmp.root, lots) }
        assertEquals("old", File(tmp.root, "a.mp3").readText())
        assertEquals(1, tmp.root.list()!!.size)
    }

    @Test fun refusesWhenFull() =
        assertEquals(Reply.NO_SPACE, receiveSong(SongHeader("a.mp3", 100), ByteArray(100).inputStream(), tmp.root, 1000))
}
