package app.navimuse

import app.navimuse.mixes.SongRadio
import app.navimuse.net.ServerLogin
import app.navimuse.net.Song
import app.navimuse.net.SubsonicClient
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SongRadioTest {
    private val server = MockWebServer()
    private val asked = mutableListOf<String>()

    /** What the server says for each method (the songs, by id). */
    private var sound = emptyList<String>()
    private var artistRadio = listOf("r1", "r2")
    private var genre: String? = "Country"

    private fun songJson(id: String) =
        """{"id":"$id","title":"Song $id","artist":"Someone","artistId":"ar-x","album":"Album","albumId":"al-x","duration":200}"""

    private fun ok(key: String, body: String) =
        MockResponse().setBody("""{"subsonic-response":{"status":"ok","version":"1.16.1","$key":$body}}""")

    private fun songs(key: String, ids: List<String>) = ok(key, """{"song":[${ids.joinToString(",") { songJson(it) }}]}""")

    @Before
    fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                val method = url.pathSegments.last()
                asked += method
                return when (method) {
                    "getSimilarSongs" -> songs("similarSongs", sound)
                    "getSimilarSongs2" -> songs("similarSongs2", artistRadio)
                    "getArtist" -> ok("artist", """{"id":"ar-h","name":"HARDY","album":[{"id":"al-1","name":"One","artist":"HARDY"}]}""")
                    "getAlbum" -> ok("album", """{"id":"al-1","name":"One","artist":"HARDY","song":[${songJson("o1")},${songJson("seed")}]}""")
                    "getSong" -> ok("song", """{"id":"seed","title":"Country Country","artist":"HARDY"${genre?.let { ",\"genre\":\"$it\"" } ?: ""}}""")
                    "getRandomSongs" ->
                        if (url.queryParameter("genre") != null) songs("randomSongs", listOf("g1", "g2")) else songs("randomSongs", (1..10).map { "x$it" })
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
    }

    @After
    fun stop() = server.shutdown()

    private fun api() = SubsonicClient(ServerLogin(server.url("/").toString(), "me", "pw", "salt"), OkHttpClient())

    private val seed = Song("seed", "Country Country", "HARDY", "ar-h", "COUNTRY! COUNTRY!", "al-1", null, 238, 1, 1, 2024, "flac", 900, false)

    @Test
    fun aSongAudioMuseHasntAnalysedStillGetsARadio() = runBlocking {
        val picks = SongRadio.picks(api(), seed, 6)
        // The artist's radio, their own songs and the genre take turns; the library tops it up.
        assertEquals(listOf("r1", "o1", "g1", "r2", "g2", "x1"), picks.songs.map { it.id })
        assertFalse(picks.analysed)
        assertEquals(
            "AudioMuse-AI hasn't analysed this song yet, so for now this radio is HARDY and similar artists, Country songs and songs from your library.",
            picks.note,
        )
        assertTrue("never the song itself", picks.songs.none { it.id == "seed" })
    }

    @Test
    fun anAnalysedSongIsSongsThatSoundLikeIt() = runBlocking {
        sound = (1..6).map { "s$it" }
        val picks = SongRadio.picks(api(), seed, 6)
        assertEquals(sound, picks.songs.map { it.id })
        assertTrue(picks.analysed)
        assertNull(picks.note)
        assertEquals(listOf("getSimilarSongs"), asked)
    }

    @Test
    fun aFewSoundAlikesAreToppedUp() = runBlocking {
        sound = listOf("s1", "s2")
        artistRadio = emptyList()
        genre = null
        val picks = SongRadio.picks(api(), seed, 4, exclude = setOf("o1"))
        assertEquals(listOf("s1", "s2", "x1", "x2"), picks.songs.map { it.id })
        assertTrue(picks.analysed)
        assertNull(picks.note)
    }

    @Test
    fun wordsReadNaturally() {
        assertEquals("a", SongRadio.words(listOf("a")))
        assertEquals("a and b", SongRadio.words(listOf("a", "b")))
        assertEquals("a, b and c", SongRadio.words(listOf("a", "b", "c")))
        assertEquals(listOf(1, 10, 100, 2, 3), SongRadio.takeTurns(listOf(1, 2, 3), listOf(10), listOf(100)))
    }
}
