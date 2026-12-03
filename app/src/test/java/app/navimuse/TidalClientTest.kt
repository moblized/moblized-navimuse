package app.navimuse

import app.navimuse.net.TidalClient
import app.navimuse.net.TidalLogin
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.IOException

class TidalClientTest {
    private val server = MockWebServer()
    private val waits = ArrayList<Int>()

    @Before
    fun start() = server.start()

    @After
    fun stop() = server.shutdown()

    private fun client(maxRetries: Int = TidalClient.MAX_RETRIES) = TidalClient(
        OkHttpClient(),
        TidalLogin("id", "secret"),
        api = server.url("/v2").toString().trimEnd('/'),
        tokenUrl = server.url("/token").toString(),
        onWait = { waits += it },
        maxRetries = maxRetries,
    )

    private fun tooMany() = MockResponse().setResponseCode(429).setHeader("Retry-After", "1")

    @Test
    fun waitsWhenTidalSaysTooManyRequests() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"access_token":"t"}"""))
        // The playlist's name: too many requests at first, then fine.
        server.enqueue(tooMany())
        server.enqueue(MockResponse().setBody("""{"data":{"id":"p","type":"playlists","attributes":{"name":"Rock"}}}"""))
        // Its songs, one page.
        server.enqueue(
            MockResponse().setBody(
                """{"data":[{"id":"1","type":"tracks"}],
                    "included":[{"id":"1","type":"tracks","attributes":{"title":"Hero","duration":"PT3M6S"}}],
                    "links":{"self":"/playlists/p/relationships/items"}}""",
            ),
        )
        // Their artists.
        server.enqueue(
            MockResponse().setBody(
                """{"data":[{"id":"1","type":"tracks","attributes":{"title":"Hero","duration":"PT3M6S"},
                             "relationships":{"artists":{"data":[{"id":"7","type":"artists"}]}}}],
                    "included":[{"id":"7","type":"artists","attributes":{"name":"Skillet"}}]}""",
            ),
        )

        val playlist = client().playlist("p", "US")

        assertEquals("Rock", playlist.name)
        assertEquals(listOf("Hero"), playlist.tracks.map { it.title })
        assertEquals(listOf("Skillet"), playlist.tracks.single().artists)
        // It waited the second TIDAL asked for, then said it was going again.
        assertEquals(listOf(1, 0), waits)
        assertEquals(5, server.requestCount)
        assertEquals("/token", server.takeRequest().path)
        repeat(2) { assertTrue(server.takeRequest().path!!.startsWith("/v2/playlists/p?")) }
    }

    @Test
    fun givesUpAfterWaitingEnough() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"access_token":"t"}"""))
        // The name and then the songs: too many requests every time.
        repeat(4) { server.enqueue(tooMany()) }
        try {
            client(maxRetries = 1).playlist("p", "US")
            fail("expected it to give up")
        } catch (e: IOException) {
            assertTrue(e.message!!, e.message!!.contains("too many requests after waiting"))
        }
        assertEquals(5, server.requestCount)
    }

    @Test
    fun retryAfterHeaders() {
        assertEquals(5, TidalClient.retryAfterSeconds("5"))
        assertEquals(5, TidalClient.retryAfterSeconds(" 5 "))
        assertEquals(1, TidalClient.retryAfterSeconds("0"))
        assertEquals(60, TidalClient.retryAfterSeconds("3600"))
        // A date, or nothing: it falls back to waiting longer each time.
        assertNull(TidalClient.retryAfterSeconds("Wed, 21 Oct 2026 07:28:00 GMT"))
        assertNull(TidalClient.retryAfterSeconds(null))
    }

    @Test
    fun searchAsksTidalTheWayItWants() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"access_token":"t"}"""))
        server.enqueue(
            MockResponse().setBody(
                """{"data":{"id":"whiskey rain","type":"searchResults","relationships":{
                      "tracks":{"data":[{"id":"1","type":"tracks"}]},"albums":{"data":[{"id":"9","type":"albums"}]}}},
                    "included":[{"id":"1","type":"tracks","attributes":{"title":"Whiskey Rain","duration":"PT3M6S"}},
                                {"id":"9","type":"albums","attributes":{"title":"Whiskey Rain","releaseDate":"2023-01-01"}}]}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"data":[{"id":"1","type":"tracks","attributes":{"title":"Whiskey Rain","duration":"PT3M6S"},
                     "relationships":{"artists":{"data":[{"id":"7","type":"artists"}]}}}],
                    "included":[{"id":"7","type":"artists","attributes":{"name":"Lauren Watkins"}}]}""",
            ),
        )
        server.enqueue(MockResponse().setBody("""{"data":[]}"""))
        val found = client().search("whiskey rain", country = "US")
        assertEquals(listOf("Lauren Watkins"), found.tracks.single().artists)
        assertEquals("Whiskey Rain", found.albums.single().title)

        server.takeRequest() // sign-in
        val search = server.takeRequest().requestUrl!!
        assertEquals(listOf("v2", "searchResults", "whiskey rain"), search.pathSegments)
        assertEquals("US", search.queryParameter("countryCode"))
        assertEquals(listOf("tracks", "albums"), search.queryParameterValues("include"))
        // TIDAL turns down anything but INCLUDE or EXCLUDE here; the default is what's wanted.
        assertNull(search.queryParameter("explicitFilter"))
    }

    @Test
    fun aRefusedSearchSaysWhy() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"access_token":"t"}"""))
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"errors":[{"detail":"Bad countryCode"}]}"""))
        val e = runCatching { client().search("x y z") }.exceptionOrNull()
        assertEquals("TIDAL's search answered HTTP 400: Bad countryCode", e?.message)
    }
}
