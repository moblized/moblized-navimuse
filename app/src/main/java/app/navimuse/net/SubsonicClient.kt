package app.navimuse.net

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

data class ServerLogin(
    /** Normalised base address, e.g. "http://192.168.1.5:4533". */
    val baseUrl: String,
    val username: String,
    val password: String,
    /** A salt saved once per install, used for album-art and stream links so they can be cached. */
    val mediaSalt: String,
)

/**
 * Talks to Navidrome over the Subsonic API. Every request — including stream and album-art
 * links — is checked by [SafetyGuard] first, so nothing that could delete or overwrite is ever sent.
 */
class SubsonicClient(
    val login: ServerLogin,
    private val http: OkHttpClient,
    /** Told about every request the guard refused (shown on the Safety screen). */
    private val onBlocked: (BlockedRequestException) -> Unit = {},
) {
    private val base: HttpUrl = login.baseUrl.toHttpUrl()

    private fun buildUrl(method: String, params: List<Pair<String, String>>, salt: String): HttpUrl {
        try {
            SafetyGuard.check(method, params)
        } catch (e: BlockedRequestException) {
            onBlocked(e)
            throw e
        }
        val b = base.newBuilder().addPathSegment("rest").addPathSegment(method)
        b.addQueryParameter("u", login.username)
        b.addQueryParameter("t", SubsonicAuth.md5Hex(login.password + salt))
        b.addQueryParameter("s", salt)
        b.addQueryParameter("v", API_VERSION)
        b.addQueryParameter("c", CLIENT_NAME)
        b.addQueryParameter("f", "json")
        params.forEach { (k, v) -> b.addQueryParameter(k, v) }
        return b.build()
    }

    /** Runs a request and returns its "subsonic-response" object. */
    suspend fun call(method: String, params: List<Pair<String, String>> = emptyList()): JSONObject =
        withContext(Dispatchers.IO) {
            val url = buildUrl(method, params, SubsonicAuth.newSalt())
            val request = Request.Builder().url(url).get().build()
            http.newCall(request).execute().use { r ->
                val body = r.body?.string().orEmpty()
                if (r.code == 404 && (method == "getSonicSimilarTracks" || method == "findSonicPath")) {
                    throw SubsonicException(404, "Sonic similarity isn't turned on in Navidrome (the AudioMuse-AI plugin isn't active).")
                }
                if (!r.isSuccessful && !body.trimStart().startsWith("{")) {
                    throw IOException("The server answered ${r.code}${r.message.takeIf { it.isNotBlank() }?.let { " $it" } ?: ""}.")
                }
                try {
                    Parse.envelope(body)
                } catch (e: org.json.JSONException) {
                    throw SubsonicException(0, "That address answered, but not like a Navidrome server. Check the address (and port).")
                }
            }
        }

    // --- links for the player and images (same guard, stable salt so they can be cached) -------

    /**
     * A song's stream: 0 = the original file, above 0 = converted at that bitrate in the server's
     * usual format, below 0 = converted to MP3 at that bitrate (for songs the phone couldn't play).
     */
    fun streamUrl(songId: String, maxBitRateKbps: Int): String {
        val p = buildList {
            add("id" to songId)
            if (maxBitRateKbps != 0) {
                if (maxBitRateKbps < 0) add("format" to "mp3")
                add("maxBitRate" to kotlin.math.abs(maxBitRateKbps).toString())
                // Lets the player seek inside converted streams.
                add("estimateContentLength" to "true")
            } else {
                add("format" to "raw")
            }
        }
        return buildUrl("stream", p, login.mediaSalt).toString()
    }

    /**
     * The first (or last) [bytes] of a song's original file, to look for Dolby audio inside.
     * Empty when the server can't send just part of the file from the end.
     */
    suspend fun peek(songId: String, fromEnd: Boolean, bytes: Int = 512 * 1024): ByteArray = withContext(Dispatchers.IO) {
        val range = if (fromEnd) "bytes=-$bytes" else "bytes=0-${bytes - 1}"
        val request = Request.Builder().url(streamUrl(songId, 0)).header("Range", range).get().build()
        http.newCall(request).execute().use { r ->
            if (!r.isSuccessful) throw IOException("The server answered ${r.code}.")
            if (fromEnd && r.code != 206) return@use ByteArray(0)
            val source = r.body?.source() ?: return@use ByteArray(0)
            source.request(bytes.toLong())
            val buffer = source.buffer
            buffer.readByteArray(minOf(buffer.size, bytes.toLong()))
        }
    }

    fun coverUrl(coverArtId: String?, size: Int = 600): String? {
        if (coverArtId.isNullOrBlank()) return null
        val px = coverSize(size)
        return buildUrl("getCoverArt", listOf("id" to coverArtId, "size" to px.toString()), login.mediaSalt).toString()
    }


    // --- reading -------------------------------------------------------------------------------

    suspend fun serverInfo(): ServerInfo {
        val ping = call("ping")
        val ext = runCatching { call("getOpenSubsonicExtensions") }.getOrNull()
        return Parse.serverInfo(ping, ext)
    }

    suspend fun albumList(type: AlbumListType, size: Int = 30, offset: Int = 0): List<Album> =
        Parse.albumList(call("getAlbumList2", listOf("type" to type.apiValue, "size" to size.toString(), "offset" to offset.toString())))

    suspend fun album(id: String): AlbumDetail = Parse.albumDetail(call("getAlbum", listOf("id" to id)))

    suspend fun artists(): List<Artist> = Parse.artistIndex(call("getArtists"))

    suspend fun artist(id: String): ArtistDetail = Parse.artistDetail(call("getArtist", listOf("id" to id)))

    suspend fun artistInfo(id: String, similarCount: Int = 12): ArtistInfo =
        Parse.artistInfo(call("getArtistInfo2", listOf("id" to id, "count" to similarCount.toString())))

    suspend fun topSongs(artistName: String, count: Int = 10): List<Song> =
        Parse.songList(call("getTopSongs", listOf("artist" to artistName, "count" to count.toString())), "topSongs")

    suspend fun song(id: String): Song? = Parse.singleSong(call("getSong", listOf("id" to id)))

    /** Who made a song (composer, producers…) and facts about it, for Credits. */
    suspend fun credits(id: String): List<Credit> = Parse.credits(call("getSong", listOf("id" to id)))

    suspend fun playlists(): List<Playlist> = Parse.playlists(call("getPlaylists"))

    suspend fun playlist(id: String): PlaylistDetail = Parse.playlistDetail(call("getPlaylist", listOf("id" to id)))

    suspend fun search(query: String, songs: Int = 30, albums: Int = 12, artists: Int = 8): SearchResult =
        Parse.search(
            call(
                "search3",
                listOf(
                    "query" to query,
                    "songCount" to songs.toString(),
                    "albumCount" to albums.toString(),
                    "artistCount" to artists.toString(),
                ),
            ),
        )

    /** A page of every song in the library (search3 with an empty query), [count] from [offset]. */
    suspend fun allSongs(offset: Int, count: Int = 500): List<Song> =
        Parse.search(
            call(
                "search3",
                listOf(
                    "query" to "",
                    "songCount" to count.toString(),
                    "songOffset" to offset.toString(),
                    "albumCount" to "0",
                    "artistCount" to "0",
                ),
            ),
        ).songs

    /** Asks Navidrome for a quick scan (admins only), so a song moved to the Trash drops off its lists. */
    suspend fun startQuickScan() {
        call("startScan")
    }

    /** Whether Navidrome is scanning right now. */
    suspend fun scanning(): Boolean = call("getScanStatus").optJSONObject("scanStatus")?.optBoolean("scanning", false) ?: false

    suspend fun starred(): Starred = Parse.starred(call("getStarred2"))

    suspend fun genres(): List<Genre> = Parse.genres(call("getGenres"))

    suspend fun albumsByGenre(genre: String, size: Int = 60, offset: Int = 0): List<Album> =
        Parse.albumList(
            call("getAlbumList2", listOf("type" to "byGenre", "genre" to genre, "size" to size.toString(), "offset" to offset.toString())),
        )

    suspend fun songsByGenre(genre: String, count: Int = 100): List<Song> =
        Parse.songList(call("getSongsByGenre", listOf("genre" to genre, "count" to count.toString())), "songsByGenre")

    /** Lyrics from the song's tags or a .lrc file next to it (needs OpenSubsonic "songLyrics"). */
    suspend fun lyrics(songId: String): Lyrics? = Parse.lyrics(call("getLyricsBySongId", listOf("id" to songId)))

    suspend fun randomSongs(size: Int = 50, genre: String? = null): List<Song> =
        Parse.songList(
            call("getRandomSongs", listOfNotNull("size" to size.toString(), genre?.let { "genre" to it })),
            "randomSongs",
        )

    // --- AudioMuse-AI, through Navidrome's plugin -------------------------------------------------

    /** Song radio and Daily Mixes: songs that sound like this song (or album / artist). */
    suspend fun similarSongs(id: String, count: Int = 50): List<Song> =
        Parse.songList(call("getSimilarSongs", listOf("id" to id, "count" to count.toString())), "similarSongs")

    /** Artist radio. */
    suspend fun similarSongsByArtist(artistId: String, count: Int = 50): List<Song> =
        Parse.songList(call("getSimilarSongs2", listOf("id" to artistId, "count" to count.toString())), "similarSongs2")

    /** Similar songs with a match score (OpenSubsonic sonicSimilarity). */
    suspend fun sonicSimilar(songId: String, count: Int = 30): List<SonicMatch> =
        Parse.sonicMatches(call("getSonicSimilarTracks", listOf("id" to songId, "count" to count.toString())))

    /** A smooth journey of songs from one song to another. */
    suspend fun sonicPath(startSongId: String, endSongId: String, count: Int = 25): List<SonicMatch> =
        Parse.sonicMatches(
            call("findSonicPath", listOf("startSongId" to startSongId, "endSongId" to endSongId, "count" to count.toString())),
        )

    /** Looks up many songs at once (for AudioMuse-AI mood search results), keeping their order. */
    suspend fun songs(ids: List<String>): List<Song> = coroutineScope {
        val gate = Semaphore(6)
        ids.distinct().map { id -> async { gate.withPermit { runCatching { song(id) }.getOrNull() } } }
            .awaitAll()
            .filterNotNull()
    }

    // --- writing (add-only; see SafetyGuard) ------------------------------------------------------

    /**
     * Makes a NEW playlist. Never replaces one. The name is cleaned so AudioMuse-AI's
     * clustering (which deletes "…_automatic" playlists) can't remove it.
     * Returns the new playlist's id.
     */
    suspend fun createPlaylist(name: String, songIds: List<String>): String {
        val safeName = PlaylistNames.safe(name)
        val first = songIds.take(BATCH)
        val resp = call("createPlaylist", listOf("name" to safeName) + first.map { "songId" to it })
        val id = Parse.createdPlaylistId(resp)
            ?: playlists().filter { it.name == safeName }.maxByOrNull { it.songCount.coerceAtMost(first.size) }?.id
            ?: throw IOException("The playlist was made, but the server didn't say which one it is.")
        songIds.drop(BATCH).chunked(BATCH).forEach { chunk -> addToPlaylist(id, chunk) }
        return id
    }

    /**
     * Deletes a playlist (not its songs). SafetyGuard sends it only right after you confirm it
     * in the app (SafetyGuard.permitPlaylistDelete).
     */
    suspend fun deletePlaylist(id: String) {
        call("deletePlaylist", listOf("id" to id))
    }

    /** Adds songs to the end of a playlist. Nothing already in it is touched. */
    suspend fun addToPlaylist(playlistId: String, songIds: List<String>) {
        songIds.chunked(BATCH).forEach { chunk ->
            call("updatePlaylist", listOf("playlistId" to playlistId) + chunk.map { "songIdToAdd" to it })
        }
    }

    suspend fun star(id: String, kind: StarKind) {
        call("star", listOf(kind.param to id))
    }

    suspend fun unstar(id: String, kind: StarKind) {
        call("unstar", listOf(kind.param to id))
    }

    /** Tells Navidrome what you're playing / played, which AudioMuse-AI uses for "your taste" mixes. */
    suspend fun scrobble(songId: String, submission: Boolean) {
        call("scrobble", listOf("id" to songId, "submission" to submission.toString()))
    }

    enum class StarKind(val param: String) { SONG("id"), ALBUM("albumId"), ARTIST("artistId") }

    companion object {
        /** The few sizes covers are asked for (pixels). */
        val COVER_SIZES = intArrayOf(150, 300, 600, 900)

        /**
         * [px] rounded up to one of [COVER_SIZES], so a cover shown at slightly different sizes on
         * different screens is one picture: resized once by the server and downloaded once.
         */
        fun coverSize(px: Int): Int = COVER_SIZES.firstOrNull { it >= px } ?: COVER_SIZES.last()

        const val API_VERSION = "1.16.1"
        const val CLIENT_NAME = "NaviMuse"
        private const val BATCH = 100
    }
}
