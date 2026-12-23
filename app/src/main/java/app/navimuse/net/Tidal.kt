package app.navimuse.net

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Locale

/** Your own TIDAL developer app (developer.tidal.com), used only to read public playlists. */
data class TidalLogin(val clientId: String, val clientSecret: String)

/** A song as TIDAL lists it. */
data class TidalTrack(
    val id: String,
    val title: String,
    val version: String? = null,
    val artists: List<String> = emptyList(),
    val isrc: String? = null,
    val durationSec: Int = 0,
    /** Its album's title, when TIDAL included it. */
    val album: String? = null,
    /** TIDAL's quality tags: LOSSLESS, HIRES_LOSSLESS, DOLBY_ATMOS… */
    val tags: List<String> = emptyList(),
)

/** An album on TIDAL. */
data class TidalAlbum(
    val id: String,
    val title: String,
    val artists: List<String> = emptyList(),
    val year: Int = 0,
    val trackCount: Int = 0,
    /** A cover image link (about 320 px), if TIDAL included one. */
    val cover: String? = null,
    val tags: List<String> = emptyList(),
    /** TIDAL's kind of release: ALBUM, EP or SINGLE. */
    val kind: String? = null,
)

/** An artist on TIDAL. */
data class TidalArtist(val id: String, val name: String, val picture: String? = null)

/** What a TIDAL search found, best first. */
data class TidalSearch(
    val tracks: List<TidalTrack>,
    val albums: List<TidalAlbum>,
    val artists: List<TidalArtist> = emptyList(),
) {
    val isEmpty: Boolean get() = tracks.isEmpty() && albums.isEmpty() && artists.isEmpty()
}

data class TidalPlaylist(val name: String, val tracks: List<TidalTrack>)

/** A playlist TIDAL's search found, not read yet. [byTidal]: made and kept fresh by TIDAL's editors. */
data class TidalPlaylistInfo(
    val id: String,
    val name: String,
    val description: String? = null,
    val byTidal: Boolean = false,
    /** The day it last changed ("2026-12-18"). */
    val updated: String? = null,
    val cover: String? = null,
) {
    val link: String get() = "https://tidal.com/playlist/$id"
}

/** Reading TIDAL playlist links: https://tidal.com/browse/playlist/<id>, listen.tidal.com/playlist/<id>… */
/** What a TIDAL link points at, for importing its songs. */
sealed interface TidalLink {
    data class Playlist(val id: String) : TidalLink

    /** A mix: a song's or artist's radio someone shared, My Mix, a Daily Discovery… */
    data class Mix(val id: String) : TidalLink

    data class Album(val id: String) : TidalLink

    /** A song: its radio (songs like it). */
    data class TrackRadio(val id: String) : TidalLink

    /** An artist: their radio. */
    data class ArtistRadio(val id: String) : TidalLink
}

object TidalLinks {
    private val uuid = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
    private val link = Regex("tidal\\.com/(?:[a-z]+/)*playlist/(${uuid.pattern})", RegexOption.IGNORE_CASE)
    private val mix = Regex("tidal\\.com/(?:[a-z]+/)*mix/([0-9a-zA-Z]{8,64})", RegexOption.IGNORE_CASE)
    // A song's link can sit under its album's: album/1/track/2.
    private val track = Regex("tidal\\.com/(?:[a-z]+/)*(?:album/\\d+/)?track/(\\d+)", RegexOption.IGNORE_CASE)
    private val album = Regex("tidal\\.com/(?:[a-z]+/)*album/(\\d+)", RegexOption.IGNORE_CASE)
    private val artist = Regex("tidal\\.com/(?:[a-z]+/)*artist/(\\d+)", RegexOption.IGNORE_CASE)

    /** The playlist id in a TIDAL link anywhere in [text] (or a bare id), else null. */
    fun playlistId(text: String): String? =
        link.find(text)?.groupValues?.get(1)?.lowercase()
            ?: text.trim().takeIf { uuid.matches(it) }?.lowercase()

