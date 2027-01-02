package app.navimuse

import app.navimuse.data.SongLists
import app.navimuse.data.SongMatch
import app.navimuse.data.WantedSong
import app.navimuse.net.Song
import app.navimuse.net.TidalLinks
import app.navimuse.net.TidalParse
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportTest {
    private fun song(title: String, artist: String, seconds: Int = 200, id: String = title) =
        Song(id, title, artist, "ar", "Album", "al", null, seconds, 1, 1, 2021, "flac", 900, false)

    @Test
    fun tidalLinks() {
        val id = "4261748a-4287-4758-aaab-6d5be3e99e52"
        assertEquals(id, TidalLinks.playlistId("https://tidal.com/browse/playlist/$id"))
        assertEquals(id, TidalLinks.playlistId("Listen to this https://listen.tidal.com/playlist/$id?u"))
        assertEquals(id, TidalLinks.playlistId("https://tidal.com/playlist/${id.uppercase()}"))
        assertEquals(id, TidalLinks.playlistId("  $id "))
        assertNull(TidalLinks.playlistId("https://tidal.com/browse/album/12345"))
        assertNull(TidalLinks.playlistId("Skillet - Rise Up"))
    }

    @Test
    fun tidalPlaylistPages() {
        // A page of /playlists/{id}/relationships/items?include=items (JSON:API).
        val page = JSONObject(
            """
            {"data":[{"id":"75413016","type":"tracks","meta":{"itemId":"a"}},{"id":"9","type":"videos"},{"id":"110","type":"tracks"}],
             "included":[{"id":"75413016","type":"tracks","attributes":{"title":"Rise Up","version":null,"isrc":"USAT21300001","duration":"PT3M58S"}},
                         {"id":"110","type":"tracks","attributes":{"title":"Your Disease","version":"2021 Version","duration":"PT4M"}}],
             "links":{"self":"/playlists/x/relationships/items","next":"/playlists/x/relationships/items?countryCode=US&page[cursor]=abc"}}
            """.trimIndent(),
        )
        val items = TidalParse.items(page)
        assertEquals(listOf("75413016", "110"), items.ids)
        assertEquals("Rise Up", items.tracks.first { it.id == "75413016" }.title)
        assertEquals(238, items.tracks.first { it.id == "75413016" }.durationSec)
        assertEquals("2021 Version", items.tracks.first { it.id == "110" }.version)
        assertEquals("/playlists/x/relationships/items?countryCode=US&page[cursor]=abc", TidalParse.nextLink(page))
        assertNull(TidalParse.nextLink(JSONObject("""{"data":[],"links":{"self":"/x"}}""")))
    }

    @Test
    fun tidalTracksWithArtists() {
        val doc = JSONObject(
            """
            {"data":[{"id":"1","type":"tracks","attributes":{"title":"Hero","duration":"PT3M6S"},
                      "relationships":{"artists":{"data":[{"id":"7","type":"artists"}]}}},
                     {"id":"2","type":"tracks","attributes":{"title":"Domination","duration":"PT2M56S"},
                      "relationships":{"artists":{"data":[{"id":"8","type":"artists"},{"id":"9","type":"artists"}]}}}],
             "included":[{"id":"7","type":"artists","attributes":{"name":"Skillet"}},
                         {"id":"8","type":"artists","attributes":{"name":"Saliva"}},
                         {"id":"9","type":"artists","attributes":{"name":"Guest"}}]}
            """.trimIndent(),
        )
        val tracks = TidalParse.tracks(doc)
        assertEquals(listOf("Skillet"), tracks.first { it.id == "1" }.artists)
        assertEquals(listOf("Saliva", "Guest"), tracks.first { it.id == "2" }.artists)
        assertEquals("My mix", TidalParse.playlistName(JSONObject("""{"data":{"id":"x","type":"playlists","attributes":{"name":"My mix"}}}""")))
    }

    @Test
    fun isoDurations() {
        assertEquals(205, TidalParse.isoSeconds("PT3M25S"))
        assertEquals(3723, TidalParse.isoSeconds("PT1H2M3S"))
        assertEquals(240, TidalParse.isoSeconds("PT4M"))
        assertEquals(59, TidalParse.isoSeconds("PT59.5S"))
        assertEquals(0, TidalParse.isoSeconds("three minutes"))
    }

    @Test
    fun pastedLists() {
        val list = SongLists.parse(
            """
            Skillet - Rise Up
            1. Saliva – Your Disease (2021 Version)
            Time of Dying by Three Days Grace
            # a note
            Lucy
            """.trimIndent(),
        )
        assertEquals(
            listOf(
                WantedSong("Rise Up", listOf("Skillet")),
                WantedSong("Your Disease (2021 Version)", listOf("Saliva")),
                WantedSong("Time of Dying", listOf("Three Days Grace")),
                WantedSong("Lucy"),
            ),
            list,
        )
    }

    @Test
    fun csvExports() {
        // The way transfer services export a TIDAL playlist.
        val csv = "Track name,Artist name,Album,Playlist name,Type,ISRC\n" +
            "\"Hero\",\"Skillet\",\"Awake\",\"Rock\",\"Playlist\",\"USAT20900001\"\n" +
            "\"Villain I'm Not\",\"Three Days Grace\",\"Outsider\",\"Rock\",\"Playlist\",\"\"\n" +
            "\"Say \"\"Hi\"\"\",\"A, B\",\"X\",\"Rock\",\"Playlist\",\"\"\n"
        val list = SongLists.parse(csv)
        assertEquals(3, list.size)
        assertEquals(WantedSong("Hero", listOf("Skillet")), list[0])
        assertEquals("Villain I'm Not", list[1].title)
        assertEquals("Say \"Hi\"", list[2].title)
        assertEquals(listOf("A, B", "A", "B"), list[2].artists)
        val semi = SongLists.parse("Title;Artist;Duration\nHero;Skillet;3:06\n")
        assertEquals(WantedSong("Hero", listOf("Skillet"), 186), semi.single())
    }

    @Test
    fun matching() {
        val library = listOf(
            song("Your Disease (2021 Version)", "Saliva", 240, "a"),
            song("Your Disease", "Saliva", 220, "b"),
            song("Hero", "Skillet", 186, "c"),
            song("Hero", "Superchick", 200, "d"),
        )
        // The exact title wins over the "(2021 Version)" one only on length; both are Saliva.
        assertEquals("a", SongMatch.best(WantedSong("Your Disease", listOf("Saliva"), 240), library)?.id)
        // The artist decides between two songs called Hero.
        assertEquals("c", SongMatch.best(WantedSong("Hero", listOf("Skillet")), library)?.id)
        assertEquals("d", SongMatch.best(WantedSong("Hero", listOf("Superchick")), library)?.id)
        // A different artist and no matching length: not this song.
        assertNull(SongMatch.best(WantedSong("Hero", listOf("Nickelback")), library))
        // Remaster tags and "feat." don't get in the way.
        assertEquals("c", SongMatch.best(WantedSong("Hero - Remastered 2011", listOf("Skillet")), library)?.id)
        assertTrue(SongMatch.score(WantedSong("Hero (feat. Someone)", listOf("Skillet")), library[2]) > 0)
        assertEquals("your disease saliva", SongMatch.query(WantedSong("Your Disease (2021 Version)", listOf("Saliva"))))
    }

    /** From a real import: a metal playlist's songs "found" as old songs that only share the title. */
    @Test
    fun sameTitleByAnotherArtistIsNotTheSong() {
        val library = listOf(song("Down The Road", "Steve Earle", 159, "earle"), song("Mourning", "Tantric", 260, "tantric"))
        // Even when the lengths happen to agree.
        assertNull(SongMatch.best(WantedSong("Down The Road", listOf("Some Metal Band"), 161, tidalId = "1"), library))
        assertNull(SongMatch.best(WantedSong("Mourning", listOf("Another Band", "Guest"), 260, tidalId = "2"), library))
        // Nor when one name only sits inside a word of the other.
        assertNull(SongMatch.best(WantedSong("Mourning", listOf("Ant"), 200, tidalId = "3"), library))
        // TIDAL did not say who it's by: the title alone isn't enough, title and length are.
        assertNull(SongMatch.best(WantedSong("Mourning", durationSec = 200, tidalId = "4"), library))
        assertNull(SongMatch.best(WantedSong("Mourning", tidalId = "4"), library))
        assertEquals("tantric", SongMatch.best(WantedSong("Mourning", durationSec = 259, tidalId = "4"), library)?.id)
        // A pasted title with nothing else still finds it.
        assertEquals("tantric", SongMatch.best(WantedSong("Mourning"), library)?.id)
    }

    @Test
    fun artistsWrittenDifferentlyAreTheSame() {
        fun fits(wanted: List<String>, artist: String, length: Int = 0) =
            SongMatch.best(WantedSong("Song", wanted, length), listOf(song("Song", artist, 200, "x"))) != null
        assertTrue(fits(listOf("AC/DC"), "ACDC"))
        assertTrue(fits(listOf("P!nk"), "Pink"))
        assertTrue(fits(listOf("Ke\$ha"), "Kesha"))
        assertTrue(fits(listOf("Beatles"), "The Beatles"))
        assertTrue(fits(listOf("Corey Taylor"), "Falling In Reverse • Corey Taylor"))
        assertTrue(fits(listOf("AC/DC"), "ACDC • Someone"))
        assertTrue(fits(listOf("Motörhead"), "Motorhead"))
        // Names that can't be compared (another alphabet, no artist tag): the length decides.
        assertTrue(fits(listOf("Кино"), "Kino", 200))
        assertFalse(fits(listOf("Кино"), "Kino", 150))
        assertTrue(fits(listOf("Skillet"), "Unknown artist", 200))
        assertFalse(fits(listOf("Skillet"), "Unknown artist", 150))
        assertFalse(fits(listOf("Skillet"), "Various Artists"))
    }

    @Test
    fun rankedMatches() {
        val library = listOf(
            song("Hero", "Superchick", 200, "d"),
            song("Hero", "Skillet", 186, "album"),
            song("Hero (Live)", "Skillet", 240, "live"),
            song("Hero", "Skillet", 187, "single"),
        )
        // Every copy that fits, best first; a tie keeps the server's order. Superchick isn't one.
        assertEquals(listOf("album", "single", "live"), SongMatch.ranked(WantedSong("Hero", listOf("Skillet"), 186), library).map { it.id })
        assertEquals("album", SongMatch.best(WantedSong("Hero", listOf("Skillet"), 186), library)?.id)
        assertTrue(SongMatch.ranked(WantedSong("Monster", listOf("Skillet")), library).isEmpty())
    }

    @Test
    fun tidalLinksOfEveryKind() {
        val id = "0b5f6b5e-7a4d-4b2f-9b3a-0f2f8a1c2d3e"
        assertEquals(app.navimuse.net.TidalLink.Playlist(id), app.navimuse.net.TidalLinks.parse("https://tidal.com/browse/playlist/$id"))
        assertEquals(app.navimuse.net.TidalLink.Mix("0013a1b2c3d4e5f6a7b8c9d0e1f2"), app.navimuse.net.TidalLinks.parse("https://tidal.com/browse/mix/0013a1b2c3d4e5f6a7b8c9d0e1f2?u"))
        assertEquals(app.navimuse.net.TidalLink.Album("251082404"), app.navimuse.net.TidalLinks.parse("https://listen.tidal.com/album/251082404"))
        // A song under its album is the song (its radio), not the album.
        assertEquals(app.navimuse.net.TidalLink.TrackRadio("77"), app.navimuse.net.TidalLinks.parse("https://tidal.com/browse/album/5/track/77"))
        assertEquals(app.navimuse.net.TidalLink.TrackRadio("77"), app.navimuse.net.TidalLinks.parse("Check this out https://tidal.com/track/77/u"))
        assertEquals(app.navimuse.net.TidalLink.ArtistRadio("3529"), app.navimuse.net.TidalLinks.parse("https://tidal.com/browse/artist/3529"))
        assertNull(app.navimuse.net.TidalLinks.parse("Skillet - Rise Up"))
        assertNull(app.navimuse.net.TidalLinks.parse("https://example.com/album/5"))
    }
}
