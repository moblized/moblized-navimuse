package app.navimuse

import app.navimuse.mixes.SkipMemory
import app.navimuse.net.Album
import app.navimuse.net.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class SkipMemoryTest {
    private fun song(id: String) = Song(id, "Song $id", "Artist", "ar", "Album", "al", null, 200, 1, 1, 2020, "flac", 900, false)

    @Test
    fun moreSkipsMakeItLessLikely() {
        val normal = SkipMemory.factor(2)
        assertEquals(1.0, SkipMemory.keepChance(0, normal), 0.0)
        assertEquals(0.5, SkipMemory.keepChance(1, normal), 1e-9)
        assertEquals(0.25, SkipMemory.keepChance(2, normal), 1e-9)
        assertEquals(0.125, SkipMemory.keepChance(3, normal), 1e-9)
        assertTrue(SkipMemory.keepChance(2, SkipMemory.factor(3)) < SkipMemory.keepChance(2, SkipMemory.factor(1)))
        assertEquals(30, SkipMemory.lessPercent(1))
        assertEquals(50, SkipMemory.lessPercent(2))
        assertEquals(75, SkipMemory.lessPercent(3))
    }

    @Test
    fun onlyEarlySkipsCount() {
        assertTrue(SkipMemory.isSkip(10_000, 200_000))
        assertFalse("played past half", SkipMemory.isSkip(120_000, 200_000))
        assertTrue(SkipMemory.isSkip(200_000, 600_000))
        assertFalse("four minutes of a long song", SkipMemory.isSkip(250_000, 600_000))
        assertTrue("no length known", SkipMemory.isSkip(5_000, 0))
    }

    @Test
    fun skipsAreRememberedPerMixAndForgiven() {
        val account = "me@test-${System.nanoTime()}"
        val hardy = "dm:ar-hardy"
        SkipMemory.skipped(account, hardy, "s1")
        SkipMemory.skipped(account, hardy, "s1")
        assertEquals(2, SkipMemory.count(account, hardy, "s1"))
        assertEquals("another mix doesn't know", 0, SkipMemory.count(account, "dm:ar-other", "s1"))
        assertEquals("another account doesn't know", 0, SkipMemory.count("someone@else", hardy, "s1"))
        SkipMemory.played(account, hardy, "s1")
        assertEquals("letting it play takes one back", 1, SkipMemory.count(account, hardy, "s1"))
        SkipMemory.played(account, hardy, "s1")
        SkipMemory.played(account, hardy, "s1")
        assertEquals(0, SkipMemory.count(account, hardy, "s1"))
        SkipMemory.skipped(account, hardy, "s2")
        assertEquals(1, SkipMemory.skippedSongs(account))
        SkipMemory.forget(account)
        assertEquals(0, SkipMemory.count(account, hardy, "s2"))
    }

    @Test
    fun skippedSongsAreThinnedOut() {
        val songs = (1..1000).map { song("s$it") }
        val skips = { id: String -> if (id.removePrefix("s").toInt() % 2 == 0) 3 else 0 }
        val kept = SkipMemory.thin(songs, skips, SkipMemory.factor(2), Random(1))
        val neverSkipped = kept.count { skips(it.id) == 0 }
        val skipped = kept.count { skips(it.id) == 3 }
        assertEquals("songs never skipped all stay", 500, neverSkipped)
        // Skipped three times at "normal": about one in eight stays.
        assertTrue("$skipped", skipped in 35..95)
        assertEquals("order stays", kept.sortedBy { songs.indexOf(it) }, kept)
    }

    @Test
    fun aMixKnowsItsArtist() {
        val album = Album("al", "Gold", "HARDY", "ar-hardy", null, 10, 2000, 2023, null, false)
        assertEquals("dm:ar-hardy", SkipMemory.mixKey(album))
        assertTrue(SkipMemory.isMixKey(SkipMemory.mixKey(album)))
        assertFalse(SkipMemory.isMixKey("a|al"))
    }

    @Test
    fun aMixRarelyStartsWithASongYouKeepSkipping() {
        val songs = listOf(song("a"), song("b"))
        val skips = { id: String -> if (id == "a") 4 else 0 }
        val random = Random(3)
        val firsts = (1..1000).map { SkipMemory.pickFirst(songs, skips, SkipMemory.factor(2), random)!!.id }
        assertTrue(firsts.count { it == "a" } < 150)
    }
}
