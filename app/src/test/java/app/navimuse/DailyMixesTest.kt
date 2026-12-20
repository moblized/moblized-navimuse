package app.navimuse

import app.navimuse.mixes.DailyMixes
import app.navimuse.mixes.DailyMixes.Day
import app.navimuse.mixes.DailyMixes.MixArtist
import app.navimuse.mixes.DailyMixes.Saved
import app.navimuse.net.Album
import app.navimuse.net.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZoneId

class DailyMixesTest {
    private fun album(id: String, artist: String) = Album(id, "Album $id", artist, "ar-$artist", "c-$id", 10, 2400, 2009, "Metal", false)

    private fun song(id: String, duration: Int = 200, size: Long = 0, bitRate: Int = 900) =
        Song(id, "Song $id", "Artist", "ar-1", "Album", "al-1", null, duration, 1, 1, 2009, "flac", bitRate, false, size = size)

    @Test
    fun oneMixPerArtistMostPlayedFirst() {
        val frequent = listOf(album("a1", "Skillet"), album("a2", "Skillet"), album("a3", "Daft Punk"))
        val random = listOf(album("r1", "Adele"), album("a3", "Daft Punk"), album("r2", "Muse"), album("r3", "Skillet"))
        val picked = DailyMixes.pickAlbums(frequent, random).map { it.id }
        assertEquals(listOf("a1", "a3", "r1", "r2"), picked)
        // Never more than a day's worth.
        val many = (1..20).map { album("x$it", "Artist $it") }
        assertEquals(DailyMixes.COUNT, DailyMixes.pickAlbums(many, emptyList()).size)
    }

    @Test
    fun whatYouPickedAlwaysGetsSomeMixes() {
        val plays = (1..10).map { album("p$it", "Played $it") }
        val liked = listOf(album("l1", "Liked 1"), album("l2", "Liked 2"), album("l3", "Liked 3"))
        val picked = DailyMixes.pickAlbums(plays, emptyList(), liked).map { it.id }
        // Mix 1 is still your most played; the last ones are from what you picked.
        assertEquals(listOf("p1", "p2", "p3", "p4", "l1", "l2"), picked)
    }

    @Test
    fun aNewAccountsMixesComeFromWhatItPicked() {
        val liked = listOf(album("l1", "Liked 1"), album("l2", "Liked 2"), album("l1b", "Liked 1"))
        val random = (1..10).map { album("r$it", "Random $it") }
        val picked = DailyMixes.pickAlbums(emptyList(), random, liked).map { it.id }
        assertEquals(listOf("l1", "l2", "r1", "r2", "r3", "r4"), picked)
        // A picked artist you already play a lot isn't a second mix.
        val again = DailyMixes.pickAlbums(listOf(album("p1", "Liked 1")), emptyList(), liked).map { it.id }
        assertEquals(listOf("p1", "l2"), again)
    }

    @Test
    fun artistsAndGenresTakeTurns() {
        assertEquals(listOf(1, 10, 2, 20, 3), DailyMixes.takeTurns(listOf(1, 2, 3), listOf(10, 20)))
        assertEquals(listOf(10), DailyMixes.takeTurns(emptyList(), listOf(10)))
    }

    @Test
    fun cachingStartsEveryMixBeforeGoingDeeper() {
        val order = DailyMixes.cacheOrder(
            listOf(
                listOf(song("1a"), song("1b"), song("1c")),
                listOf(song("2a")),
                listOf(song("3a"), song("1b"), song("3c")),
            ),
        ).map { it.id }
        // Each song once, even when two mixes share it.
        assertEquals(listOf("1a", "2a", "3a", "1b", "1c", "3c"), order)
        assertEquals(emptyList<Song>(), DailyMixes.cacheOrder(emptyList()))
    }

    @Test
    fun aDaysMixesComeBackFromThePhone() {
        val day = Day(
            "2026-12-02",
            home = listOf(Saved(album("a1", "Skillet"), listOf(song("s1"), song("s2", size = 31_000_000)))),
            others = listOf(Saved(album("a9", "Muse"), listOf(song("s9")))),
        )
        assertEquals(day, DailyMixes.fromJson(DailyMixes.toJson(day)))
        assertNull(DailyMixes.fromJson("not json"))
        assertNull(DailyMixes.fromJson("""{"home":[]}"""))
    }

    @Test
    fun aMixMadeAgainReplacesTheOldOne() {
        val day = Day("2026-12-02", home = listOf(Saved(album("a1", "Skillet"), listOf(song("s1")))))
        // Made again from Home's album: Home shows the new one, in the same place.
        val again = DailyMixes.put(day, Saved(album("a1", "Skillet"), listOf(song("s5"), song("s6"))))
        assertEquals(listOf("s5", "s6"), again.home.single().songs.map { it.id })
        assertEquals(emptyList<Saved>(), again.others)
        // From another album's page: kept beside Home's, found by album.
        val page = DailyMixes.put(again, Saved(album("a7", "Muse"), listOf(song("s7"))))
        assertEquals(1, page.home.size)
        assertEquals("s7", page.find("a7")!!.songs.single().id)
        assertNull(page.find("nope"))
    }

