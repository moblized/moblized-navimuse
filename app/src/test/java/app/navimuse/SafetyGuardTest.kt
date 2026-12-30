package app.navimuse

import app.navimuse.net.BlockedRequestException
import app.navimuse.net.PlaylistNames
import app.navimuse.net.SafetyGuard
import app.navimuse.net.ServerLogin
import app.navimuse.net.SubsonicClient
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The app's core promise: nothing that can delete or overwrite ever leaves the phone. */
class SafetyGuardTest {
    private fun blocked(method: String, vararg params: Pair<String, String>): Boolean = try {
        SafetyGuard.check(method, params.toList())
        false
    } catch (e: BlockedRequestException) {
        true
    }

    @Test
    fun everyDeleteIsBlocked() {
        val deletes = listOf(
            "deletePlaylist", "deleteShare", "deleteBookmark", "deleteInternetRadioStation",
            "deletePodcastChannel", "deletePodcastEpisode", "deleteUser",
        )
        deletes.forEach { assertTrue("$it must be blocked", blocked(it, "id" to "1")) }
        assertTrue(blocked("deletePlaylist.view", "id" to "1"))
    }

    @Test
    fun otherChangingRequestsAreBlocked() {
        listOf(
            "savePlayQueue", "savePlayQueueByIndex", "createShare", "updateShare", "createUser",
            "updateUser", "changePassword", "jukeboxControl", "createInternetRadioStation", "updateInternetRadioStation",
            "refreshPodcasts", "createPodcastChannel", "downloadPodcastEpisode", "createBookmark", "setRating",
            "download", "somethingNew",
        ).forEach { assertTrue("$it must be blocked", blocked(it)) }
    }

    @Test
    fun onlyAQuickScan() {
        assertFalse(blocked("startScan"))
        assertFalse(blocked("startScan", "fullScan" to "false"))
        assertTrue(blocked("startScan", "fullScan" to "true"))
    }

    private fun nativeBlocked(method: String, path: String) = try {
        SafetyGuard.checkNavidromeNative(method, path)
        false
    } catch (e: BlockedRequestException) {
        true
    }

    @Test
    fun navidromesOwnApiOnlySignsInAndReadsASong() {
        assertFalse(nativeBlocked("POST", "/auth/login"))
        assertFalse(nativeBlocked("POST", "/music/auth/login"))
        assertFalse(nativeBlocked("GET", "/api/song/a1B2-c3_d4"))
        assertFalse(nativeBlocked("GET", "/navidrome/api/song/abc?x=1"))
        assertTrue(nativeBlocked("DELETE", "/api/song/abc"))
        assertTrue(nativeBlocked("DELETE", "/api/missing"))
        assertTrue(nativeBlocked("PUT", "/api/song/abc"))
        assertFalse("reading the list of accounts", nativeBlocked("GET", "/api/user"))
        assertTrue(nativeBlocked("DELETE", "/api/user"))
        assertTrue(nativeBlocked("PUT", "/api/user"))
        assertTrue(nativeBlocked("GET", "/api/song/../user"))
        assertTrue(nativeBlocked("POST", "/api/playlist"))
    }

    @Test
    fun anAccountIsOnlyCreatedRightAfterYouConfirm() {
        SafetyGuard.withdrawAccountCreate()
        assertFalse(nativeBlocked("GET", "/api/library"))
        assertTrue("no confirmation", nativeBlocked("POST", "/api/user"))
        SafetyGuard.permitAccountCreate()
        assertFalse(nativeBlocked("POST", "/navidrome/api/user"))
        assertTrue("one confirmation, one account", nativeBlocked("POST", "/api/user"))
        SafetyGuard.permitAccountCreate(now = 0L)
        assertTrue("confirmed too long ago", nativeBlocked("POST", "/api/user"))
    }

    @Test
    fun onlyTheNewAccountIsGivenItsLibraries() {
        SafetyGuard.withdrawAccountCreate()
        assertTrue(nativeBlocked("PUT", "/api/user/abc/library"))
        SafetyGuard.permitLibraryGrant("abc")
        assertTrue("another account's libraries never change", nativeBlocked("PUT", "/api/user/someone/library"))
        assertFalse(nativeBlocked("PUT", "/api/user/abc/library"))
        assertTrue("once", nativeBlocked("PUT", "/api/user/abc/library"))
        SafetyGuard.permitLibraryGrant("abc")
        assertTrue(nativeBlocked("PUT", "/api/user/abc"))
        assertTrue(nativeBlocked("DELETE", "/api/user/abc"))
        assertTrue(nativeBlocked("GET", "/api/user/abc"))
        assertTrue(nativeBlocked("PUT", "/api/user/../user/abc/library"))
        assertTrue(nativeBlocked("POST", "/api/library"))
        assertTrue(nativeBlocked("DELETE", "/api/library/1"))
        SafetyGuard.withdrawAccountCreate()
    }

