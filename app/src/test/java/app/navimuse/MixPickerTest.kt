package app.navimuse

import app.navimuse.mixes.MixPicker
import app.navimuse.net.Song
import app.navimuse.net.SonicMatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MixPickerTest {
    private val day = 86_400_000L
    private val now = 1000 * day

    private fun song(id: String, artist: String = "Artist $id", title: String = "Song $id", plays: Int = 0, starred: Boolean = false, played: Long = 0) =
        Song(id, title, artist, "ar-$artist", "Album", "al", null, 200, 1, 1, 2020, "flac", 900, starred, playCount = plays, lastPlayed = played)

    private fun match(song: Song, similarity: Double) = SonicMatch(song, similarity)

    private fun pick(near: List<List<SonicMatch>>, size: Int, weight: (Song) -> Double = { 1.0 }) =
        MixPicker.pick(near, size, now, weight).map { it.id }

    @Test
    fun closeToSeveralBeatsCloseToOne() {
        val both = song("both")
        val one = song("one")
        assertEquals(
            listOf("both", "one"),
            pick(listOf(listOf(match(one, 0.9), match(both, 0.8)), listOf(match(both, 0.7))), 2),
        )
    }

    @Test
    fun yourTasteAndRestCount() {
        // Just as close: the favourite first, then the one you play, then the one you don't.
        val near = listOf(listOf(match(song("new"), 0.8), match(song("played", plays = 5), 0.8), match(song("fav", starred = true), 0.8)))
        assertEquals(listOf("fav", "played", "new"), pick(near, 3))
        // Heard today comes after heard a month ago.
        val rest = listOf(listOf(match(song("today", plays = 5, played = now), 0.8), match(song("month", plays = 5, played = now - 30 * day), 0.8)))
        assertEquals(listOf("month", "today"), pick(rest, 2))
        assertEquals(0.5, MixPicker.rested(song("half", played = now - 15 * day), now), 1e-9)
        assertEquals(1.0, MixPicker.rested(song("never"), now), 0.0)
        assertEquals(0.5, MixPicker.liking(song("five", plays = 5)), 1e-9)
        // The three parts make a whole.
        assertEquals(1.0, MixPicker.score(song("best", starred = true), 1.0, now), 1e-9)
    }

    @Test
    fun eachStartingSongGetsItsShare() {
        // Three country songs to start from and one rock song: a quarter of the mix is rock, though
        // every country match is closer.
        fun around(kind: String, similarity: Double) = (1..20).map { match(song("$kind$it"), similarity - it * 0.001) }
        val picked = pick(listOf(around("country-a", 0.95), around("country-b", 0.95), around("country-c", 0.95), around("rock", 0.6)), 20)
        assertEquals(20, picked.size)
        assertEquals(5, picked.count { it.startsWith("rock") })
    }

    @Test
    fun anArtistNeverTakesOver() {
        val hardy = (1..20).map { match(song("h$it", artist = "HARDY"), 0.99 - it * 0.001) }
        val others = (1..20).map { match(song("o$it"), 0.6 - it * 0.001) }
        val picked = pick(listOf(hardy + others), 20)
        val at = picked.indices.filter { picked[it].startsWith("h") }
        assertEquals(MixPicker.PER_ARTIST, at.size)
        at.zipWithNext().forEach { (a, b) -> assertTrue("$at", b - a > MixPicker.APART) }
    }

    @Test
    fun withoutEnoughOthersTheRulesLoosen() {
        val hardy = (1..10).map { match(song("h$it", artist = "HARDY"), 0.9) }
        assertEquals(10, pick(listOf(hardy), 10).size)
        assertEquals(emptyList<String>(), pick(listOf(emptyList()), 10))
        assertEquals(emptyList<String>(), pick(emptyList(), 10))
    }

    @Test
    fun aSongIsInItOnceAndLeftOutOnesNever() {
        val single = song("single", artist = "HARDY", title = "Country Country")
        val album = song("album", artist = "HARDY", title = "Country Country (feat. Someone)")
        val near = listOf(listOf(match(album, 0.9), match(single, 0.8), match(song("hidden"), 0.95), match(song("ok"), 0.5)))
        assertEquals(listOf("album", "ok"), pick(near, 10) { if (it.id == "hidden") 0.0 else 1.0 })
    }

    @Test
    fun titlesInOtherScriptsArentMistakenForEachOther() {
        val near = listOf(listOf(match(song("a", artist = "Ado", title = "うっせぇわ"), 0.9), match(song("b", artist = "Ado", title = "踊"), 0.8)))
        assertEquals(listOf("a", "b"), pick(near, 10))
    }

    @Test
    fun aSkippedSongComesLater() {
        val near = listOf(listOf(match(song("skipped"), 0.9), match(song("fine"), 0.7)))
        assertEquals(listOf("fine", "skipped"), pick(near, 2) { if (it.id == "skipped") 0.5 else 1.0 })
    }
}
