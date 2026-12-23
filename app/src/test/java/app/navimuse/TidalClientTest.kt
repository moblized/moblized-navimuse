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
        // Everything in one answer: data is a list of one search result.
        server.enqueue(
            MockResponse().setBody(
                """{"data":[{"id":"whiskey rain","type":"searchResults","relationships":{
                      "tracks":{"data":[{"id":"1","type":"tracks"}]},"albums":{"data":[{"id":"9","type":"albums"}]}}}],
                    "included":[
                      {"id":"1","type":"tracks","attributes":{"title":"Whiskey Rain","duration":"PT3M6S"},
                       "relationships":{"artists":{"data":[{"id":"7","type":"artists"}]},"albums":{"data":[{"id":"9","type":"albums"}]}}},
                      {"id":"9","type":"albums","attributes":{"title":"Whiskey Rain","releaseDate":"2023-01-01"},
                       "relationships":{"artists":{"data":[{"id":"7","type":"artists"}]},"coverArt":{"data":[{"id":"c","type":"artworks"}]}}},
                      {"id":"7","type":"artists","attributes":{"name":"Lauren Watkins"}},
                      {"id":"c","type":"artworks","attributes":{"files":[{"href":"https://img/640.jpg","meta":{"width":640}}]}}]}""",
            ),
        )
        val found = client().search("whiskey rain", country = "US")
        assertEquals(listOf("Lauren Watkins"), found.tracks.single().artists)
        assertEquals("Whiskey Rain", found.tracks.single().album)
        assertEquals("https://img/640.jpg", found.albums.single().cover)

        server.takeRequest() // sign-in
        val search = server.takeRequest().requestUrl!!
        // The words go in filter[query] now, not in the path.
        assertEquals(listOf("v2", "searchResults"), search.pathSegments)
        assertEquals("whiskey rain", search.queryParameter("filter[query]"))
        assertEquals("US", search.queryParameter("countryCode"))
        assertEquals(
            "tracks,albums,artists,tracks.artists,tracks.albums,albums.artists,albums.coverArt,artists.profileArt",
            search.queryParameter("include"),
        )
        assertNull(search.queryParameter("explicitFilter"))
        // Nothing more to ask for.
        assertEquals(2, server.requestCount)
    }

    @Test
    fun searchFallsBackWhenTidalWontNest() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"access_token":"t"}"""))
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"errors":[{"detail":"Invalid include"}]}"""))
        server.enqueue(
            MockResponse().setBody(
                """{"data":[{"id":"q","type":"searchResults","relationships":{"tracks":{"data":[{"id":"1","type":"tracks"}]}}}],
                    "included":[{"id":"1","type":"tracks","attributes":{"title":"Hero"}}]}""",
            ),
        )
        // The song's artists, asked for after.
        server.enqueue(
            MockResponse().setBody(
                """{"data":[{"id":"1","type":"tracks","attributes":{"title":"Hero"},
                     "relationships":{"artists":{"data":[{"id":"7","type":"artists"}]}}}],
                    "included":[{"id":"7","type":"artists","attributes":{"name":"Skillet"}}]}""",
            ),
        )
        val found = client().search("hero", country = "US")
        assertEquals(listOf("Skillet"), found.tracks.single().artists)
        server.takeRequest()
        server.takeRequest()
        assertEquals("tracks,albums,artists", server.takeRequest().requestUrl!!.queryParameter("include"))
        val detail = server.takeRequest().requestUrl!!
        assertEquals(listOf("v2", "tracks"), detail.pathSegments)
        assertEquals(listOf("1"), detail.queryParameterValues("filter[id]"))
    }

    @Test
    fun aRefusedSearchSaysWhy() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"access_token":"t"}"""))
        // Turned down with everything, and again with just songs and albums.
        repeat(2) { server.enqueue(MockResponse().setResponseCode(400).setBody("""{"errors":[{"detail":"Bad countryCode"}]}""")) }
        val e = runCatching { client().search("x y z") }.exceptionOrNull()
        assertEquals("TIDAL's search answered HTTP 400: Bad countryCode", e?.message)
    }

    @Test
    fun newMusicPlaylistsPutTidalsOwnFirst() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"access_token":"t"}"""))
        server.enqueue(
            MockResponse().setBody(
                """{"data":[{"id":"q","type":"searchResults","relationships":{"playlists":{"data":[
                      {"id":"mine","type":"playlists"},{"id":"waves","type":"playlists"},{"id":"hidden","type":"playlists"}]}}}],
                    "included":[
                      {"id":"mine","type":"playlists","attributes":{"name":"My new country","playlistType":"USER","accessType":"PUBLIC"}},
                      {"id":"hidden","type":"playlists","attributes":{"name":"Secret","playlistType":"USER","accessType":"UNLISTED"}},
                      {"id":"waves","type":"playlists","attributes":{"name":"Country Waves: Best New Tracks","description":"New country",
                        "playlistType":"EDITORIAL","accessType":"PUBLIC","lastModifiedAt":"2026-12-18T10:00:00Z"},
                       "relationships":{"coverArt":{"data":[{"id":"c","type":"artworks"}]}}},
                      {"id":"c","type":"artworks","attributes":{"files":[{"href":"https://img/640.jpg","meta":{"width":640}}]}}]}""",
            ),
        )
        val found = client().searchPlaylists("new country", country = "US")
        assertEquals(listOf("waves", "mine"), found.map { it.id })
        assertEquals("https://img/640.jpg", found[0].cover)
        assertEquals("2026-12-18", found[0].updated)
        assertEquals(true, found[0].byTidal)
        server.takeRequest()
        val asked = server.takeRequest().requestUrl!!
        assertEquals("new country", asked.queryParameter("filter[query]"))
        assertEquals("playlists,playlists.coverArt", asked.queryParameter("include"))
    }

    @Test
    fun searchFindsArtistsWithTheirPictures() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"access_token":"t"}"""))
        server.enqueue(
            MockResponse().setBody(
                """{"data":[{"id":"q","type":"searchResults","relationships":{"artists":{"data":[{"id":"7","type":"artists"}]}}}],
                    "included":[{"id":"7","type":"artists","attributes":{"name":"Eisbrecher"},
                                 "relationships":{"profileArt":{"data":[{"id":"p","type":"artworks"}]}}},
                                {"id":"p","type":"artworks","attributes":{"files":[{"href":"https://img/ar.jpg","meta":{"width":480}}]}}]}""",
            ),
        )
        val found = client().search("eisbrecher", country = "US")
        assertEquals(listOf(app.navimuse.net.TidalArtist("7", "Eisbrecher", "https://img/ar.jpg")), found.artists)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun anArtistsAlbumsComeNewestFirstWithCovers() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"access_token":"t"}"""))
        // Page one: two albums, one without a cover; a link to page two.
        server.enqueue(
            MockResponse().setBody(
                """{"data":[{"id":"a1","type":"albums"},{"id":"a2","type":"albums"}],
                    "links":{"next":"/v2/artists/7/relationships/albums?countryCode=US&page%5Bcursor%5D=x"},
                    "included":[
                      {"id":"a1","type":"albums","attributes":{"title":"Old","releaseDate":"2006-01-01","type":"ALBUM"},
                       "relationships":{"coverArt":{"data":[{"id":"c1","type":"artworks"}]}}},
                      {"id":"c1","type":"artworks","attributes":{"files":[{"href":"https://img/1.jpg","meta":{"width":640}}]}},
                      {"id":"a2","type":"albums","attributes":{"title":"New","releaseDate":"2024-05-01","type":"SINGLE"}}]}""",
            ),
        )
        // Page two.
        server.enqueue(
            MockResponse().setBody(
                """{"data":[{"id":"a3","type":"albums"}],"links":{},
                    "included":[{"id":"a3","type":"albums","attributes":{"title":"Middle","releaseDate":"2015-01-01"},
                       "relationships":{"coverArt":{"data":[{"id":"c3","type":"artworks"}]}}},
                      {"id":"c3","type":"artworks","attributes":{"files":[{"href":"https://img/3.jpg","meta":{"width":640}}]}}]}""",
            ),
        )
        // The missing cover, asked for after.
        server.enqueue(
            MockResponse().setBody(
                """{"data":[{"id":"a2","type":"albums","attributes":{"title":"New","releaseDate":"2024-05-01","type":"SINGLE"},
                     "relationships":{"coverArt":{"data":[{"id":"c2","type":"artworks"}]}}}],
                    "included":[{"id":"c2","type":"artworks","attributes":{"files":[{"href":"https://img/2.jpg","meta":{"width":640}}]}}]}""",
            ),
        )
        val albums = client().artistAlbums("7", "Eisbrecher", country = "US")
        assertEquals(listOf("New", "Middle", "Old"), albums.map { it.title })
        assertEquals(listOf("https://img/2.jpg", "https://img/3.jpg", "https://img/1.jpg"), albums.map { it.cover })
        assertEquals("SINGLE", albums.first().kind)
        // TIDAL left the artists out: the one asked about stands in.
        assertEquals(listOf("Eisbrecher"), albums.last().artists)
        server.takeRequest()
        val first = server.takeRequest().requestUrl!!
        assertEquals(listOf("v2", "artists", "7", "relationships", "albums"), first.pathSegments)
        assertEquals("albums,albums.coverArt", first.queryParameter("include"))
        assertEquals("x", server.takeRequest().requestUrl!!.queryParameter("page[cursor]"))
        assertEquals(listOf("a2"), server.takeRequest().requestUrl!!.queryParameterValues("filter[id]"))
    }

    @Test
    fun aSongsRadioIsReadFromItsMix() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"access_token":"t"}"""))
        // The radio: a mix (a playlist), named.
        server.enqueue(
            MockResponse().setBody(
                """{"data":[{"id":"mix1","type":"playlists"}],
                    "included":[{"id":"mix1","type":"playlists","attributes":{"name":"Whiskey Rain Radio"}}]}""",
            ),
        )
        // Its songs.
        server.enqueue(
            MockResponse().setBody(
                """{"data":[{"id":"1","type":"tracks"},{"id":"2","type":"tracks"}],
                    "included":[{"id":"1","type":"tracks","attributes":{"title":"Whiskey Rain"}},
                                {"id":"2","type":"tracks","attributes":{"title":"Rum"}}]}""",
            ),
        )
        // Their artists.
        server.enqueue(
            MockResponse().setBody(
                """{"data":[{"id":"1","type":"tracks","attributes":{"title":"Whiskey Rain"},"relationships":{"artists":{"data":[{"id":"a","type":"artists"}]}}}],
                    "included":[{"id":"a","type":"artists","attributes":{"name":"Lauren Watkins"}}]}""",
            ),
        )
        val radio = client().read(app.navimuse.net.TidalLink.TrackRadio("1"), country = "US")
        assertEquals("Whiskey Rain Radio", radio.name)
        assertEquals(listOf("Whiskey Rain", "Rum"), radio.tracks.map { it.title })
        assertEquals(listOf("Lauren Watkins"), radio.tracks.first().artists)
        server.takeRequest()
        assertEquals(listOf("v2", "tracks", "1", "relationships", "radio"), server.takeRequest().requestUrl!!.pathSegments)
        assertEquals(listOf("v2", "playlists", "mix1", "relationships", "items"), server.takeRequest().requestUrl!!.pathSegments)
    }

    @Test
    fun anArtistsRadioCanListItsSongsDirectly() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"access_token":"t"}"""))
        server.enqueue(
            MockResponse().setBody(
                """{"data":[{"id":"9","type":"tracks"}],
                    "included":[{"id":"9","type":"tracks","attributes":{"title":"Hero"}}]}""",
            ),
        )
        server.enqueue(MockResponse().setBody("""{"data":[]}""")) // artists of the songs
        server.enqueue(MockResponse().setBody("""{"data":{"id":"3529","type":"artists","attributes":{"name":"Skillet"}}}"""))
        val radio = client().read(app.navimuse.net.TidalLink.ArtistRadio("3529"), country = "US")
        assertEquals("Skillet radio", radio.name)
        assertEquals(listOf("Hero"), radio.tracks.map { it.title })
    }

    @Test
    fun anAlbumIsNamedAfterItselfAndItsArtist() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"access_token":"t"}"""))
        server.enqueue(
            MockResponse().setBody(
                """{"data":{"id":"5","type":"albums","attributes":{"title":"Sturmfahrt"},
                     "relationships":{"artists":{"data":[{"id":"a","type":"artists"}]}}},
                    "included":[{"id":"a","type":"artists","attributes":{"name":"Eisbrecher"}}]}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"data":[{"id":"1","type":"tracks"},{"id":"v","type":"videos"}],
                    "included":[{"id":"1","type":"tracks","attributes":{"title":"Was ist hier los?"}}]}""",
            ),
        )
        server.enqueue(MockResponse().setBody("""{"data":[]}"""))
        val album = client().read(app.navimuse.net.TidalLink.Album("5"), country = "US")
        assertEquals("Sturmfahrt – Eisbrecher", album.name)
        // Videos are left out.
        assertEquals(listOf("Was ist hier los?"), album.tracks.map { it.title })
    }
}
