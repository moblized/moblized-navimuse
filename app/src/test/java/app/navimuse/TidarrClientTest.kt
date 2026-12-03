package app.navimuse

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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class TidarrClientTest {
    private val server = MockWebServer()
    private val http = OkHttpClient()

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

    @Test
    fun theApiKeyWorks() = runBlocking {
        tidarr(password = "hunter2")
        client("KEY").add(TidarrItem("5", TidarrItem.Kind.TRACK, "Song", "Artist"))
        val r = server.takeRequest()
        assertEquals("/api/save", r.path)
        assertEquals("KEY", r.getHeader("X-Api-Key"))
    }

    @Test
    fun thePasswordWorksToo() = runBlocking {
        tidarr(password = "hunter2")
        assertEquals(mapOf("1" to TidarrStatus.DOWNLOADING), client("hunter2").queue())
        // Tried as a key, then signed in, then asked again with the token.
        assertEquals(listOf("/api/queue/list", "/api/auth", "/api/queue/list"), (1..3).map { server.takeRequest().path })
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