    private fun moveBlocked(from: String, to: String) = try {
        SafetyGuard.checkMove(from, to)
        false
    } catch (e: BlockedRequestException) {
        true
    }

    @Test
    fun filesOnlyMoveIntoTheTrashAndBack() {
        val song = "Saliva/Every Twenty Years/03 - Your Disease.flac"
        assertFalse(moveBlocked(song, "_Trash/$song"))
        assertFalse(moveBlocked("_Trash/$song", song))
        // Anywhere else, or a different place inside the Trash: no.
        assertTrue(moveBlocked(song, "Saliva/Other/03.flac"))
        assertTrue(moveBlocked(song, "_Trash/elsewhere.flac"))
        assertTrue(moveBlocked("_Trash/$song", "Saliva/x.flac"))
        assertTrue(moveBlocked(song, "_Trash/../$song"))
        assertTrue(moveBlocked("../$song", "_Trash/../$song"))
        assertTrue(moveBlocked("", "_Trash/"))
        assertTrue(moveBlocked("_Trash/$song", "_Trash/$song"))
    }

    private fun purgeBlocked(path: String, trashedAt: Long, now: Long) = try {
        SafetyGuard.checkPurge(path, trashedAt, now)
        false
    } catch (e: BlockedRequestException) {
        true
    }

    @Test
    fun onlySongsThirtyDaysInTheTrashAreDeleted() {
        val day = 24L * 60 * 60 * 1000
        val now = 100 * day
        val inTrash = "_Trash/Saliva/Every Twenty Years/03.flac"
        assertFalse(purgeBlocked(inTrash, now - 30 * day, now))
        assertFalse(purgeBlocked(inTrash, now - 45 * day, now))
        // Too soon, unknown time, or a time in the future: kept.
        assertTrue(purgeBlocked(inTrash, now - 29 * day, now))
        assertTrue(purgeBlocked(inTrash, 0, now))
        assertTrue(purgeBlocked(inTrash, now + day, now))
        // Never anything outside the Trash, the Trash itself, or its own files.
        assertTrue(purgeBlocked("Saliva/Every Twenty Years/03.flac", now - 60 * day, now))
        assertTrue(purgeBlocked("_Trash", now - 60 * day, now))
        assertTrue(purgeBlocked("_Trash/../Saliva/03.flac", now - 60 * day, now))
        assertTrue(purgeBlocked("_Trash/.ndignore", now - 60 * day, now))
        assertTrue(purgeBlocked("_Trash/${SafetyGuard.TRASH_LOG}", now - 60 * day, now))
    }

    @Test
    fun theOnlyFilesWrittenAreTheTrashsOwn() {
        fun writeBlocked(p: String) = try {
            SafetyGuard.checkTrashWrite(p)
            false
        } catch (e: BlockedRequestException) {
            true
        }
        assertFalse(writeBlocked("_Trash/${SafetyGuard.TRASH_LOG}"))
        assertFalse(writeBlocked("_Trash/.ndignore"))
        assertTrue(writeBlocked("Saliva/03.flac"))
        assertTrue(writeBlocked("_Trash/Saliva/03.flac"))
        assertTrue(writeBlocked(".ndignore"))
    }

    @Test
    fun readingIsAllowed() {
        listOf(
            "ping", "getAlbum", "getAlbumList2", "search3", "getPlaylists", "getPlaylist", "stream", "getCoverArt",
            "getSimilarSongs", "getSimilarSongs2", "getSonicSimilarTracks", "findSonicPath", "getStarred2", "getSong",
        ).forEach { assertFalse("$it should be allowed", blocked(it, "id" to "1")) }
    }

    @Test
    fun createPlaylistCanOnlyMakeNewOnes() {
        assertFalse(blocked("createPlaylist", "name" to "Road trip", "songId" to "a", "songId" to "b"))
        // playlistId turns createPlaylist into "replace this playlist's songs"
        assertTrue(blocked("createPlaylist", "playlistId" to "p1", "songId" to "a"))
        assertTrue(blocked("createPlaylist", "name" to "x", "playlistId" to "p1"))
        assertTrue(blocked("createPlaylist", "songId" to "a"))
    }

