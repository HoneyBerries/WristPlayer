package com.wristplayer.protocol

import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class WatchLibraryTest {
    @Test fun survivesTheTrip() {
        val library = WatchLibrary(
            listOf(WatchSong("夜.mp3", "夜 \"quoted\"", "", "Álbum", 123_456, 5_000_000_000)),
            listOf(Playlist("p1", "Gym / Läufe", listOf("夜.mp3")), Playlist("p2", "Empty", emptyList())),
            10,
            20
        )
        assertEquals(library, WatchLibrary.decode(library.encode()))
    }

    @Test fun aBigLibraryFitsInOneMessage() {
        val random = Random(1)
        fun words(n: Int) =
            List(n) { List(random.nextInt(3, 9)) { 'a' + random.nextInt(26) }.joinToString("") }.joinToString(" ")
        val songs = List(1000) {
            val title = words(3)
            WatchSong(
                "$title.mp3",
                title,
                "Artist ${it / 12}",
                "Album ${it / 12}",
                random.nextLong(400_000),
                random.nextLong(9_000_000)
            )
        }
        val size = WatchLibrary(songs, emptyList(), 0, 0).encode().size
        assertTrue("$size bytes", size < 100_000)
    }
}
