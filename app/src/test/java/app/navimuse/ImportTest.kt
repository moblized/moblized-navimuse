package app.navimuse

import app.navimuse.data.PlayableCopy
import app.navimuse.data.SongLists
import app.navimuse.data.SongMatch
import app.navimuse.data.WantedSong
import app.navimuse.net.Song
import app.navimuse.net.TidalLinks
import app.navimuse.net.TidalParse
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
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

    /** Runs PlayableCopy.find over [searches]; [broken] songs won't play. Returns the outcome and what was tried, in order. */
    private fun pick(
        searches: List<List<Song>>,
        broken: Set<String> = emptySet(),
        known: Set<String> = emptySet(),
        deleted: Set<String> = emptySet(),
        maxTries: Int = PlayableCopy.MAX_TRIES,
    ): Triple<PlayableCopy.Outcome, List<String>, Int> = runBlocking {
        val tried = ArrayList<String>()
        var searched = 0
        val outcome = PlayableCopy.find(
            searches.map { hits -> suspend { searched++; hits } },
            skip = { it.id in deleted },
            knownGhost = { it.id in known },
            whyNot = { s -> tried += s.id; if (s.id in broken) "its file is gone" else null },
            maxTries = maxTries,
        )
        Triple(outcome, tried, searched)
    }

    @Test
    fun theBestCopyPlays() {
        val (outcome, tried, searched) = pick(listOf(listOf(song("Hero", "Skillet", id = "album"), song("Hero", "Skillet", id = "single")), listOf(song("Hero", "Skillet", id = "best-of"))))
        assertEquals(PlayableCopy.Pick.Plays(song("Hero", "Skillet", id = "album"), otherCopy = false), outcome.pick)
        assertEquals(listOf("album"), tried)
        // Nothing more is looked up once a copy plays.
        assertEquals(1, searched)
        assertTrue(outcome.wontPlay.isEmpty())
    }

    @Test
    fun anotherCopyWhenTheFirstWontPlay() {
        val (outcome, tried, _) = pick(
            listOf(listOf(song("Hero", "Skillet", id = "album"), song("Hero", "Skillet", id = "single"))),
            broken = setOf("album"),
        )
        val pick = outcome.pick as PlayableCopy.Pick.Plays
        assertEquals("single", pick.song.id)
        assertTrue(pick.otherCopy)
        assertEquals(listOf("album", "single"), tried)
        // The copy that won't play goes on the Ghost songs list, with why.
        assertEquals(listOf("album" to "its file is gone"), outcome.wontPlay.map { it.first.id to it.second })
    }

    @Test
    fun aWiderSearchFindsMoreCopies() {
        val first = listOf(song("Hero", "Skillet", id = "album"))
        // The title-only search finds the same copy again, and one more.
        val wider = listOf(song("Hero", "Skillet", id = "album"), song("Hero", "Skillet", id = "best-of"))
        val (outcome, tried, searched) = pick(listOf(first, wider), broken = setOf("album"))
        assertEquals("best-of", (outcome.pick as PlayableCopy.Pick.Plays).song.id)
        assertEquals(listOf("album", "best-of"), tried)
        assertEquals(2, searched)
    }

    @Test
    fun noCopyPlays() {
        val (outcome, tried, _) = pick(
            listOf(listOf(song("Hero", "Skillet", id = "album"), song("Hero", "Skillet", id = "single"))),
            broken = setOf("album", "single"),
        )
        // Listed as in your library but won't play, by its best match.
        assertEquals(PlayableCopy.Pick.WontPlay(song("Hero", "Skillet", id = "album")), outcome.pick)
        assertEquals(listOf("album", "single"), tried)
        assertEquals(2, outcome.wontPlay.size)
    }

    @Test
    fun notInTheLibrary() {
        val (outcome, tried, searched) = pick(listOf(emptyList(), emptyList(), emptyList()))
        assertEquals(PlayableCopy.Pick.Missing, outcome.pick)
        assertTrue(tried.isEmpty())
        assertEquals(3, searched)
    }

    @Test
    fun deletedSongsAreNeverPicked() {
        // Waiting to move to the Trash: its file is still there, so it would play, but you deleted it.
        val (outcome, tried, _) = pick(
            listOf(listOf(song("Hero", "Skillet", id = "deleted"), song("Hero", "Skillet", id = "single"))),
            deleted = setOf("deleted"),
        )
        assertEquals(PlayableCopy.Pick.Plays(song("Hero", "Skillet", id = "single"), otherCopy = false), outcome.pick)
        assertEquals(listOf("single"), tried)
        assertEquals(PlayableCopy.Pick.Missing, pick(listOf(listOf(song("Hero", "Skillet", id = "deleted"))), deleted = setOf("deleted")).first.pick)
    }

    @Test
    fun knownGhostsAreTriedLast() {
        val searches = listOf(listOf(song("Hero", "Skillet", id = "ghost"), song("Hero", "Skillet", id = "single")))
        // The other copy plays: the ghost isn't tried at all.
        val (plays, tried, _) = pick(searches, known = setOf("ghost"))
        assertEquals("single", (plays.pick as PlayableCopy.Pick.Plays).song.id)
        assertEquals(listOf("single"), tried)
        // The other copy won't play, but the ghost's file came back: it gets in.
        val (back, triedBack, _) = pick(searches, known = setOf("ghost"), broken = setOf("single"))
        assertEquals(PlayableCopy.Pick.Plays(song("Hero", "Skillet", id = "ghost"), otherCopy = false), back.pick)
        assertEquals(listOf("single", "ghost"), triedBack)
        // Still a ghost, and no other copy plays.
        val (none, _, _) = pick(searches, known = setOf("ghost"), broken = setOf("ghost", "single"))
        assertEquals(PlayableCopy.Pick.WontPlay(song("Hero", "Skillet", id = "ghost")), none.pick)
    }

    @Test
    fun onlyAFewCopiesAreTried() {
        val copies = (1..10).map { song("Hero", "Skillet", id = "copy$it") }
        val (outcome, tried, _) = pick(listOf(copies), broken = copies.map { it.id }.toSet(), maxTries = 3)
        assertEquals(listOf("copy1", "copy2", "copy3"), tried)
        assertEquals(PlayableCopy.Pick.WontPlay(copies.first()), outcome.pick)
    }
}
