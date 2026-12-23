package app.navimuse

import app.navimuse.data.FollowedPlaylists
import app.navimuse.data.FollowedPlaylists.Follow
import app.navimuse.data.ImportFillIns
import app.navimuse.data.WantedSong
import app.navimuse.follow.PlaylistFollower
import app.navimuse.net.ServerLogin
import app.navimuse.net.SubsonicClient
import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** A playlist following one on TIDAL, against a pretend Navidrome. */
class PlaylistFollowerTest {
    private val server = MockWebServer()
    private val follow = Follow("pl", "Country Waves", "https://tidal.com/playlist/x", "me@nas")

    /** The library (title to id), and what's in the playlist. */
    private val library = linkedMapOf("Racin' to the Grave" to "s1", "Never Said Goodbye" to "s2")
    private val inPlaylist = arrayListOf("s1")

    private fun json(title: String, id: String) = """{"id":"$id","title":"$title","artist":"Hunter Root","duration":200}"""
    private fun ok(body: String) = MockResponse().setBody("""{"subsonic-response":{"status":"ok","version":"1.16.1"$body}}""")
    private fun wanted(title: String, id: String) = WantedSong(title, listOf("Hunter Root"), 200, tidalId = id)

    @Before
    fun start() {
        ImportFillIns.clear()
        FollowedPlaylists.put(follow)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                return when (url.pathSegments.last().removeSuffix(".view")) {
                    "getPlaylist" -> ok(""","playlist":{"id":"pl","name":"Country Waves","entry":[${inPlaylist.joinToString(",") { json("In it", it) }}]}""")
                    "search3" -> ok(""","searchResult3":{"song":[${library.entries.joinToString(",") { json(it.key, it.value) }}]}""")
                    "updatePlaylist" -> {
                        inPlaylist += url.queryParameterValues("songIdToAdd").filterNotNull()
                        ok("")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
    }

    @After
    fun stop() {
        server.shutdown()
        ImportFillIns.clear()
        FollowedPlaylists.remove("me@nas", "pl")
    }

    private fun check(songs: List<WantedSong>, send: (suspend (WantedSong) -> Unit)?) = runBlocking {
        val api = SubsonicClient(ServerLogin(server.url("/").toString(), "me", "pw", "salt"), OkHttpClient())
        PlaylistFollower.update(api, FollowedPlaylists.find("me@nas", "pl")!!, songs, plays = { true }, send = send)
    }

    private val tidal = listOf(wanted("Racin' to the Grave", "t1"), wanted("Never Said Goodbye", "t2"), wanted("Brand New", "t3"))

    @Test
    fun newSongsAreAddedOrDownloadedOnce() {
        val sent = ArrayList<String>()
        val r = check(tidal) { sent += it.tidalId!! }
        assertEquals(PlaylistFollower.Result(added = 1, sent = 1), r)
        assertEquals(listOf("s1", "s2"), inPlaylist)
        assertEquals(listOf("t3"), sent)
        // It joins this playlist when Tidarr has it.
        assertEquals("pl", ImportFillIns.all.value.single().playlistId)
        // Checked again: nothing new.
        assertEquals(PlaylistFollower.Result(), check(tidal) { sent += it.tidalId!! })
        assertEquals(1, sent.size)
        // Taken out of yours: it doesn't come back.
        inPlaylist.remove("s2")
        check(tidal) { sent += it.tidalId!! }
        assertEquals(listOf("s1"), inPlaylist)
    }

    @Test
    fun withoutTidarrAMissingSongIsLookedForAgain() {
        assertEquals(1, check(tidal, send = null).added)
        library["Brand New"] = "s3"
        assertEquals(1, check(tidal, send = null).added)
        assertEquals(listOf("s1", "s2", "s3"), inPlaylist)
    }

    @Test
    fun whenTidarrDoesntAnswerItsTriedNextTime() {
        val r = check(tidal) { throw IOException("no answer") }
        assertEquals(1, r.added)
        assertNotNull(r.problem)
        assertEquals(1, check(tidal) { }.sent)
    }

    @Test
    fun followsAreKept() {
        val list = listOf(follow.copy(seen = setOf("t1", "t2"), checkedAt = 5, problem = "x"), follow.copy(playlistId = "b"))
        assertEquals(list, FollowedPlaylists.fromJson(FollowedPlaylists.toJson(list)))
    }

    @Test
    fun onlyPlaylistsAndMixesCanBeFollowed() {
        assertTrue(PlaylistFollower.canFollow("https://tidal.com/browse/playlist/36ea71a8-445e-41a4-82ab-6628c581535d"))
        assertTrue(PlaylistFollower.canFollow("https://tidal.com/mix/0012345678abcdef"))
        assertFalse(PlaylistFollower.canFollow("https://tidal.com/album/12345"))
        assertFalse(PlaylistFollower.canFollow("https://tidal.com/track/12345"))
        assertFalse(PlaylistFollower.canFollow("hello"))
    }
}
