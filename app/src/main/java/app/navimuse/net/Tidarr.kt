package app.navimuse.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException

/** Your Tidarr (github.com/cstaelen/tidarr): its address and API key (Tidarr's settings dialog). */
data class TidarrLogin(val baseUrl: String, val apiKey: String)

/** Something to download from TIDAL: a song or an album. */
data class TidarrItem(val id: String, val kind: Kind, val title: String, val artist: String) {
    enum class Kind(val type: String) { TRACK("track"), ALBUM("album") }

    /** The TIDAL link Tidarr downloads from. */
    val url: String get() = "https://listen.tidal.com/${kind.type}/$id"
}

/** Where a download is in Tidarr's queue. */
enum class TidarrStatus { QUEUED, DOWNLOADING, PROCESSING, FINISHED, FAILED }

/**
 * Talks to Tidarr, and only to add downloads and read its queue: it never removes anything,
 * changes Tidarr's settings or touches its TIDAL sign-in. Tidarr saves into your music folder;
 * Navidrome picks new songs up when it scans.
 */
class TidarrClient(private val http: OkHttpClient, private val login: TidarrLogin) {

    private fun url(path: String) = (login.baseUrl.trimEnd('/') + path).toHttpUrlOrNull()
        ?: throw IOException("That Tidarr address doesn't look right.")

    private suspend fun send(request: Request.Builder): String = withContext(Dispatchers.IO) {
        val r = try {
            http.newCall(request.header("X-Api-Key", login.apiKey.trim()).build()).execute()
        } catch (e: IOException) {
            throw IOException("Can't reach Tidarr at ${login.baseUrl}. Is it running, and is the address right?", e)
        }
        r.use {
            when {
                it.code == 401 || it.code == 403 -> throw IOException("Tidarr didn't accept the API key. Copy it again from Tidarr's settings.")
                it.code !in 200..299 -> throw IOException("Tidarr answered HTTP ${it.code}.")
            }
            it.body?.string().orEmpty()
        }
    }

    /** Checks the address and key (reads Tidarr's settings, changes nothing). */
    suspend fun check() {
        send(Request.Builder().url(url("/api/settings")).get())
    }

    /** Adds [item] to Tidarr's download queue. */
    suspend fun add(item: TidarrItem) {
        val body = TidarrApi.saveBody(item).toString().toRequestBody(JSON)
        send(Request.Builder().url(url("/api/save")).post(body))
    }

    /** What's in Tidarr's queue, by TIDAL id. */
    suspend fun queue(): Map<String, TidarrStatus> =
        TidarrApi.queue(send(Request.Builder().url(url("/api/queue/list")).get()))

    companion object {
        private val JSON = "application/json".toMediaType()
    }
}

/** Tidarr's requests and answers, kept apart so they can be tested without Tidarr. */
object TidarrApi {
    fun saveBody(item: TidarrItem): JSONObject = JSONObject().put(
        "item",
        JSONObject()
            .put("id", item.id)
            .put("url", item.url)
            .put("type", item.kind.type)
            .put("status", "queue_download")
            // Shown in Tidarr's own queue.
            .put("title", item.title)
            .put("artist", item.artist),
    )

    /** The queue list's items ({"queue": [{"id", "status"}...]}, or a bare array) by id. */
    fun queue(json: String): Map<String, TidarrStatus> {
        val trimmed = json.trim()
        val items = when {
            trimmed.startsWith("[") -> org.json.JSONArray(trimmed)
            trimmed.startsWith("{") -> JSONObject(trimmed).optJSONArray("queue")
            else -> null
        } ?: return emptyMap()
        val out = LinkedHashMap<String, TidarrStatus>()
        for (i in 0 until items.length()) {
            val o = items.optJSONObject(i) ?: continue
            val id = o.opt("id")?.toString()?.takeIf { it.isNotBlank() } ?: continue
            out[id] = status(o.optString("status"))
        }
        return out
    }

    fun status(s: String): TidarrStatus = when (s) {
        "finished" -> TidarrStatus.FINISHED
        "error" -> TidarrStatus.FAILED
        "download" -> TidarrStatus.DOWNLOADING
        "queue_processing", "processing" -> TidarrStatus.PROCESSING
        else -> TidarrStatus.QUEUED
    }
}

/** Whether something on TIDAL is in your library already (by title and artist, loosely). */
object TidalMatch {
    fun inLibrary(track: TidalTrack, songs: List<Song>): Boolean {
        val title = plain(track.title)
        if (title.isEmpty()) return false
        return songs.any { s -> plain(s.title) == title && sameArtist(track.artists, s.artist) }
    }

    fun inLibrary(album: TidalAlbum, albums: List<Album>): Boolean {
        val title = plain(album.title)
        if (title.isEmpty()) return false
        return albums.any { a -> plain(a.name) == title && sameArtist(album.artists, a.artist) }
    }

    /** True when there's no artist to compare, or one of [names] is in [artist] (or it's in one). */
    private fun sameArtist(names: List<String>, artist: String): Boolean {
        val theirs = plain(artist)
        if (names.isEmpty() || theirs.isEmpty()) return true
        return names.map(::plain).any { n -> n.isNotEmpty() && (theirs.contains(n) || n.contains(theirs)) }
    }

    /** Lower case, without "(Remastered 2011)" or "[Explicit]", letters and digits only. */
    fun plain(s: String): String = s.lowercase()
        .replace(Regex("\\([^)]*\\)|\\[[^]]*]"), " ")
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
        .trim()
}
