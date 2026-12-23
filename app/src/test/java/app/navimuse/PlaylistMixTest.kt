package app.navimuse

import app.navimuse.mixes.PlaylistMix
import app.navimuse.net.Parse
import app.navimuse.net.ServerLogin
import app.navimuse.net.Song
import app.navimuse.net.SubsonicClient
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant
import kotlin.random.Random

/** A playlist's mix made against a pretend Navidrome with AudioMuse-AI's plugin. */
class PlaylistMixTest {
    private val server = MockWebServer()

    /** Whether the server has match scores, and whether AudioMuse-AI knows a song. */
    private var scores = true
    private var knows: (String) -> Boolean = { true }

    private fun song(id: String, artist: String, genre: String) =
        Song(id, "Title $id", artist, "ar-$artist", "Album", "al", null, 200, 1, 1, 2020, "flac", 900, false, genre = genre)

    /** 30 country songs by 10 artists and 10 rock songs by 5. */
    private val playlist = (0 until 30).map { song("country-$it", "Country ${it % 10}", "Country") } +
        (0 until 10).map { song("rock-$it", "Rock ${it % 5}", "Hard Rock") }

    private fun songJson(id: String, artist: String) =
        """{"id":"$id","title":"Title $id","artist":"$artist","artistId":"ar-$artist","album":"Album","albumId":"al-x","duration":200}"""

    /** What sounds like [id]: 20 songs of its kind (every artist different), and two that are in the playlist. */
    private fun like(id: String): List<String> {
        val kind = id.substringBefore('-')
        return listOf(songJson("$kind-1", "$kind in it"), songJson("$kind-2", "$kind in it")) +
            (0 until 20).map { songJson("$kind-near-$id-$it", "$kind near $id $it") }
    }

    private fun ok(body: String) = MockResponse().setBody("""{"subsonic-response":{"status":"ok","version":"1.16.1",$body}}""")

    @Before
    fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                val id = url.queryParameter("id").orEmpty()
                return when (url.pathSegments.last()) {
                    "getSonicSimilarTracks" -> when {
                        !scores -> MockResponse().setResponseCode(404)
                        !knows(id) -> ok(""""sonicMatch":[]""")
                        else -> ok(""""sonicMatch":[${like(id).mapIndexed { i, s -> """{"entry":$s,"similarity":${0.95 - i * 0.01}}""" }.joinToString(",")}]""")
                    }
                    "getSimilarSongs" -> ok(""""similarSongs":{"song":[${if (knows(id)) like(id).joinToString(",") else ""}]}""")
                    // An artist's radio: what's left when AudioMuse-AI knows none of the songs.
                    "getSimilarSongs2" -> ok(""""similarSongs2":{"song":[${(0 until 10).joinToString(",") { songJson("radio-$id-$it", "Radio $id $it") }}]}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
    }

    @After
    fun stop() = server.shutdown()

    private fun api() = SubsonicClient(ServerLogin(server.url("/").toString(), "me", "pw", "salt"), OkHttpClient())

    @Test
    fun itStartsFromSongsSpreadAcrossThePlaylist() {
        repeat(20) { n ->
            val starts = PlaylistMix.starts(playlist, 8, Random(n))
            assertEquals(8, starts.map { it.id }.toSet().size)
            // Three quarters country, one quarter rock, like the playlist, and each from another artist.
            assertEquals(6, starts.count { it.genre == "Country" })
            assertEquals(8, starts.map { it.artist }.toSet().size)
        }
        assertEquals(playlist.take(3).toSet(), PlaylistMix.starts(playlist.take(3), 8).toSet())
        assertEquals(emptyList<Song>(), PlaylistMix.starts(emptyList(), 8))
        assertEquals(emptyList<Song>(), PlaylistMix.starts(playlist, 0))
    }

    @Test
    fun theMixFitsAllOfItAndHasNoneOfIt() = runBlocking {
        val made = PlaylistMix.make(api(), playlist, 40)
        val ids = made.songs.map { it.id }
        assertEquals(40, ids.toSet().size)
        val inIt = playlist.map { it.id }.toSet()
        assertTrue(ids.none { it in inIt })
        assertEquals("a quarter is rock", 10, ids.count { it.startsWith("rock") })
        assertNull(made.note)
    }

    @Test
    fun itWorksWithoutMatchScores() = runBlocking {
        scores = false
        val made = PlaylistMix.make(api(), playlist, 40)
        assertEquals(40, made.songs.size)
        assertEquals(10, made.songs.count { it.id.startsWith("rock") })
        assertNull(made.note)
    }

    @Test
    fun songsNotAnalysedYetAreReplacedByOthersOfIt() = runBlocking {
        knows = { it.startsWith("country") }
        val made = PlaylistMix.make(api(), playlist, 40)
        assertEquals(40, made.songs.size)
        assertNull(made.note)
    }

    @Test
    fun whenNoneAreAnalysedItSaysSo() = runBlocking {
        knows = { false }
        val made = PlaylistMix.make(api(), playlist, 20)
        assertTrue(made.songs.isNotEmpty())
        assertTrue(made.songs.all { it.id.startsWith("radio") })
        assertNotNull(made.note)
    }

    @Test
    fun hiddenSongsStayOutAndANewMixIsMostlyNew() = runBlocking {
        val first = PlaylistMix.make(api(), playlist, 20, random = Random(1)).songs.map { it.id }.toSet()
        val hidden = first.first()
        repeat(5) { n ->
            val next = PlaylistMix.make(api(), playlist, 20, keep = { if (it == hidden) 0.0 else 1.0 }, before = first, random = Random(n)).songs.map { it.id }
            assertTrue(hidden !in next)
            assertTrue("${next.count { it in first }}", next.count { it in first } <= 5)
        }
    }

    @Test
    fun theServersLastPlayedTimeIsRead() {
        fun played(json: String) = Parse.song(JSONObject("""{"id":"s1","title":"T"$json}""")).lastPlayed
        assertEquals(Instant.parse("2026-12-22T19:58:00Z").toEpochMilli(), played(""","played":"2026-12-22T19:58:00Z""""))
        assertEquals(Instant.parse("2026-12-22T19:58:00.123Z").toEpochMilli(), played(""","played":"2026-12-22T14:58:00.123456-05:00""""))
        assertEquals(0L, played(""))
        assertEquals(0L, played(""","played":"not a time""""))
    }
}