    @Test
    fun createPlaylistRefusesNamesAudioMuseDeletes() {
        assertTrue(blocked("createPlaylist", "name" to "Chill_automatic"))
        assertTrue(blocked("createPlaylist", "name" to "Chill_AUTOMATIC "))
        assertFalse(blocked("createPlaylist", "name" to "Chill automatic mix"))
    }

    @Test
    fun updatePlaylistCanOnlyAddSongs() {
        assertFalse(blocked("updatePlaylist", "playlistId" to "p1", "songIdToAdd" to "a", "songIdToAdd" to "b"))
        assertTrue(blocked("updatePlaylist", "playlistId" to "p1", "songIndexToRemove" to "0"))
        assertTrue(blocked("updatePlaylist", "playlistId" to "p1", "songIdToAdd" to "a", "songIndexToRemove" to "3"))
        assertTrue(blocked("updatePlaylist", "playlistId" to "p1", "name" to "x_automatic"))
        assertTrue(blocked("updatePlaylist", "playlistId" to "p1", "public" to "false"))
        assertTrue(blocked("updatePlaylist", "songIdToAdd" to "a"))
    }

    @Test
    fun audioMuseOnlyGetsSearches() {
        SafetyGuard.checkAudioMuse("POST", "/api/clap/search")
        SafetyGuard.checkAudioMuse("GET", "/api/search_tracks?search_query=a")
        listOf(
            "POST" to "/api/cleaning/start",
            "POST" to "/api/clustering/start",
            "POST" to "/api/analysis/start",
            "DELETE" to "/api/servers/1",
            "DELETE" to "/api/anchors/2",
            "POST" to "/api/create_playlist",
            "GET" to "/api/clap/search",
            "POST" to "/api/backup/restore",
        ).forEach { (m, p) ->
            try {
                SafetyGuard.checkAudioMuse(m, p)
                fail("$m $p must be blocked")
            } catch (e: BlockedRequestException) {
                // expected
            }
        }
    }

    @Test
    fun clientRefusesBeforeAnythingIsSent(): Unit = runBlocking {
        val seen = mutableListOf<String>()
        // Port 9 on localhost: if anything were sent, it would fail with a connection error instead.
        val client = SubsonicClient(
            ServerLogin("http://127.0.0.1:9", "me", "secret", "salt"),
            OkHttpClient(),
        ) { seen += it.request }
        try {
            client.call("deletePlaylist", listOf("id" to "p1"))
            fail("deletePlaylist must be refused")
        } catch (e: BlockedRequestException) {
            assertEquals(listOf("deletePlaylist"), seen)
        }
    }

    @Test
    fun linksNeverContainThePassword() {
        val client = SubsonicClient(ServerLogin("http://nas:4533", "me", "hunter2", "abc123"), OkHttpClient())
        val url = client.streamUrl("song1", 0)
        assertFalse(url.contains("hunter2"))
        assertTrue(url.startsWith("http://nas:4533/rest/stream?"))
        assertTrue(url.contains("t="))
        assertTrue(url.contains("s=abc123"))
        // Same salt → same link, so album art can be cached.
        assertEquals(client.coverUrl("al-1"), client.coverUrl("al-1"))
    }

    @Test
    fun playlistNames() {
        assertTrue(PlaylistNames.isAudioMuseManaged("Rock_Fast_automatic"))
        assertFalse(PlaylistNames.isAudioMuseManaged("Rock Fast"))
        assertEquals("Rock_Fast", PlaylistNames.safe("Rock_Fast_automatic"))
        assertEquals("Mix", PlaylistNames.safe("Mix_automatic_automatic"))
        assertEquals("My mix", PlaylistNames.safe("_automatic"))
        assertEquals("Rock Fast", PlaylistNames.pretty("Rock_Fast_automatic"))
        assertEquals("Rock Fast (kept)", PlaylistNames.keptCopyName("Rock_Fast_automatic", listOf("Other")))
        assertEquals("Rock Fast (kept 2)", PlaylistNames.keptCopyName("Rock_Fast_automatic", listOf("Rock Fast (kept)")))
        assertFalse(PlaylistNames.isAudioMuseManaged(PlaylistNames.keptCopyName("A_automatic", emptyList())))
    }
}
