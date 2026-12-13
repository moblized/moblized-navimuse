package app.navimuse

import app.navimuse.net.AiMadeException
import app.navimuse.net.TidarrClient
import app.navimuse.net.TidarrItem
import app.navimuse.net.TidarrLogin
import app.navimuse.net.TidarrStatus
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

class TidarrClientTest {
    private val server = MockWebServer()
    private val http = OkHttpClient()
    private var tidalSignedIn = true

    /** A Tidarr with [password] (none if null), API key "KEY", and token "TOKEN" for the password. */
    private fun tidarr(password: String?) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                if (path == "/api/auth") {
                    val ok = password != null && request.body.readUtf8().contains("\"$password\"")
                    return if (ok) MockResponse().setBody("""{"status":"ok","token":"TOKEN"}""") else MockResponse().setResponseCode(403)
                }
                val allowed = password == null ||
                    request.getHeader("X-Api-Key") == "KEY" ||
                    request.getHeader("Authorization") == "Bearer TOKEN"
                if (!allowed) return MockResponse().setResponseCode(403)
                return when {
                    path.startsWith("/api/queue/list") -> MockResponse().setBody("""{"queue":[{"id":"1","status":"download"}]}""")
                    path == "/api/save" -> MockResponse().setResponseCode(201)
                    path == "/api/settings" -> MockResponse().setBody("""{"tiddl_config":{"auth":{"country_code":"se"}}}""")
                    // TIDAL, through Tidarr's sign-in: 666 is AI-made, and so is a song on album 7.
                    !tidalSignedIn && path.startsWith("/proxy/tidal/") -> MockResponse().setResponseCode(401)
                    path.startsWith("/proxy/tidal/v1/tracks/666?") -> MockResponse().setBody("""{"id":666,"title":"Prompted","ai":true}""")
                    path.startsWith("/proxy/tidal/v1/tracks/777?") ->
                        MockResponse().setBody("""{"id":777,"title":"Immersive","ai":false,"audioModes":["DOLBY_ATMOS"]}""")
                    path == "/api/stream-item-output/42" -> MockResponse()
                        .setHeader("Content-Type", "text/event-stream")
                        .setBody(": hello\n\ndata: {\"id\":\"42\",\"output\":\"\u001b[34mSkipping\u001b[0m Song due to Dolby Atmos filter none\"}\n\n")
                    path.startsWith("/proxy/tidal/v1/tracks/") -> MockResponse().setBody("""{"id":5,"title":"Song","ai":false}""")
                    path.startsWith("/proxy/tidal/v1/albums/7/tracks?") ->
                        MockResponse().setBody("""{"items":[{"id":1,"ai":false},{"id":2,"ai":true}]}""")
                    path.startsWith("/proxy/tidal/v1/albums/") && path.contains("/tracks?") ->
                        MockResponse().setBody("""{"items":[{"id":1,"ai":false}]}""")
                    path.startsWith("/proxy/tidal/v1/albums/") -> MockResponse().setBody("""{"id":8,"ai":false}""")
                    path.startsWith("/proxy/tidal/v1/artists/") -> MockResponse().setBody("""{"id":9,"ai":false}""")
                    else -> MockResponse().setBody("{}")
                }
            }
        }
    }

    private fun client(secret: String) = TidarrClient(http, TidarrLogin(server.url("/").toString().trimEnd('/'), secret))

    @Before fun start() = server.start()
    @After fun stop() = server.shutdown()

    @Test
    fun noPasswordNeedsNothing() = runBlocking {
        tidarr(password = null)
        client("").check()
        assertEquals(mapOf("1" to TidarrStatus.DOWNLOADING), client("").queue())
        assertNull(server.takeRequest().getHeader("X-Api-Key"))
    }

    private fun paths() = (1..server.requestCount).map { server.takeRequest() }

    @Test
    fun theApiKeyWorks() = runBlocking {
        tidarr(password = "hunter2")
        client("KEY").add(TidarrItem("5", TidarrItem.Kind.TRACK, "Song", "Artist"))
        val requests = paths()
        assertEquals("/api/settings", requests[0].path)
        // Asked whether it's AI-made, in the country of Tidarr's TIDAL account.
        assertTrue(requests[1].path!!.startsWith("/proxy/tidal/v1/tracks/5?countryCode=SE"))
        val save = requests.last()
        assertEquals("/api/save", save.path)
        assertEquals("KEY", save.getHeader("X-Api-Key"))
    }

    @Test
    fun aSongOnlyInDolbyAtmosIsAskedForInDolbyAtmos() = runBlocking {
        tidarr(password = null)
        client("").add(TidarrItem("777", TidarrItem.Kind.TRACK, "Immersive", "Artist"))
        client("").add(TidarrItem("5", TidarrItem.Kind.TRACK, "Song", "Artist"))
        val saves = paths().filter { it.path == "/api/save" }.map { org.json.JSONObject(it.body.readUtf8()).getJSONObject("item") }
        assertEquals("allow", saves[0].getString("atmosFilter"))
        assertFalse("stereo songs keep Tidarr's own setting", saves[1].has("atmosFilter"))
    }

    @Test
    fun theWholeQueueIsAskedFor() = runBlocking {
        tidarr(password = null)
        client("").queue()
        assertEquals("/api/queue/list?limit=10000", server.takeRequest().path)
    }

    @Test
    fun whyADownloadFailedIsRead() = runBlocking {
        tidarr(password = null)
        val failure = client("").failure("42")
        assertEquals(app.navimuse.net.TidarrFailure.Kind.ATMOS_ONLY, failure.kind)
    }

    @Test
    fun anAiMadeSongIsNeverSent() {
        tidarr(password = null)
        val e = runCatching { runBlocking { client("").add(TidarrItem("666", TidarrItem.Kind.TRACK, "Prompted", "Nobody")) } }.exceptionOrNull()
        assertTrue(e is AiMadeException)
        assertTrue(paths().none { it.path == "/api/save" })
    }

    @Test
    fun anAlbumWithAnAiMadeSongIsNeverSent() {
        tidarr(password = null)
        val e = runCatching { runBlocking { client("").add(TidarrItem("7", TidarrItem.Kind.ALBUM, "Half Real", "Someone")) } }.exceptionOrNull()
        assertTrue(e is AiMadeException)
        assertTrue(paths().none { it.path == "/api/save" })
    }

    @Test
    fun albumsAndArtistsThatArentAiMadeAreSent() = runBlocking {
        tidarr(password = null)
        client("").add(TidarrItem("8", TidarrItem.Kind.ALBUM, "Real", "Band"))
        client("").add(TidarrItem("9", TidarrItem.Kind.ARTIST, "Band", "Band"))
        val sent = paths()
        assertTrue(sent.any { it.path!!.startsWith("/proxy/tidal/v1/albums/8/tracks?") && it.path!!.contains("limit=100") })
        assertTrue(sent.any { it.path!!.startsWith("/proxy/tidal/v1/artists/9?") })
        assertEquals(2, sent.count { it.path == "/api/save" })
    }

    @Test
    fun whenItCantBeCheckedNothingIsSent() {
        tidarr(password = null)
        tidalSignedIn = false
        val e = runCatching { runBlocking { client("").add(TidarrItem("5", TidarrItem.Kind.TRACK, "Song", "Artist")) } }.exceptionOrNull()
        assertTrue(e?.message.orEmpty(), e?.message.orEmpty().contains("Couldn't check"))
        assertTrue(e?.message.orEmpty().contains("signed in to TIDAL"))
        assertTrue(e !is AiMadeException)
        assertTrue(paths().none { it.path == "/api/save" })
    }

    @Test
    fun thePasswordWorksToo() = runBlocking {
        tidarr(password = "hunter2")
        assertEquals(mapOf("1" to TidarrStatus.DOWNLOADING), client("hunter2").queue())
        // Tried as a key, then signed in, then asked again with the token.
        assertEquals(
            listOf("/api/queue/list?limit=10000", "/api/auth", "/api/queue/list?limit=10000"),
            (1..3).map { server.takeRequest().path },
        )
        // The token is kept: next time it goes straight there.
        client("hunter2").queue()
        assertEquals("Bearer TOKEN", server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun aWrongPasswordSaysSo() = runBlocking {
        tidarr(password = "hunter2")
        val e = runCatching { client("nope").check() }.exceptionOrNull()
        assertTrue(e?.message.orEmpty().contains("didn't accept"))
        val none = runCatching { client("").check() }.exceptionOrNull()
        assertTrue(none?.message.orEmpty().contains("has a password"))
    }
}
