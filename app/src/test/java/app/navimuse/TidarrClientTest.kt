package app.navimuse

import app.navimuse.net.AiMadeException
import app.navimuse.net.TidalSignInNeeded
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

    /** How many more requests TIDAL turns down before it takes Tidarr's sign-in again. */
    private var tidalRefusals = 0

    /** What a TIDAL refusal says. */
    private var refusal = """{"status":401,"userMessage":"Authentication required. Please log in to Tidal."}"""

    /** Tidarr's settings. */
    private var settings = """{"tiddl_config":{"auth":{"country_code":"se"}}}"""

    /** What Tidarr's TIDAL sign-in stream says. */
    private var signInStream = "data: Go to 'https://link.tidal.com/ABCDE' and complete authentication!\n\n" +
        "data: Logged in!\n\ndata: Authenticated! Token saved to /home/app/standalone/shared/.tiddl/auth.json\n\n"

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
                    path == "/api/settings" -> MockResponse().setBody(settings)
                    path == "/api/token" && request.method == "DELETE" -> MockResponse().setResponseCode(204)
                    path == "/api/run-token" -> MockResponse().setHeader("Content-Type", "text/event-stream").setBody(signInStream)
                    // TIDAL, through Tidarr's sign-in: 666 is AI-made, and so is a song on album 7.
                    path.startsWith("/proxy/tidal/") && (!tidalSignedIn || tidalRefusals > 0) -> {
                        tidalRefusals--
                        MockResponse().setResponseCode(401).setBody(refusal)
                    }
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
    fun withoutATidalSignInNothingIsSentAndItSaysSo() {
        tidarr(password = null)
        tidalSignedIn = false
        val e = runCatching { runBlocking { client("").add(TidarrItem("5", TidarrItem.Kind.TRACK, "Song", "Artist")) } }.exceptionOrNull()
        assertTrue(e.toString(), e is TidalSignInNeeded)
        assertEquals("Tidarr isn't signed in to TIDAL.", (e as TidalSignInNeeded).reason)
        val asked = paths().map { it.path.orEmpty() }
        assertTrue(asked.none { it == "/api/save" })
        // Asked twice, with Tidarr's settings read in between (that reloads its sign-in).
        assertEquals(2, asked.count { it.startsWith("/proxy/tidal/") })
        assertEquals("/api/settings", asked[asked.indexOfFirst { it.startsWith("/proxy/tidal/") } + 1])
    }

    @Test
    fun aSignInTidarrHadOnlyInMemoryIsReloaded() = runBlocking {
        tidarr(password = null)
        tidalRefusals = 1
        client("").add(TidarrItem("5", TidarrItem.Kind.TRACK, "Song", "Artist"))
        assertEquals(1, paths().count { it.path == "/api/save" })
    }

    @Test
    fun aSignInTidalStoppedTakingSaysSo() {
        tidarr(password = null)
        tidalSignedIn = false
        refusal = """{"status":401,"subStatus":11003,"userMessage":"The token has expired. (Expired on time)"}"""
        settings = """{"noToken":false,"tiddl_config":{"auth":{"token":"t","expires_at":1000,"country_code":"US"}}}"""
        val e = runCatching { runBlocking { client("").add(TidarrItem("5", TidarrItem.Kind.TRACK, "Song", "Artist")) } }.exceptionOrNull()
        assertEquals("Tidarr's TIDAL sign-in ran out and couldn't be renewed.", (e as TidalSignInNeeded).reason)
    }

    @Test
    fun somethingInFrontOfTidarrIsntCalledASignInProblem() {
        tidarr(password = null)
        tidalSignedIn = false
        refusal = "<html><body>Please log in</body></html>"
        val e = runCatching { runBlocking { client("").add(TidarrItem("5", TidarrItem.Kind.TRACK, "Song", "Artist")) } }.exceptionOrNull()
        assertTrue(e !is TidalSignInNeeded)
        assertTrue(e?.message.orEmpty(), e?.message.orEmpty().contains("Something in front of Tidarr"))
        assertTrue(paths().none { it.path == "/api/save" })
    }

    @Test
    fun tidarrIsSignedInToTidalFromHere() = runBlocking {
        tidarr(password = "hunter2")
        settings = """{"noToken":false,"tiddl_config":{"auth":{"token":"old","expires_at":1000,"country_code":"US"}}}"""
        var link: String? = null
        client("hunter2").signInToTidal { link = it }
        assertEquals("https://link.tidal.com/ABCDE", link)
        val asked = paths()
        // The sign-in that no longer works is forgotten first, then the new one is made.
        val forget = asked.indexOfFirst { it.method == "DELETE" && it.path == "/api/token" }
        val make = asked.indexOfFirst { it.path == "/api/run-token" }
        assertTrue(forget in 0 until make)
        assertEquals("Bearer TOKEN", asked[make].getHeader("Authorization"))
    }

    @Test
    fun aSignInWhoseWaitIsCutOffSaysWhy() {
        tidarr(password = null)
        // The stream just ends (a proxy closed it): Tidarr stops the sign-in.
        signInStream = "data: Go to 'https://link.tidal.com/ABCDE' and complete authentication!\n\n"
        var link: String? = null
        val e = runCatching { runBlocking { client("").signInToTidal { link = it } } }.exceptionOrNull()
        assertEquals("https://link.tidal.com/ABCDE", link)
        assertTrue(e?.message.orEmpty(), e?.message.orEmpty().contains("was cut after"))
    }

    @Test
    fun aSignInLinkThatRunsOutSaysSo() {
        tidarr(password = null)
        signInStream = "data: Go to 'https://link.tidal.com/ABCDE' and complete authentication!\n\n" +
            "data: \nTime for authentication has expired.\n\ndata: closing 0\n\n"
        val e = runCatching { runBlocking { client("").signInToTidal {} } }.exceptionOrNull()
        assertTrue(e?.message.orEmpty(), e?.message.orEmpty().contains("ran out"))
        // Tidarr had no sign-in: nothing to forget.
        assertTrue(paths().none { it.method == "DELETE" })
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
