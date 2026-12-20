package app.navimuse

import app.navimuse.mixes.MixBlend
import app.navimuse.net.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class MixBlendTest {
    private fun song(id: String, plays: Int = 0, starred: Boolean = false) =
        Song(id, "Song $id", "HARDY", "ar-h", "Album", "al-1", null, 200, 1, 1, 2024, "flac", 900, starred, playCount = plays)

    private fun ids(songs: List<Song>) = songs.map { it.id }

    @Test
    fun theSettingSaysHowManyYouKnow() {
        assertEquals(30 to 20, MixBlend.counts(50, 60))
        assertEquals(0 to 50, MixBlend.counts(50, 0))
        assertEquals(50 to 0, MixBlend.counts(50, 100))
        // Half changing each day keeps half; all changing keeps none.
        assertEquals(25, MixBlend.keepCount(50, 50))
        assertEquals(38, MixBlend.keepCount(50, 25))
        assertEquals(0, MixBlend.keepCount(50, 100))
    }

    @Test
    fun songsYouKnowAreOnesYouPlayAndYourFavourites() {
        val album = listOf(song("a", plays = 12), song("b"), song("c", starred = true), song("d", plays = 1))
        val favourites = listOf(song("f"), song("a", plays = 12))
        assertEquals(listOf("a", "c", "d", "f"), ids(MixBlend.known(album, favourites)))
        // A server that doesn't count plays: the albums you play most are what you know.
        val uncounted = listOf(song("x"), song("y"))
        assertEquals(listOf("x", "y"), ids(MixBlend.known(uncounted, emptyList())))
    }

    @Test
    fun songsYouPlayMoreComeUpMore() {
        val often = song("often", plays = 50)
        val rarely = song("rarely", plays = 1)
        val random = Random(7)
        var oftenFirst = 0
        repeat(1000) {
            if (MixBlend.sample(listOf(rarely, often), 1, { MixBlend.weight(it, false) }, random).single() == often) oftenFirst++
        }
        // 51 to 2: about 96% of the time.
        assertTrue("$oftenFirst", oftenFirst in 920..990)
        // Favourites count three times.
        assertEquals(3.0, MixBlend.weight(song("f"), favourite = true), 0.0)
        assertEquals(9.0, MixBlend.weight(song("s", plays = 2, starred = true), favourite = false), 0.0)
    }

    @Test
    fun aSampleIsNeverMoreThanThereIsOrWhatCantBePicked() {
        val songs = listOf(song("a"), song("b"), song("never"))
        val picked = MixBlend.sample(songs, 10, { if (it.id == "never") 0.0 else 1.0 }, Random(1))
        assertEquals(setOf("a", "b"), ids(picked).toSet())
        assertEquals(emptyList<Song>(), MixBlend.sample(songs, 0, { 1.0 }))
        assertEquals(emptyList<Song>(), MixBlend.sample(songs, -3, { 1.0 }))
    }

    @Test
    fun newSongsAreSpreadBetweenOnesYouKnow() {
        val known = listOf(song("k1"), song("k2"), song("k3"))
        val fresh = listOf(song("n1"), song("n2"), song("n3"))
        assertEquals(listOf("k1", "n1", "k2", "n2", "k3", "n3"), ids(MixBlend.blend(known, fresh)))
        // Two thirds you know: known, new, known, known, new, known.
        val more = (1..4).map { song("k$it") }
        assertEquals(listOf("k1", "n1", "k2", "k3", "n2", "k4"), ids(MixBlend.blend(more, fresh.take(2))))
        // All of one kind.
        assertEquals(listOf("n1", "n2", "n3"), ids(MixBlend.blend(emptyList(), fresh)))
        assertEquals(listOf("k1", "k2", "k3"), ids(MixBlend.blend(known, emptyList())))
    }

    @Test
    fun partOfYesterdayStays() {
        val yesterday = (1..10).map { song("y$it") }
        val kept = MixBlend.keep(yesterday, 5, Random(3))
        assertEquals(5, kept.size)
        assertTrue(kept.all { it in yesterday })
        assertEquals(emptyList<Song>(), MixBlend.keep(yesterday, 0))
    }
}
