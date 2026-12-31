package com.wristplayer.protocol

import java.io.*
import kotlin.concurrent.thread
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SongTransferTest {
    @get:Rule val tmp = TemporaryFolder()
    private val lots = Long.MAX_VALUE

    @Test fun headerSurvivesAwkwardNames() {
        for (name in listOf("a b+c%2F.mp3", "Beyoncé – Déjà Vu #1?.m4a", "夜に駆ける.flac", "noextension")) {
            assertEquals(SongHeader(name, 42), SongHeader.parse(SongHeader(name, 42).toPath()))
        }
    }

    @Test fun rejectsForeignPaths() {
        for (p in listOf("/other/1/a", "/song/x/a", "/song/0/a", "/song/5", "/song/5/a/b")) {
            assertNull(p, SongHeader.parse(p))
        }
    }

    @Test fun namesCannotEscapeTheMusicFolder() {
        val dir = tmp.root.canonicalFile
        for (n in listOf(
            "../../etc/x.mp3",
            "..",
            "/abs.mp3",
            ".hidden",
            "a\u0000b.mp3",
            "",
            "é".repeat(500) + ".mp3"
        )) {
            val safe = SongHeader.safeName(n)
            assertEquals(dir, File(dir, safe).canonicalFile.parentFile)
            assertTrue(safe, safe.isNotBlank() && !safe.startsWith(".") && safe.toByteArray().size < 255)
        }
    }

    @Test fun songArrivesIntact() {
        val song = ByteArray(3_000_001) { (it * 31).toByte() }
        val out = PipedOutputStream()
        val input = PipedInputStream(out)
        var last = 0L
        val sender = thread { out.use { o -> sendSong(song.inputStream(), o) { last = it } } }
        assertEquals(Reply.SAVED, receiveSong(SongHeader("a.mp3", song.size.toLong()), input, tmp.root, lots))
        sender.join()
        assertEquals(song.size.toLong(), last)
        assertArrayEquals(song, File(tmp.root, "a.mp3").readBytes())
        assertEquals(listOf("a.mp3"), tmp.root.list()!!.toList())
    }

    @Test fun cutOffSongLeavesNothingBehind() {
        assertEquals(
            Reply.INCOMPLETE,
            receiveSong(SongHeader("a.mp3", 100), ByteArray(60).inputStream(), tmp.root, lots)
        )
        assertEquals(0, tmp.root.list()!!.size)
    }

    @Test fun droppedConnectionKeepsTheOldCopy() {
        File(tmp.root, "a.mp3").writeText("old")
        val broken = object : InputStream() {
            override fun read(): Int = throw IOException("gone")
        }
        assertThrows(IOException::class.java) { receiveSong(SongHeader("a.mp3", 100), broken, tmp.root, lots) }
        assertEquals("old", File(tmp.root, "a.mp3").readText())
        assertEquals(1, tmp.root.list()!!.size)
    }

    @Test fun refusesWhenFull() = assertEquals(
        Reply.NO_SPACE,
        receiveSong(SongHeader("a.mp3", 100), ByteArray(100).inputStream(), tmp.root, 1000)
    )

    private fun receive(name: String, text: String) = assertEquals(
        Reply.SAVED,
        receiveSong(SongHeader(name, text.length.toLong()), text.byteInputStream(), tmp.root, lots)
    )

    private fun files() = tmp.root.listFiles()!!.associate { it.name to it.readText() }

    @Test fun differentSongWithTheSameNameIsKeptToo() {
        receive("a.mp3", "one")
        receive("a.mp3", "second")
        receive("a.mp3", "the third")
        assertEquals(mapOf("a.mp3" to "one", "a (2).mp3" to "second", "a (3).mp3" to "the third"), files())
    }

    @Test fun sendingAgainReusesTheSameSlot() {
        receive("a.mp3", "one")
        receive("a.mp3", "second")
        receive("a.mp3", "second")
        receive("a.mp3", "one")
        assertEquals(mapOf("a.mp3" to "one", "a (2).mp3" to "second"), files())
        File(tmp.root, "a.mp3").delete()
        receive("a.mp3", "second")
        assertEquals(mapOf("a (2).mp3" to "second"), files())
    }

    @Test fun numbersNamesWithoutAnExtension() {
        receive("Mr. Brightside", "one")
        receive("Mr. Brightside", "second")
        assertEquals(setOf("Mr. Brightside", "Mr. Brightside (2)"), files().keys)
    }

    @Test fun knowsWhatIsAlreadyOnTheWatch() {
        val there = listOf("a.mp3" to 3L, "a (2).mp3" to 6L, "b (x).mp3" to 9L)
        assertTrue(isOnWatch("a.mp3", 3, there))
        assertTrue(isOnWatch("a.mp3", 6, there))
        assertFalse(isOnWatch("a.mp3", 9, there))
        assertFalse(isOnWatch("b.mp3", 9, there))
        assertFalse(isOnWatch("a.m4a", 3, there))
        assertTrue(isOnWatch("a (2).mp3", 6, there))
    }

    @Test fun longNamesStayApart() {
        val start = "x".repeat(80)
        val one = SongHeader.safeName("$start one.mp3")
        assertNotEquals(one, SongHeader.safeName("$start two.mp3"))
        assertEquals(one, SongHeader.safeName("$start one.mp3"))
        assertTrue(one, one.endsWith(".mp3") && one.length <= 64)
    }

    @Test fun makingANameSafeTwiceChangesNothing() {
        val names = listOf(
            ". . a", "a . .", "a .mp3", "x..mp3", " .mp3", "Mr. Brightside", "Mr. " + "y".repeat(90),
            "z".repeat(59) + ". tail", "a".repeat(50) + "\uD83C\uDFB5".repeat(30) + ".flac", "é".repeat(500)
        )
        for (name in names) {
            val once = SongHeader.safeName(name)
            assertEquals(name, once, SongHeader.safeName(once))
        }
    }

    @Test fun onlyShortPlainEndingsAreExtensions() {
        val long = "Mr. Brightside " + "and more ".repeat(10)
        assertFalse(SongHeader.safeName(long).contains(". Brightside~"))
        assertTrue(SongHeader.safeName(long).startsWith("Mr. Brightside"))
        assertEquals("Mr. Brightside", SongHeader.safeName("Mr. Brightside"))
    }

    @Test fun namesNeverLookLikePartFiles() {
        val names = listOf(
            "a.part",
            "a.PART",
            "a.Part . .",
            ".part.part",
            "x".repeat(60) + ".part",
            "y".repeat(200) + ".part"
        )
        for (name in names) {
            val safe = SongHeader.safeName(name)
            assertFalse(safe, safe.endsWith(PART_SUFFIX, ignoreCase = true))
            assertEquals(name, safe, SongHeader.safeName(safe))
            assertEquals(name, safe, SongHeader.parse(SongHeader(name, 1).toPath())!!.name)
        }
        assertEquals("a_part", SongHeader.safeName("a.part"))
        assertEquals("a.part.mp3", SongHeader.safeName("a.part.mp3"))
    }

    @Test fun aFullWatchStillTakesTheWholeSong() {
        val input = ByteArray(200_000).inputStream()
        assertEquals(Reply.NO_SPACE, receiveSong(SongHeader("a.mp3", 200_000), input, tmp.root, 1000))
        assertEquals(0, input.available())
        assertEquals(0, tmp.root.list()!!.size)
    }
}