    @Test
    fun theDayIsTheLocalDate() {
        // 2026-12-02 03:00 UTC is still Dec 1 in New York.
        val millis = 1_796_180_400_000L
        assertEquals("2026-12-01", DailyMixes.dateOf(millis, ZoneId.of("America/New_York")))
        assertEquals("2026-12-02", DailyMixes.dateOf(millis, ZoneId.of("UTC")))
    }

    @Test
    fun cacheRoomIsEstimatedFromTheQuality() {
        // 200 s at 320 kbps = 8 MB.
        assertEquals(8_000_000L, DailyMixes.estimateBytes(song("s"), 320))
        // The original file: its size, or its bit rate when the size isn't known.
        assertEquals(31_000_000L, DailyMixes.estimateBytes(song("s", size = 31_000_000), 0))
        assertEquals(200L * 900 * 125, DailyMixes.estimateBytes(song("s"), 0))
    }

    private fun mix(lead: String, vararg others: String, key: String = "dm:ar-$lead") = Saved(
        album(lead.lowercase(), lead),
        listOf(song("s-$lead")),
        key = key,
        artists = (listOf(lead) + others).map { MixArtist("ar-$it", "ar-$it", it) },
    )

    @Test
    fun todaysMixesCarryOnFromYesterdays() {
        val yesterday = listOf(
            mix("HARDY", "Morgan Wallen"),
            mix("Skillet", "Breaking Benjamin", "Three Days Grace"),
            mix("Muse"),
        )
        val today = listOf(
            // Same main artist: the same mix.
            mix("HARDY", "Luke Combs"),
            // Breaking Benjamin is played most now, but it's mostly yesterday's Skillet mix: it keeps its key.
            mix("Breaking Benjamin", "Skillet", "Three Days Grace"),
            // New today.
            mix("Adele"),
        )
        val carried = DailyMixes.carryOn(today, yesterday)
        assertEquals(listOf("dm:ar-HARDY", "dm:ar-Skillet", "dm:ar-Adele"), carried.map { it.first.key })
        assertEquals(listOf("HARDY", "Skillet", null), carried.map { it.second?.album?.artist })
        // Yesterday's mix from before mixes had keys still carries on.
        val old = listOf(Saved(album("h", "HARDY"), listOf(song("x"))))
        assertEquals("HARDY", DailyMixes.carryOn(listOf(mix("HARDY")), old).single().second?.album?.artist)
    }

    @Test
    fun twoMixesNeverShareAKey() {
        val yesterday = listOf(mix("Skillet", "Breaking Benjamin"))
        val today = listOf(mix("Breaking Benjamin", "Skillet"), mix("Skillet", key = "dm:ar-Skillet"))
        val keys = DailyMixes.carryOn(today, yesterday).map { it.first.key }
        assertEquals(2, keys.toSet().size)
    }

    @Test
    fun aGroupedMixComesBackFromThePhone() {
        val day = Day(
            "2026-12-20",
            home = listOf(mix("HARDY", "Morgan Wallen").copy(albums = listOf("al-1", "al-2"), label = "Country")),
        )
        assertEquals(day, DailyMixes.fromJson(DailyMixes.toJson(day)))
    }

    @Test
    fun aMixNamesItsArtists() {
        assertEquals("HARDY, Morgan Wallen, Luke Combs and more", DailyMixes.artistLine(mix("HARDY", "Morgan Wallen", "Luke Combs", "Riley Green")))
        assertEquals("HARDY and more", DailyMixes.artistLine(mix("HARDY")))
        // One made from an album's page: none.
        assertNull(DailyMixes.artistLine(Saved(album("a1", "Skillet"), listOf(song("s1")))))
    }

    @Test
    fun aHiddenSongLeavesTodaysMixAndUndoPutsItBack() {
        val hardy = mix("HARDY").copy(songs = listOf(song("a"), song("b"), song("c")))
        val skillet = mix("Skillet").copy(songs = listOf(song("b"), song("d")))
        val day = Day("2026-12-20", home = listOf(hardy, skillet))
        val (without, at) = DailyMixes.dropIn(day, "dm:ar-HARDY", "b")
        assertEquals(listOf("a", "c"), without.home[0].songs.map { it.id })
        // Only that mix: the Skillet mix still has it.
        assertEquals(listOf("b", "d"), without.home[1].songs.map { it.id })
        assertEquals(1, at)
        val back = DailyMixes.restoreIn(without, "dm:ar-HARDY", song("b"), at!!)
        assertEquals(day, back)
        // A mix is never left empty.
        val one = Day("2026-12-20", home = listOf(mix("Muse")))
        assertEquals(one to null, DailyMixes.dropIn(one, "dm:ar-Muse", "s-Muse"))
    }
}
