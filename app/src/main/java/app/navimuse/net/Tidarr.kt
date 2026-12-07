package app.navimuse.net

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException

/**
 * Your Tidarr (github.com/cstaelen/tidarr): its address, and [apiKey]: Tidarr's API key
 * (Settings → Authentication), its password (ADMIN_PASSWORD), or empty when it has no password.
 */
data class TidarrLogin(val baseUrl: String, val apiKey: String)

/** Something to download from TIDAL: a song, an album, or everything by an artist. */
data class TidarrItem(val id: String, val kind: Kind, val title: String, val artist: String) {
    enum class Kind(val type: String) { TRACK("track"), ALBUM("album"), ARTIST("artist") }

    /** The TIDAL link Tidarr downloads from. */
    val url: String get() = "https://listen.tidal.com/${kind.type}/$id"
}

/**
 * Where a download is in Tidarr's queue. [AI_MADE]: never sent, because TIDAL marks it as
 * AI-made (the app's own, not Tidarr's).
 */
enum class TidarrStatus { QUEUED, DOWNLOADING, PROCESSING, FINISHED, FAILED, AI_MADE }

/** Thrown instead of sending something TIDAL marks as AI-made: it's never downloaded. */
class AiMadeException(val title: String) : IOException("TIDAL marks $title as AI-made, so it isn't downloaded.")

/**
 * Talks to Tidarr, and only to add downloads and read its queue: it never removes anything,
 * changes Tidarr's settings or touches its TIDAL sign-in. Tidarr saves into your music folder;
 * Navidrome picks new songs up when it scans.
 *
 * Nothing AI-made is ever added: before each download, TIDAL is asked (through Tidarr's own
 * TIDAL sign-in) whether it marks the song, the album or any song on it, or the artist as
 * AI-made. If it does, or the answer can't be had, nothing is sent.
 */
class TidarrClient(private val http: OkHttpClient, private val login: TidarrLogin) {

    private fun url(path: String) = (login.baseUrl.trimEnd('/') + path).toHttpUrlOrNull()
        ?: throw IOException("That Tidarr address doesn't look right.")

    /**
     * [tidal]: a request passed on to TIDAL by Tidarr, where 401 means Tidarr's TIDAL sign-in ran
     * out (Tidarr itself refuses with 403).
     */
    private class Answer(val code: Int, val body: String, val tidal: Boolean = false) {
        val denied get() = code == 403 || (code == 401 && !tidal)
    }

    private fun execute(request: Request.Builder, tidal: Boolean = false): Answer = try {
        http.newCall(request.build()).execute().use { Answer(it.code, it.body?.string().orEmpty(), tidal) }
    } catch (e: IOException) {
        throw IOException("Can't reach Tidarr at ${login.baseUrl}. Is it running, and is the address right?", e)
    }

    private fun Answer.text(): String {
        if (tidal && code == 401) throw IOException("Tidarr isn't signed in to TIDAL any more. Sign in again in Tidarr's settings.")
        if (tidal && code !in 200..299) throw IOException("TIDAL answered HTTP $code through Tidarr.")
        if (code !in 200..299) throw IOException("Tidarr answered HTTP $code.")
        return body
    }

    /**
     * Sends [request], signed in the way this Tidarr takes: with nothing (no password set), the
     * API key, or a sign-in token from its password (kept until Tidarr stops taking it).
     */
    private suspend fun send(tidal: Boolean = false, request: () -> Request.Builder): String = withContext(Dispatchers.IO) {
        val secret = login.apiKey.trim()
        tokens[login]?.let { token ->
            val r = execute(request().header("Authorization", "Bearer $token"), tidal)
            if (!r.denied) return@withContext r.text()
            tokens.remove(login)
        }
        val r = execute(if (secret.isEmpty()) request() else request().header("X-Api-Key", secret), tidal)
        if (!r.denied) return@withContext r.text()
        if (secret.isEmpty()) throw IOException("Tidarr has a password. Enter it, or Tidarr's API key, in Settings → Tidarr.")
        // Not an API key: maybe it's the password.
        val token = signIn(secret) ?: throw IOException("Tidarr didn't accept that password or API key.")
        tokens[login] = token
        val again = execute(request().header("Authorization", "Bearer $token"), tidal)
        if (again.denied) throw IOException("Tidarr didn't accept that password or API key.")
        again.text()
    }

    /** Signs in with Tidarr's password; its token, or null if Tidarr says no. */
    private fun signIn(password: String): String? {
        val body = JSONObject().put("password", password).toString().toRequestBody(JSON)
        val r = execute(Request.Builder().url(url("/api/auth")).post(body))
        if (r.code !in 200..299) return null
        return TidarrApi.token(r.body)
    }

