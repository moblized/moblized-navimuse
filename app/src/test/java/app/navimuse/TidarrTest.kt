package app.navimuse

import app.navimuse.net.Album
import app.navimuse.net.Song
import app.navimuse.net.TidalAlbum
import app.navimuse.net.TidalMatch
import app.navimuse.net.TidalParse
import app.navimuse.net.TidalTrack
import app.navimuse.net.TidarrApi
import app.navimuse.net.TidarrItem
import app.navimuse.net.TidarrStatus
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TidarrTest {
    @Test
    fun downloadsGoToTidarrsQueueAsTidalLinks() {
        val body = TidarrApi.saveBody(TidarrItem("251082404", TidarrItem.Kind.ALBUM, "Sturmfahrt", "Eisbrecher")).getJSONObject("item")
        assertEquals("251082404", body.getString("id"))
        assertEquals("https://listen.tidal.com/album/251082404", body.getString("url"))
        assertEquals("album", body.getString("type"))
        assertEquals("queue_download", body.getString("status"))
        assertEquals("Eisbrecher", body.getString("artist"))
        assertEquals("https://listen.tidal.com/track/77", TidarrItem("77", TidarrItem.Kind.TRACK, "x", "y").url)
    }

    @Test
    fun tidarrsQueueIsReadById() {
        val q = TidarrApi.queue(
            """{"total":4,"offset":0,"limit":null,"queue":[
                {"id":"1","status":"queue_download"},{"id":2,"status":"download"},
                {"id":"3","status":"processing"},{"id":"4","status":"finished"},{"id":"5","status":"error"}]}""",
        )
        assertEquals(
            mapOf(
                "1" to TidarrStatus.QUEUED, "2" to TidarrStatus.DOWNLOADING, "3" to TidarrStatus.PROCESSING,
                "4" to TidarrStatus.FINISHED, "5" to TidarrStatus.FAILED,
            ),
            q,
        )
        // Older Tidarrs answer with a bare list.
        assertEquals(mapOf("9" to TidarrStatus.FINISHED), TidarrApi.queue("""[{"id":"9","status":"finished"}]"""))
        assertEquals(emptyMap<String, TidarrStatus>(), TidarrApi.queue("nope"))
    }

    private fun song(title: String, artist: String) = Song("s", title, artist, null, "Album", null, null, 200, 1, 1, 2020, "flac", 900, false)

    @Test
    fun songsInTheLibraryAreRecognised() {
        val library = listOf(song("Was Ist Hier Los?", "Eisbrecher"), song("Herz aus Stein", "Megaherz"))
        assertTrue(TidalMatch.inLibrary(TidalTrack("1", "Was ist hier los", artists = listOf("Eisbrecher")), library))
        assertTrue(TidalMatch.inLibrary(TidalTrack("2", "Herz Aus Stein (Remastered 2011)", artists = listOf("Megaherz")), library))
        // Same title, someone else's song.
        assertFalse(TidalMatch.inLibrary(TidalTrack("3", "Herz aus Stein", artists = listOf("Rammstein")), library))
        assertFalse(TidalMatch.inLibrary(TidalTrack("4", "Sturmfahrt", artists = listOf("Eisbrecher")), library))
        val albums = listOf(Album("a", "Sturmfahrt", "Eisbrecher", null, null, 12, 2400, 2017, null, false))
        assertTrue(TidalMatch.inLibrary(TidalAlbum("9", "Sturmfahrt [Explicit]", listOf("Eisbrecher")), albums))
        assertFalse(TidalMatch.inLibrary(TidalAlbum("8", "Schicksalsmelodien", listOf("Eisbrecher")), albums))
    }

    @Test
    fun aTidalSearchIsReadInOrder() {
        val doc = JSONObject(
            """{"data":[{"id":"eisbrecher","type":"searchResults","relationships":{
                "tracks":{"data":[{"id":"t2","type":"tracks"},{"id":"t1","type":"tracks"}]},
                "albums":{"data":[{"id":"a1","type":"albums"}]}}}],
              "included":[
                {"id":"t1","type":"tracks","attributes":{"title":"Was ist hier los?","duration":"PT3M33S","mediaTags":["LOSSLESS"]}},
                {"id":"t2","type":"tracks","attributes":{"title":"Verrückt","duration":"PT4M1S","mediaTags":["LOSSLESS","HIRES_LOSSLESS"]}},
                {"id":"a1","type":"albums","attributes":{"title":"Sturmfahrt","releaseDate":"2017-08-18","numberOfItems":14}}]}""",
        )
        val (tracks, albums) = TidalParse.searchIds(doc)
        assertEquals(listOf("t2", "t1"), tracks)
        assertEquals(listOf("a1"), albums)
        val included = TidalParse.tracks(doc, includedOnly = true).associateBy { it.id }
        assertEquals(listOf("LOSSLESS", "HIRES_LOSSLESS"), included.getValue("t2").tags)
        assertEquals(213, included.getValue("t1").durationSec)
        val album = TidalParse.albums(doc, includedOnly = true).single()
        assertEquals(2017, album.year)
        assertEquals(14, album.trackCount)
    }

    @Test
    fun tidalDetailsBringArtistsAlbumsAndCovers() {
        val tracks = JSONObject(
            """{"data":[{"id":"t1","type":"tracks","attributes":{"title":"Was ist hier los?"},
                  "relationships":{"artists":{"data":[{"id":"ar1","type":"artists"}]},"albums":{"data":[{"id":"a1","type":"albums"}]}}}],
                "included":[{"id":"ar1","type":"artists","attributes":{"name":"Eisbrecher"}},
                            {"id":"a1","type":"albums","attributes":{"title":"Sturmfahrt"}}]}""",
        )
        val t = TidalParse.tracks(tracks).single()
        assertEquals(listOf("Eisbrecher"), t.artists)
        assertEquals("Sturmfahrt", t.album)

        val albums = JSONObject(
            """{"data":[{"id":"a1","type":"albums","attributes":{"title":"Sturmfahrt","mediaTags":["DOLBY_ATMOS"]},
                  "relationships":{"artists":{"data":[{"id":"ar1","type":"artists"}]},"coverArt":{"data":[{"id":"art1","type":"artworks"}]}}}],
                "included":[{"id":"ar1","type":"artists","attributes":{"name":"Eisbrecher"}},
                  {"id":"art1","type":"artworks","attributes":{"files":[
                    {"href":"https://resources.tidal.com/images/x/1280x1280.jpg","meta":{"width":1280,"height":1280}},
                    {"href":"https://resources.tidal.com/images/x/80x80.jpg","meta":{"width":80,"height":80}},
                    {"href":"https://resources.tidal.com/images/x/640x640.jpg","meta":{"width":640,"height":640}}]}}]}""",
        )
        val a = TidalParse.albums(albums).single()
        assertEquals(listOf("Eisbrecher"), a.artists)
        assertEquals("https://resources.tidal.com/images/x/640x640.jpg", a.cover)
        assertEquals(listOf("DOLBY_ATMOS"), a.tags)
        assertNull(TidalParse.coverLink(null))
    }

    @Test
    fun tidalErrorsSayWhy() {
        assertEquals(
            "Invalid value for explicitFilter",
            TidalParse.errorDetail("""{"errors":[{"status":"400","code":"VALUE_INVALID","detail":"Invalid value for explicitFilter"}]}"""),
        )
        assertNull(TidalParse.errorDetail("Bad Request"))
    }

    @Test
    fun onlyAlbumsYouDontHaveAreOffered() {
        val library = listOf(
            Album("l1", "Sturmfahrt", "Eisbrecher", null, null, 12, 2400, 2017, null, false),
            Album("l2", "Eiszeit (Deluxe)", "Eisbrecher", null, null, 12, 2400, 2010, null, false),
        )
        val tidal = listOf(
            TidalAlbum("1", "Sturmfahrt", listOf("Eisbrecher")),
            TidalAlbum("2", "Eiszeit", listOf("Eisbrecher")),
            TidalAlbum("3", "Liebe Macht Monster", listOf("Eisbrecher")),
            // The clean version of the same release: one of them is enough.
            TidalAlbum("4", "Liebe Macht Monster", listOf("Eisbrecher")),
        )
        assertEquals(listOf("3"), TidalMatch.missing(tidal, library).map { it.id })
    }

    @Test
    fun tidalsAiMarkIsRead() {
        assertTrue(TidarrApi.aiMade("""{"id":563252070,"title":"The House That Waited for Me","explicit":false,"ai":true}"""))
        assertFalse(TidarrApi.aiMade("""{"id":1,"title":"Real","ai":false}"""))
        assertFalse("no mark: not AI-made", TidarrApi.aiMade("""{"id":1,"title":"Older answer"}"""))
        // Not a song, album or artist at all: an error, so nothing is sent on a guess.
        assertTrue(runCatching { TidarrApi.aiMade("""{"status":404,"userMessage":"Not found"}""") }.isFailure)
        assertTrue(runCatching { TidarrApi.aiMade("<html>") }.isFailure)
        assertTrue(TidarrApi.anyAiMade("""{"items":[{"id":1,"ai":false},{"id":2,"ai":true}]}"""))
        assertTrue(TidarrApi.anyAiMade("""{"items":[{"item":{"id":2,"ai":true},"type":"track"}]}"""))
        assertFalse(TidarrApi.anyAiMade("""{"items":[{"id":1,"ai":false},{"id":3}]}"""))
        assertTrue(runCatching { TidarrApi.anyAiMade("{}") }.isFailure)
    }

    @Test
    fun theCountryComesFromTidarrsTidalAccount() {
        assertEquals("SE", TidarrApi.country("""{"noToken":false,"tiddl_config":{"auth":{"country_code":"se"}}}"""))
        assertEquals("US", TidarrApi.country("""{"tiddl_config":{"auth":{}}}"""))
        assertEquals("US", TidarrApi.country("""{"tiddl_config":{"auth":{"country_code":"EN-x"}}}"""))
        assertEquals("US", TidarrApi.country("nope"))
    }

    @Test
    fun whyTidarrFailedIsPutInPlainWords() {
        val esc = "\u001b"
        val atmos = TidarrApi.failure("${esc}[34mSkipping${esc}[0m ${esc}[90mSong${esc}[0m ${esc}[34mdue to Dolby Atmos filter${esc}[0m none")
        assertEquals(app.navimuse.net.TidarrFailure.Kind.ATMOS_ONLY, atmos.kind)
        val drm = TidarrApi.failure("1 validation error for TrackStream\nmanifestMimeType\n  Input should be ...")
        assertEquals(app.navimuse.net.TidarrFailure.Kind.PROTECTED, drm.kind)
        val pydantic = TidarrApi.failure("1 validation error for Track\naudioQuality\n  Input should be 'LOW'")
        assertEquals(app.navimuse.net.TidarrFailure.Kind.UNREADABLE, pydantic.kind)
        val api = TidarrApi.failure("${esc}[31mAPI Error:${esc}[0m Asset is not ready for playback, 404/4005 (Track: Song)")
        assertEquals("TIDAL said: Asset is not ready for playback, 404/4005.", api.reason)
        val error = TidarrApi.failure("${esc}[31mError:${esc}[0m [Errno 28] No space left on device (Track: Song, ID: 1)")
        assertEquals("Tidarr said: [Errno 28] No space left on device (Track: Song, ID: 1)", error.reason)
        assertEquals(app.navimuse.net.TidarrFailure.Kind.UNKNOWN, TidarrApi.failure("❌ [TIDDL] Tiddl process exited with code 0)").kind)
        assertEquals("abc", TidarrApi.outputOf("""{"id":"1","output":"abc"}"""))
        assertEquals("link", TidarrApi.plainText("${esc}]8;id=1;file:///x${esc}\\link${esc}]8;;${esc}\\"))
    }

    @Test
    fun dolbyAtmosOnlyIsKnownBeforeSending() {
        assertTrue(TidarrApi.facts("""{"id":1,"audioModes":["DOLBY_ATMOS"]}""").atmosOnly)
        assertFalse(TidarrApi.facts("""{"id":1,"audioModes":["STEREO","DOLBY_ATMOS"]}""").atmosOnly)
        assertFalse(TidarrApi.facts("""{"id":1}""").atmosOnly)
        assertTrue(TidarrApi.facts("""{"id":1,"ai":true}""").aiMade)
    }

    @Test
    fun tidarrsTidalSignInIsRead() {
        val signedIn = TidarrApi.session("""{"noToken":false,"tiddl_config":{"auth":{"token":"t","expires_at":1800000000}}}""")
        assertTrue(signedIn.signedIn)
        assertEquals(1800000000L, signedIn.expiresAt)
        assertFalse(TidarrApi.session("""{"noToken":true}""").signedIn)
        assertFalse("an old Tidarr without noToken, and no token", TidarrApi.session("""{"tiddl_config":{"auth":{}}}""").signedIn)
        assertFalse(TidarrApi.session("nope").signedIn)
    }

    @Test
    fun aTidalRefusalIsToldApart() {
        val none = TidarrApi.signInProblem("""{"status":401,"userMessage":"Authentication required. Please log in to Tidal."}""", null)
        assertEquals("Tidarr isn't signed in to TIDAL.", (none as app.navimuse.net.TidalSignInNeeded).reason)
        val old = TidarrApi.signInProblem("""{"status":401,"subStatus":11003,"userMessage":"The token has expired."}""", TidarrApi.Session(true, 100), now = 200)
        assertEquals("Tidarr's TIDAL sign-in ran out and couldn't be renewed.", (old as app.navimuse.net.TidalSignInNeeded).reason)
        val revoked = TidarrApi.signInProblem("""{"status":401,"subStatus":11002,"userMessage":"Token is invalid."}""", TidarrApi.Session(true, 300), now = 200)
        assertEquals("TIDAL stopped taking Tidarr's sign-in (\"Token is invalid\").", (revoked as app.navimuse.net.TidalSignInNeeded).reason)
        val proxy = TidarrApi.signInProblem("<html>401 Authorization Required</html>", TidarrApi.Session(true, 300), now = 200)
        assertFalse(proxy is app.navimuse.net.TidalSignInNeeded)
    }

    @Test
    fun theTidalSignInLinkIsFound() {
        assertEquals("https://link.tidal.com/ABCDE", TidarrApi.signInLink("Go to 'https://link.tidal.com/ABCDE' and complete authentication!"))
        assertNull(TidarrApi.signInLink("Authenticating... time left: 4:59"))
    }

    @Test
    fun aSignInCutOffSaysWhy() {
        val remote = TidarrApi.cutOff(linked = true, seconds = 100, address = "https://tidarr.example.org")
        assertTrue(remote, remote.contains("cut after 100s"))
        assertTrue(remote.contains("home address"))
        val home = TidarrApi.cutOff(linked = true, seconds = 30, address = "http://192.168.0.26:8484")
        assertTrue(home, home.contains("straight away"))
        assertFalse(home.contains("home address"))
        assertTrue(TidarrApi.cutOff(linked = false, seconds = 1, address = "https://x.org").contains("before TIDAL gave a link"))
    }
}