    /** What the TIDAL link anywhere in [text] points at (a bare id is a playlist), else null. */
    fun parse(text: String): TidalLink? {
        playlistId(text)?.let { return TidalLink.Playlist(it) }
        mix.find(text)?.let { return TidalLink.Mix(it.groupValues[1]) }
        track.find(text)?.let { return TidalLink.TrackRadio(it.groupValues[1]) }
        album.find(text)?.let { return TidalLink.Album(it.groupValues[1]) }
        artist.find(text)?.let { return TidalLink.ArtistRadio(it.groupValues[1]) }
        return null
    }
}

/**
 * Reads public TIDAL playlists through TIDAL's official API (openapi.tidal.com/v2), signed in as
 * your own developer app with the client-credentials flow: it can read the catalogue and public
 * playlists, never your TIDAL account. Read-only.
 *
 * TIDAL only lets a developer app make a few requests in a row. So requests are spaced out, and
 * when TIDAL says too many requests (HTTP 429), the client waits as long as TIDAL asks
 * (its Retry-After) and carries on, slowing down from then on. [onWait] hears each wait, in
 * seconds, and 0 once it's going again.
 */
class TidalClient(
    private val http: OkHttpClient,
    private val login: TidalLogin,
    private val api: String = API,
    private val tokenUrl: String = TOKEN_URL,
    private val onWait: suspend (Int) -> Unit = {},
    private val maxRetries: Int = MAX_RETRIES,
) {
    private var token: String? = null
    private var gapMs = MIN_GAP_MS
    private var lastCall = 0L

    private class Answer(val code: Int, val body: String)

    /** Sends [request], spaced out from the last one, waiting and trying again while TIDAL says too many requests. */
    private suspend fun send(request: Request): Answer {
        var retries = 0
        while (true) {
            val gap = lastCall + gapMs - System.currentTimeMillis()
            if (gap > 0) delay(gap)
            lastCall = System.currentTimeMillis()
            val (code, body, retryAfter) = withContext(Dispatchers.IO) {
                http.newCall(request).execute().use { r -> Triple(r.code, r.body?.string().orEmpty(), r.header("Retry-After")) }
            }
            if (code != 429) return Answer(code, body)
            if (retries >= maxRetries) {
                throw IOException("TIDAL still says too many requests after waiting. Try again in a few minutes.")
            }
            retries++
            gapMs = (gapMs * 2).coerceIn(MIN_BACKOFF_GAP_MS, MAX_GAP_MS)
            val seconds = retryAfterSeconds(retryAfter) ?: (1 shl retries).coerceAtMost(MAX_WAIT_SECONDS)
            onWait(seconds)
            delay(seconds * 1000L)
            onWait(0)
        }
    }

    private suspend fun accessToken(): String {
        token?.let { return it }
        val request = Request.Builder()
            .url(tokenUrl)
            .header("Authorization", Credentials.basic(login.clientId.trim(), login.clientSecret.trim()))
            .post(FormBody.Builder().add("grant_type", "client_credentials").build())
            .build()
        val r = send(request)
        if (r.code == 400 || r.code == 401 || r.code == 403) {
            throw IOException("TIDAL didn't accept your Client ID and secret. Check them in Settings → TIDAL.")
        }
        if (r.code !in 200..299) throw IOException("TIDAL's sign-in answered HTTP ${r.code}.")
        return JSONObject(r.body).getString("access_token").also { token = it }
    }

    private suspend fun fetch(url: HttpUrl): Answer {
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${accessToken()}")
            .header("Accept", "application/vnd.api+json")
            .get()
            .build()
        return send(request)
    }

    private suspend fun get(
        url: HttpUrl,
        missing: String = "TIDAL can't find that playlist. Only public playlists can be read: in TIDAL, make it public, then copy its link again.",
    ): JSONObject {
        val r = fetch(url)
        when {
            r.code == 404 -> throw IOException(missing)
            r.code == 401 || r.code == 403 -> throw IOException("TIDAL turned the request down (HTTP ${r.code}). Only public playlists can be read.")
            r.code !in 200..299 -> throw IOException("TIDAL answered HTTP ${r.code}.")
        }
        return JSONObject(r.body)
    }

    /** [block]'s answer, or null if it fails (but leaving the page still stops it). */
    private suspend fun <T> orNull(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /** The playlist's name and songs, in order. */
    suspend fun playlist(id: String, country: String = countryCode()): TidalPlaylist = withContext(Dispatchers.IO) {
        val name = orNull {
            TidalParse.playlistName(get(api.toHttpUrl().newBuilder().addPathSegments("playlists/$id").addQueryParameter("countryCode", country).build()))
        }
        val first = api.toHttpUrl().newBuilder()
            .addPathSegments("playlists/$id/relationships/items")
            .addQueryParameter("countryCode", country)
            .addQueryParameter("include", "items")
            .build()
        TidalPlaylist(name ?: "TIDAL playlist", songs(first, country))
    }

    /** The songs of whatever [link] points at, and a name for them. */
    suspend fun read(link: TidalLink, country: String = countryCode()): TidalPlaylist = when (link) {
        is TidalLink.Playlist -> playlist(link.id, country)
        is TidalLink.Mix -> mix(link.id, country)
        is TidalLink.Album -> album(link.id, country)
        is TidalLink.TrackRadio -> radio("tracks", link.id, country)
        is TidalLink.ArtistRadio -> radio("artists", link.id, country)
    }

    /** A mix (a shared radio, My Mix…), read like a playlist, which is how TIDAL's API keeps them. */
    suspend fun mix(id: String, country: String = countryCode()): TidalPlaylist = try {
        playlist(id, country).let { if (it.name == "TIDAL playlist") it.copy(name = "TIDAL mix") else it }
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        throw IOException(
            "TIDAL won't let apps read that mix. For a song's or artist's radio, share the song or the artist " +
                "from TIDAL instead and import that link: the app makes the same radio from it.",
            e,
        )
    }

    /** An album's songs, named "Album – Artist". */
    suspend fun album(id: String, country: String = countryCode()): TidalPlaylist = withContext(Dispatchers.IO) {
        val about = orNull {
            get(
                api.toHttpUrl().newBuilder().addPathSegment("albums").addPathSegment(id)
                    .addQueryParameter("countryCode", country).addQueryParameter("include", "artists").build(),
                missing = "TIDAL can't find that album.",
            )
        }
        val album = about?.let { TidalParse.albums(it).firstOrNull() }
        val first = api.toHttpUrl().newBuilder()
            .addPathSegments("albums/$id/relationships/items")
            .addQueryParameter("countryCode", country)
            .addQueryParameter("include", "items")
            .build()
        val name = album?.let { a -> a.title + (a.artists.firstOrNull()?.let { " – $it" } ?: "") } ?: "TIDAL album"
        TidalPlaylist(name, songs(first, country, missing = "TIDAL can't find that album."))
    }

    /**
     * A song's or artist's radio ([kind] "tracks" or "artists"): TIDAL answers with the radio's mix
     * (a playlist, read for its songs) or with the songs themselves.
     */
    suspend fun radio(kind: String, id: String, country: String = countryCode()): TidalPlaylist = withContext(Dispatchers.IO) {
        val what = if (kind == "tracks") "song" else "artist"
        val doc = get(
            api.toHttpUrl().newBuilder().addPathSegment(kind).addPathSegment(id)
                .addPathSegments("relationships/radio")
                .addQueryParameter("countryCode", country)
                .addQueryParameter("include", "radio")
                .build(),
            missing = "TIDAL has no radio for that $what.",
        )
        val related = TidalParse.related(doc)
        val mixId = related.firstOrNull { it.second == "playlists" || it.second == "mixes" }?.first
        val found: List<TidalTrack>
        var name: String? = null
        if (mixId != null) {
            name = TidalParse.names(doc, "playlists").firstOrNull() ?: TidalParse.names(doc, "mixes").firstOrNull()
            val first = api.toHttpUrl().newBuilder()
                .addPathSegments("playlists/$mixId/relationships/items")
                .addQueryParameter("countryCode", country)
                .addQueryParameter("include", "items")
                .build()
            found = songs(first, country, missing = "TIDAL has no radio for that $what.")
        } else {
            found = songsOf(doc, country)
        }
        if (found.isEmpty()) throw IOException("TIDAL's radio for that $what came back empty.")
        // "<song or artist> radio", when the mix has no name of its own.
        if (name.isNullOrBlank()) {
            name = orNull {
                val about = get(
                    api.toHttpUrl().newBuilder().addPathSegment(kind).addPathSegment(id)
                        .addQueryParameter("countryCode", country).build(),
                )
                if (kind == "tracks") TidalParse.tracks(about).firstOrNull()?.title else TidalParse.artists(about).firstOrNull()?.name
            }?.let { "$it radio" } ?: "TIDAL radio"
        }
        TidalPlaylist(name ?: "TIDAL radio", found)
    }

    /** The songs listed from [first] on, page by page, with their artists. */
    private suspend fun songs(first: HttpUrl, country: String, missing: String? = null): List<TidalTrack> {
        // The songs, a page at a time, with their details included.
        val order = ArrayList<String>()
        val tracks = HashMap<String, TidalTrack>()
        var next: HttpUrl? = first
        var pages = 0
        while (next != null && pages < MAX_PAGES) {
            val page = if (pages == 0 && missing != null) get(next, missing) else get(next)
            val items = TidalParse.items(page)
            order += items.ids
            tracks += items.tracks.associateBy { it.id }
            next = TidalParse.nextLink(page)?.let(::resolve)
            pages++
        }
        return withArtists(order, tracks, country)
    }

    /** The songs in [doc] itself (a radio listing them directly), with their artists. */
    private suspend fun songsOf(doc: JSONObject, country: String): List<TidalTrack> {
        val items = TidalParse.items(doc)
        return withArtists(items.ids, items.tracks.associateBy { it.id }.toMutableMap(), country)
    }

    private suspend fun withArtists(order: List<String>, tracks: MutableMap<String, TidalTrack>, country: String): List<TidalTrack> {

        // Artist names come with the tracks themselves, a batch at a time.
        for (ids in order.distinct().chunked(20)) {
            orNull {
                val url = api.toHttpUrl().newBuilder().addPathSegment("tracks")
                    .addQueryParameter("countryCode", country)
                    .addQueryParameter("include", "artists")
                    .apply { ids.forEach { addQueryParameter("filter[id]", it) } }
                    .build()
                TidalParse.tracks(get(url)).forEach { t ->
                    val before = tracks[t.id]
                    tracks[t.id] = if (before == null) t else before.copy(artists = t.artists.ifEmpty { before.artists })
                }
            }
        }
        return order.mapNotNull { tracks[it] }
    }

    /**
     * Songs and albums on TIDAL for [query], best first, with their artists (and albums' covers).
     * Usually one request: the search brings them all along. Anything that came without its
     * details is asked for after.
     */
    suspend fun search(query: String, country: String = countryCode()): TidalSearch = withContext(Dispatchers.IO) {
        // TIDAL's search takes the words as a filter (it used to be /searchResults/{words}).
        fun searchUrl(include: String) = api.toHttpUrl().newBuilder()
            .addPathSegment("searchResults")
            .addQueryParameter("filter[query]", query.trim())
            .addQueryParameter("countryCode", country)
            // Explicit songs are included by default (explicitFilter=INCLUDE).
            .addQueryParameter("include", include)
            .build()
        var r = fetch(searchUrl(SEARCH_INCLUDE))
        // Not taking the nested ones: just the songs, albums and artists, and their details after.
        if (r.code == 400) r = fetch(searchUrl("tracks,albums,artists"))
        when {
            r.code == 404 -> return@withContext TidalSearch(emptyList(), emptyList())
            r.code == 401 || r.code == 403 -> throw IOException("TIDAL turned the search down (HTTP ${r.code}). Check your app in Settings → TIDAL.")
            r.code !in 200..299 -> throw IOException(
                "TIDAL's search answered HTTP ${r.code}" + (TidalParse.errorDetail(r.body)?.let { ": $it" } ?: "."),
            )
        }
        val doc = JSONObject(r.body)
        val found = TidalParse.searchIds(doc)
        val trackIds = found.tracks.take(SEARCH_TRACKS)
        val albumIds = found.albums.take(SEARCH_ALBUMS)
        val artistIds = found.artists.take(SEARCH_ARTISTS)

        val tracks = TidalParse.tracks(doc, includedOnly = true).associateBy { it.id }.toMutableMap()
        val albums = TidalParse.albums(doc, includedOnly = true).associateBy { it.id }.toMutableMap()
        val artists = TidalParse.artists(doc, includedOnly = true).associateBy { it.id }.toMutableMap()
        val tracksToFill = trackIds.filter { tracks[it]?.artists.isNullOrEmpty() }
        val albumsToFill = albumIds.filter { id -> albums[id]?.let { it.artists.isEmpty() || it.cover == null } ?: true }
        if (tracksToFill.isNotEmpty()) orNull {
            val detail = api.toHttpUrl().newBuilder().addPathSegment("tracks")
                .addQueryParameter("countryCode", country)
                .addQueryParameter("include", "artists,albums")
                .apply { tracksToFill.forEach { addQueryParameter("filter[id]", it) } }
                .build()
            TidalParse.tracks(get(detail)).forEach { tracks[it.id] = it }
        }
        if (albumsToFill.isNotEmpty()) orNull {
            val detail = api.toHttpUrl().newBuilder().addPathSegment("albums")
                .addQueryParameter("countryCode", country)
                .addQueryParameter("include", "artists,coverArt")
                .apply { albumsToFill.forEach { addQueryParameter("filter[id]", it) } }
                .build()
            TidalParse.albums(get(detail)).forEach { albums[it.id] = it }
        }
        val artistsToFill = artistIds.filter { artists[it]?.picture == null }
        if (artistsToFill.isNotEmpty()) orNull {
            val detail = api.toHttpUrl().newBuilder().addPathSegment("artists")
                .addQueryParameter("countryCode", country)
                .addQueryParameter("include", "profileArt")
                .apply { artistsToFill.forEach { addQueryParameter("filter[id]", it) } }
                .build()
            TidalParse.artists(get(detail)).forEach { artists[it.id] = it }
        }
        TidalSearch(trackIds.mapNotNull { tracks[it] }, albumIds.mapNotNull { albums[it] }, artistIds.mapNotNull { artists[it] })
    }

    /** Public playlists on TIDAL for [query]: TIDAL's own first, then best first. */
    suspend fun searchPlaylists(query: String, country: String = countryCode()): List<TidalPlaylistInfo> = withContext(Dispatchers.IO) {
        fun url(include: String) = api.toHttpUrl().newBuilder()
            .addPathSegment("searchResults")
            .addQueryParameter("filter[query]", query.trim())
            .addQueryParameter("countryCode", country)
            .addQueryParameter("include", include)
            .build()
        var r = fetch(url("playlists,playlists.coverArt"))
        // Not taking the nested one: without covers.
        if (r.code == 400) r = fetch(url("playlists"))
        when {
            r.code == 404 -> return@withContext emptyList()
            r.code == 401 || r.code == 403 -> throw IOException("TIDAL turned the search down (HTTP ${r.code}). Check your app in Settings → TIDAL.")
            r.code !in 200..299 -> throw IOException(
                "TIDAL's search answered HTTP ${r.code}" + (TidalParse.errorDetail(r.body)?.let { ": $it" } ?: "."),
            )
        }
        TidalParse.playlists(JSONObject(r.body))
    }

    /**
     * An artist's albums, EPs and singles on TIDAL (up to [ARTIST_PAGES] pages of 20), newest first,
     * with covers. [artistName] stands in where TIDAL leaves an album's artists out.
     */
    suspend fun artistAlbums(artistId: String, artistName: String, country: String = countryCode()): List<TidalAlbum> =
        withContext(Dispatchers.IO) {
            fun firstPage(include: String) = api.toHttpUrl().newBuilder()
                .addPathSegment("artists").addPathSegment(artistId)
                .addPathSegment("relationships").addPathSegment("albums")
                .addQueryParameter("countryCode", country)
                .addQueryParameter("include", include)
                .build()
            var r = fetch(firstPage("albums,albums.coverArt"))
            if (r.code == 400) r = fetch(firstPage("albums"))
            when {
                r.code == 404 -> throw IOException("TIDAL doesn't know that artist.")
                r.code !in 200..299 -> throw IOException(
                    "TIDAL answered HTTP ${r.code}" + (TidalParse.errorDetail(r.body)?.let { ": $it" } ?: "."),
                )
            }
            val ids = ArrayList<String>()
            val albums = LinkedHashMap<String, TidalAlbum>()
            var doc = JSONObject(r.body)
            var pages = 1
            while (true) {
                ids += TidalParse.dataIds(doc)
                TidalParse.albums(doc, includedOnly = true).forEach { albums[it.id] = it }
                val next = TidalParse.nextLink(doc)?.let(::resolve) ?: break
                if (pages >= ARTIST_PAGES) break
                doc = get(next)
                pages++
            }
            // Covers (and artists) that didn't come along.
            ids.filter { id -> albums[id]?.cover == null }.chunked(20).forEach { chunk ->
                orNull {
                    val detail = api.toHttpUrl().newBuilder().addPathSegment("albums")
                        .addQueryParameter("countryCode", country)
                        .addQueryParameter("include", "artists,coverArt")
                        .apply { chunk.forEach { addQueryParameter("filter[id]", it) } }
                        .build()
                    TidalParse.albums(get(detail)).forEach { albums[it.id] = it }
                }
            }
            ids.distinct().mapNotNull { albums[it] }
                .map { if (it.artists.isEmpty()) it.copy(artists = listOf(artistName)) else it }
                .sortedByDescending { it.year }
        }

    /** A link TIDAL gives for the next page: absolute, or a path on the API. */
    private fun resolve(link: String): HttpUrl? = when {
        link.startsWith("http") -> link.toHttpUrl()
        link.startsWith("/v2/") -> api.toHttpUrl().resolve(link)
        link.startsWith("/") -> ("$api$link").toHttpUrl()
        else -> ("$api/$link").toHttpUrl()
    }

    companion object {
        const val API = "https://openapi.tidal.com/v2"
        const val TOKEN_URL = "https://auth.tidal.com/v1/oauth2/token"
        private const val MAX_PAGES = 50

        /** Songs and albums shown from a TIDAL search. */
        private const val SEARCH_TRACKS = 10
        private const val SEARCH_ALBUMS = 8

        private const val SEARCH_ARTISTS = 4

        /** Pages of an artist's albums read (20 a page). */
        private const val ARTIST_PAGES = 3

        /**
         * What a search brings along: songs with their artists and albums, albums with artists and
         * covers, artists with their pictures.
         */
        private const val SEARCH_INCLUDE =
            "tracks,albums,artists,tracks.artists,tracks.albums,albums.artists,albums.coverArt,artists.profileArt"

        /** Time between requests to start with, and the least once TIDAL has asked to slow down. */
        private const val MIN_GAP_MS = 500L
        private const val MIN_BACKOFF_GAP_MS = 1_000L
        private const val MAX_GAP_MS = 5_000L

        /** Waits per request before giving up, and the longest single wait without a Retry-After. */
        const val MAX_RETRIES = 6
        private const val MAX_WAIT_SECONDS = 30

        /** Seconds to wait from a Retry-After header ("5"); null if it's missing or a date. */
        fun retryAfterSeconds(header: String?): Int? = header?.trim()?.toIntOrNull()?.coerceIn(1, 60)

        fun countryCode(): String = Locale.getDefault().country.takeIf { it.length == 2 } ?: "US"
    }
}

/** Reading TIDAL's JSON:API answers. Kept apart so it can be tested without TIDAL. */
object TidalParse {
    fun playlistName(doc: JSONObject): String? =
        doc.optJSONObject("data")?.optJSONObject("attributes")?.optString("name")?.takeIf { it.isNotBlank() }

    data class Items(val ids: List<String>, val tracks: List<TidalTrack>)

    /** [doc]'s data as (id, type) pairs, in order. */
    fun related(doc: JSONObject): List<Pair<String, String>> =
        dataObjects(doc).map { it.optString("id") to it.optString("type") }.filter { it.first.isNotBlank() }

    /** Names (or titles) of the included resources of [type]. */
    fun names(doc: JSONObject, type: String): List<String> =
        doc.optJSONArray("included").objects().filter { it.optString("type") == type }.mapNotNull { r ->
            val a = r.optJSONObject("attributes") ?: return@mapNotNull null
            (a.optString("name").takeIf { it.isNotBlank() } ?: a.optString("title").takeIf { it.isNotBlank() })
        }

    /** A page of a playlist's items: the track ids in order, and any tracks included with them. */
    fun items(doc: JSONObject): Items {
        val ids = doc.optJSONArray("data").objects()
            .filter { it.optString("type") == "tracks" }
            .map { it.optString("id") }
            .filter { it.isNotBlank() }
        return Items(ids, tracks(doc, includedOnly = true))
    }

    /** Tracks in [doc] (its data, and/or its included resources), with artist names where included. */
    fun tracks(doc: JSONObject, includedOnly: Boolean = false): List<TidalTrack> {
        val included = doc.optJSONArray("included").objects()
        val artistNames = names(included, "artists", "name")
        val albumTitles = names(included, "albums", "title")
        val resources = (if (includedOnly) emptyList() else dataObjects(doc)) + included
        return resources.filter { it.optString("type") == "tracks" }.mapNotNull { t ->
            val a = t.optJSONObject("attributes") ?: return@mapNotNull null
            val title = a.optString("title").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val artistIds = t.optJSONObject("relationships")?.optJSONObject("artists")?.optJSONArray("data").objects()
                .map { it.optString("id") }
            TidalTrack(
                id = t.optString("id"),
                title = title,
                version = a.optString("version").takeIf { it.isNotBlank() && it != "null" },
                artists = artistIds.mapNotNull { artistNames[it]?.takeIf { n -> n.isNotBlank() } },
                isrc = a.optString("isrc").takeIf { it.isNotBlank() && it != "null" },
                durationSec = isoSeconds(a.optString("duration")),
                album = relatedIds(t, "albums").firstNotNullOfOrNull { albumTitles[it]?.takeIf { n -> n.isNotBlank() } },
                tags = strings(a.optJSONArray("mediaTags")),
            )
        }.distinctBy { it.id }
    }

    /** The ids in [doc]'s data list, in order. */
    fun dataIds(doc: JSONObject): List<String> =
        doc.optJSONArray("data").objects().map { it.optString("id") }.filter { it.isNotBlank() }

    /** What a search found, best first. */
    data class SearchIds(val tracks: List<String>, val albums: List<String>, val artists: List<String>)

    /** A search's ids, best first ("data" is a list of one result, or that result). */
    fun searchIds(doc: JSONObject): SearchIds {
        val data = doc.optJSONArray("data")?.optJSONObject(0) ?: doc.optJSONObject("data")
            ?: return SearchIds(emptyList(), emptyList(), emptyList())
        return SearchIds(relatedIds(data, "tracks"), relatedIds(data, "albums"), relatedIds(data, "artists"))
    }

    /** The playlists a search found: TIDAL's own first, else in its order. Private ones can't be read, so they're left out. */
    fun playlists(doc: JSONObject): List<TidalPlaylistInfo> {
        val included = doc.optJSONArray("included").objects()
        val covers = artworks(included)
        val order = dataObjects(doc).firstOrNull()?.let { relatedIds(it, "playlists") }.orEmpty()
        fun JSONObject.text(name: String) = optString(name).takeIf { it.isNotBlank() && it != "null" }
        return included.filter { it.optString("type") == "playlists" }.mapNotNull { p ->
            val a = p.optJSONObject("attributes") ?: return@mapNotNull null
            if (a.text("accessType") == "UNLISTED" || a.text("accessType") == "PRIVATE") return@mapNotNull null
            TidalPlaylistInfo(
                id = p.text("id") ?: return@mapNotNull null,
                name = a.text("name") ?: return@mapNotNull null,
                description = a.text("description"),
                byTidal = a.text("playlistType") == "EDITORIAL",
                updated = a.text("lastModifiedAt")?.take(10),
                cover = relatedIds(p, "coverArt").firstNotNullOfOrNull { covers[it] },
            )
        }.distinctBy { it.id }
            .sortedWith(compareBy({ !it.byTidal }, { order.indexOf(it.id).let { i -> if (i < 0) Int.MAX_VALUE else i } }))
    }

    /** Artists in [doc], with a picture where included. */
    fun artists(doc: JSONObject, includedOnly: Boolean = false): List<TidalArtist> {
        val included = doc.optJSONArray("included").objects()
        val pictures = artworks(included)
        val resources = (if (includedOnly) emptyList() else dataObjects(doc)) + included
        return resources.filter { it.optString("type") == "artists" }.mapNotNull { ar ->
            val name = ar.optJSONObject("attributes")?.optString("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            TidalArtist(ar.optString("id"), name, relatedIds(ar, "profileArt").firstNotNullOfOrNull { pictures[it] })
        }.distinctBy { it.id }
    }

    private fun artworks(included: List<JSONObject>): Map<String, String?> =
        included.filter { it.optString("type") == "artworks" }
            .associate { it.optString("id") to coverLink(it.optJSONObject("attributes")?.optJSONArray("files")) }

    /** Albums in [doc], with artist names and a cover where included. */
    fun albums(doc: JSONObject, includedOnly: Boolean = false): List<TidalAlbum> {
        val included = doc.optJSONArray("included").objects()
        val artistNames = names(included, "artists", "name")
        val covers = artworks(included)
        val resources = (if (includedOnly) emptyList() else dataObjects(doc)) + included
        return resources.filter { it.optString("type") == "albums" }.mapNotNull { al ->
            val a = al.optJSONObject("attributes") ?: return@mapNotNull null
            val title = a.optString("title").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            TidalAlbum(
                id = al.optString("id"),
                title = title,
                artists = relatedIds(al, "artists").mapNotNull { artistNames[it]?.takeIf { n -> n.isNotBlank() } },
                year = a.optString("releaseDate").take(4).toIntOrNull() ?: 0,
                trackCount = a.optInt("numberOfItems"),
                cover = relatedIds(al, "coverArt").firstNotNullOfOrNull { covers[it] },
                tags = strings(a.optJSONArray("mediaTags")),
                kind = a.optString("type").takeIf { it.isNotBlank() && it != "null" },
            )
        }.distinctBy { it.id }
    }

    /** The cover file nearest 320 px wide (the smallest at least that big, else the biggest). */
    fun coverLink(files: JSONArray?): String? {
        val sized = files.objects().mapNotNull { f ->
            val href = f.optString("href").takeIf { it.startsWith("http") } ?: return@mapNotNull null
            href to (f.optJSONObject("meta")?.optInt("width") ?: 0)
        }
        return (sized.filter { it.second >= 320 }.minByOrNull { it.second } ?: sized.maxByOrNull { it.second })?.first
    }

    private fun dataObjects(doc: JSONObject): List<JSONObject> =
        doc.optJSONArray("data")?.objects() ?: listOfNotNull(doc.optJSONObject("data"))

    private fun names(included: List<JSONObject>, type: String, field: String): Map<String, String> =
        included.filter { it.optString("type") == type }
            .associate { it.optString("id") to it.optJSONObject("attributes")?.optString(field).orEmpty() }

    private fun relatedIds(resource: JSONObject, relationship: String): List<String> =
        resource.optJSONObject("relationships")?.optJSONObject(relationship)?.optJSONArray("data").objects()
            .map { it.optString("id") }.filter { it.isNotBlank() }

    private fun strings(a: JSONArray?): List<String> =
        if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optString(it).takeIf { s -> s.isNotBlank() } }

    /** The reason in a TIDAL error answer ({"errors": [{"detail": "…"}]}), if there is one. */
    fun errorDetail(body: String): String? = runCatching {
        val e = JSONObject(body).optJSONArray("errors")?.optJSONObject(0) ?: return null
        (e.optString("detail").takeIf { it.isNotBlank() && it != "null" } ?: e.optString("title").takeIf { it.isNotBlank() && it != "null" })
            ?.take(200)
    }.getOrNull()

    fun nextLink(doc: JSONObject): String? =
        doc.optJSONObject("links")?.optString("next")?.takeIf { it.isNotBlank() && it != "null" }

    /** ISO 8601 durations as TIDAL gives them ("PT3M25S") in whole seconds; 0 if unreadable. */
    fun isoSeconds(iso: String?): Int {
        val m = Regex("^P(?:(\\d+)D)?T?(?:(\\d+)H)?(?:(\\d+)M)?(?:(\\d+(?:\\.\\d+)?)S)?$").find(iso?.trim().orEmpty()) ?: return 0
        val (d, h, min, s) = m.destructured
        return (d.toIntOrNull() ?: 0) * 86400 + (h.toIntOrNull() ?: 0) * 3600 + (min.toIntOrNull() ?: 0) * 60 +
            (s.toDoubleOrNull()?.toInt() ?: 0)
    }

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
}
