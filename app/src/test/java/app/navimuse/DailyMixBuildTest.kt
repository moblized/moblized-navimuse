package app.navimuse

import app.navimuse.mixes.DailyMixes
import app.navimuse.mixes.DailyMixes.MixArtist
import app.navimuse.mixes.DailyMixes.Options
import app.navimuse.mixes.DailyMixes.Saved
import app.navimuse.mixes.HiddenInMixes
import app.navimuse.net.Album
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** A Daily Mix made against a pretend Navidrome: songs you know, new ones, hidden ones and yesterday's. */
class DailyMixBuildTest {
    private val server = MockWebServer()
    private val me = "build-test@nas"
    private val key = "dm:ar-h"

    /** HARDY's album: k1–k5 played (k1 most), k6–k8 never. */
    private val plays = mapOf("k1" to 50, "k2" to 30, "k3" to 20, "k4" to 10, "k5" to 5, "k6" to 0, "k7" to 0, "k8" to 0)

    private fun songJson(id: String, artist: String = "Other", artistId: String = "ar-o", plays: Int = 0) =
        """{"id":"$id","title":"Song $id","artist":"$artist","artistId":"$artistId","album":"Album","albumId":"al-x","duration":200,"playCount":$plays}"""

    private fun ok(key: String, body: String) =
        MockResponse().setBody("""{"subsonic-response":{"status":"ok","version":"1.16.1","$key":$body}}""")

    @Before
    fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                return when (url.pathSegments.last()) {
                    "getAlbum" -> ok(
                        "album",
                        """{"id":"al-1","name":"One","artist":"HARDY","song":[${plays.entries.joinToString(",") { (id, n) -> songJson(id, "HARDY", "ar-h", n) }}]}""",
                    )
                    // Songs that sound like it: n1–n20, by other artists.
                    "getSimilarSongs" -> ok("similarSongs", """{"song":[${(1..20).joinToString(",") { songJson("n$it") }},${songJson("metal").replace("{", "{\"genre\":\"Metal\",")}]}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
    }

    @After
    fun stop() {
        server.shutdown()
        HiddenInMixes.forget(me)
    }

    private fun api() = SubsonicClient(ServerLogin(server.url("/").toString(), "me", "pw", "salt"), OkHttpClient())

    private val plan = Saved(
        Album("al-1", "One", "HARDY", "ar-h", null, 8, 1600, 2024, "Country", false),
        emptyList(),
        key = key,
        artists = listOf(MixArtist("ar-h", "ar-h", "HARDY")),
        albums = listOf("al-1"),
        label = "Country",
    )

    private fun known(s: Song) = s.id.startsWith("k")

    @Test
    fun halfYouKnowHalfNewSpreadBetween() = runBlocking {
        val mix = DailyMixes.build(api(), plan, Options(size = 10, familiar = 50), favourites = emptyList(), forAccount = me)
        val songs = mix.songs
        assertEquals(10, songs.size)
        // Known, new, known, new…: it starts with one you know.
        assertEquals(listOf(true, false, true, false, true, false, true, false, true, false), songs.map(::known))
        // Songs you know are ones you've played; never played ones aren't "known".
        assertEquals(setOf("k1", "k2", "k3", "k4", "k5"), songs.filter(::known).map { it.id }.toSet())
        assertEquals(key, mix.key)
        assertEquals(10, songs.map { it.id }.toSet().size)
    }

    @Test
    fun yourFavouritesByItsArtistsAreSongsYouKnow() = runBlocking {
        val favourite = Song("fav", "Favourite", "HARDY", "ar-h", "Other album", "al-9", null, 200, 1, 1, 2024, "flac", 900, true)
        val someoneElse = Song("not", "Not theirs", "Adele", "ar-a", "25", "al-8", null, 200, 1, 1, 2015, "flac", 900, true)
        val mix = DailyMixes.build(api(), plan, Options(size = 20, familiar = 100), listOf(favourite, someoneElse), forAccount = me)
        val ids = mix.songs.map { it.id }.toSet()
        assertTrue("fav" in ids)
        assertTrue("not" !in ids)
        // Only 6 you know: the rest are new ones instead.
        assertEquals(20, mix.songs.size)
    }

    @Test
    fun aHiddenSongNeverComesBack() = runBlocking {
        HiddenInMixes.hide(me, key, "k1")
        HiddenInMixes.hide(me, key, "n1")
        repeat(5) {
            val ids = DailyMixes.build(api(), plan, Options(size = 10, familiar = 50), emptyList(), forAccount = me).songs.map { it.id }
            assertTrue(ids.toString(), "k1" !in ids && "n1" !in ids)
        }
    }

    @Test
    fun partOfYesterdaysMixStays() = runBlocking {
        // Yesterday: two you know and eight others (y1–y8).
        val yesterday = plan.copy(
            songs = listOf("k1", "k2").map { Song(it, it, "HARDY", "ar-h", "One", "al-1", null, 200, 1, 1, 2024, "flac", 900, false) } +
                (1..8).map { Song("y$it", "y$it", "Other", "ar-o", "Two", "al-2", null, 200, 1, 1, 2024, "flac", 900, false) },
        )
        val mix = DailyMixes.build(api(), plan, Options(size = 10, familiar = 50, change = 50), emptyList(), old = yesterday, forAccount = me)
        assertEquals(10, mix.songs.size)
        // Half of yesterday's stay: of 5 kept, at most 2 were ones you know, so 3 to 5 of the others.
        assertTrue(mix.songs.count { it.id.startsWith("y") } in 3..5)
        // Everything changing: none of the others stay.
        val all = DailyMixes.build(api(), plan, Options(size = 10, familiar = 50, change = 100), emptyList(), old = yesterday, forAccount = me)
        assertEquals(0, all.songs.count { it.id.startsWith("y") })
    }

    @Test
    fun aSongOfAnotherKindOfMusicStaysOut() = runBlocking {
        // The server says a metal song sounds like this country mix.
        repeat(5) {
            val mix = DailyMixes.build(api(), plan, Options(size = 40, familiar = 0), emptyList(), forAccount = me)
            assertTrue(mix.songs.none { it.id == "metal" })
        }
    }
}