    /** Checks the address and sign-in (reads Tidarr's settings, changes nothing). */
    suspend fun check() {
        send { Request.Builder().url(url("/api/settings")).get() }
    }

    /**
     * Adds [item] to Tidarr's download queue, unless TIDAL marks it as AI-made ([AiMadeException]).
     * When that can't be checked, it isn't sent either.
     */
    suspend fun add(item: TidarrItem) {
        val aiMade = try {
            isAiMade(item)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw IOException("Couldn't check with TIDAL whether ${item.title} is AI-made, so it wasn't sent. ${e.message.orEmpty()}".trim(), e)
        }
        if (aiMade) throw AiMadeException(item.title)
        send { Request.Builder().url(url("/api/save")).post(TidarrApi.saveBody(item).toString().toRequestBody(JSON)) }
    }

    /**
     * Whether TIDAL marks [item] as AI-made: the song; the album or any song on it; or the artist.
     * TIDAL's apps show these with an "AI" badge. Asked through Tidarr, with its TIDAL sign-in.
     */
    suspend fun isAiMade(item: TidarrItem): Boolean {
        val country = country()
        suspend fun tidal(vararg path: String, limit: Int? = null): String {
            val u = url("/proxy/tidal/v1").newBuilder().apply {
                path.forEach { addPathSegment(it) }
                addQueryParameter("countryCode", country)
                addQueryParameter("deviceType", "BROWSER")
                addQueryParameter("locale", "en_US")
                limit?.let { addQueryParameter("limit", it.toString()) }
            }.build()
            return send(tidal = true) { Request.Builder().url(u).get() }
        }
        return when (item.kind) {
            TidarrItem.Kind.TRACK -> TidarrApi.aiMade(tidal("tracks", item.id))
            TidarrItem.Kind.ALBUM -> TidarrApi.aiMade(tidal("albums", item.id)) ||
                TidarrApi.anyAiMade(tidal("albums", item.id, "tracks", limit = 100))
            TidarrItem.Kind.ARTIST -> TidarrApi.aiMade(tidal("artists", item.id))
        }
    }

    /** The country Tidarr's TIDAL account is in (TIDAL's answers depend on it); asked once. */
    private suspend fun country(): String =
        countries[login] ?: TidarrApi.country(send { Request.Builder().url(url("/api/settings")).get() }).also { countries[login] = it }

    /** What's in Tidarr's queue, by TIDAL id. */
    suspend fun queue(): Map<String, TidarrStatus> =
        TidarrApi.queue(send { Request.Builder().url(url("/api/queue/list")).get() })

    companion object {
        private val JSON = "application/json".toMediaType()

        /** Sign-in tokens from a Tidarr's password, by login. */
        private val tokens = java.util.concurrent.ConcurrentHashMap<TidarrLogin, String>()

        /** The country of each Tidarr's TIDAL account, by login. */
        private val countries = java.util.concurrent.ConcurrentHashMap<TidarrLogin, String>()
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

    /** The country code in Tidarr's settings (tiddl_config.auth.country_code); "US" when it has none. */
    fun country(json: String): String =
        runCatching { JSONObject(json).optJSONObject("tiddl_config")?.optJSONObject("auth")?.optString("country_code") }
            .getOrNull()?.trim()?.uppercase()?.takeIf { it.length == 2 && it.all { c -> c in 'A'..'Z' } } ?: "US"

    /**
     * Whether a TIDAL song, album or artist (its v1 answer) is marked AI-made: {"id": …, "ai": true}.
     * An answer that isn't one of those is an error, so nothing is sent on a guess.
     */
    fun aiMade(json: String): Boolean {
        val o = runCatching { JSONObject(json) }.getOrNull()
        if (o == null || !o.has("id")) throw IOException("TIDAL's answer didn't look right.")
        return o.optBoolean("ai", false)
    }

    /** Whether any song in a TIDAL list ({"items": [song…]} or [{"item": song}…]) is marked AI-made. */
    fun anyAiMade(json: String): Boolean {
        val items = runCatching { JSONObject(json).optJSONArray("items") }.getOrNull()
            ?: throw IOException("TIDAL's answer didn't look right.")
        return (0 until items.length()).any { i ->
            val o = items.optJSONObject(i) ?: return@any false
            (o.optJSONObject("item") ?: o).optBoolean("ai", false)
        }
    }

    /** The token in Tidarr's sign-in answer ({"status": "ok", "token": "…"}), if there is one. */
    fun token(json: String): String? =
        runCatching { JSONObject(json).optString("token") }.getOrNull()?.takeIf { it.isNotBlank() && it != "null" }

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

    /** [albums] that aren't in [library] (so downloading them can't make duplicates). */
    fun missing(albums: List<TidalAlbum>, library: List<Album>): List<TidalAlbum> =
        albums.filterNot { inLibrary(it, library) }.distinctBy { plain(it.title) }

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
