package app.navimuse.net

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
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

/**
 * Something to download from TIDAL: a song, an album, or everything by an artist. [atmos]: take
 * the Dolby Atmos version when that's what TIDAL has (Tidarr skips Dolby Atmos unless told).
 */
data class TidarrItem(val id: String, val kind: Kind, val title: String, val artist: String, val atmos: Boolean = false) {
    enum class Kind(val type: String) { TRACK("track"), ALBUM("album"), ARTIST("artist") }

    /** The TIDAL link Tidarr downloads from. */
    val url: String get() = "https://listen.tidal.com/${kind.type}/$id"
}

/** Where a download is in Tidarr's queue. */
enum class TidarrStatus { QUEUED, DOWNLOADING, PROCESSING, FINISHED, FAILED }

/**
 * Why Tidarr couldn't download something, read from its console output: [reason] in plain words,
 * and [kind], so the ones the app can fix are: one only in Dolby Atmos is sent again asking for
 * that, and a TIDAL sign-in that stopped working is offered to be signed in again.
 */
data class TidarrFailure(val kind: Kind, val reason: String) {
    enum class Kind { ATMOS_ONLY, SIGN_IN, PROTECTED, UNREADABLE, ERROR, UNKNOWN }
}

/**
 * Talks to Tidarr, to add downloads and read its queue: it never removes anything or changes
 * Tidarr's settings. Its TIDAL sign-in is only touched when you ask NaviMuse to sign Tidarr in to
 * TIDAL again ([signInToTidal]). Tidarr saves into your music folder; Navidrome picks new songs up
 * when it scans.
 */
class TidarrClient(private val http: OkHttpClient, private val login: TidarrLogin) {

    private fun url(path: String) = (login.baseUrl.trimEnd('/') + path).toHttpUrlOrNull()
        ?: throw IOException("That Tidarr address doesn't look right.")

    private class Answer(val code: Int, val body: String) {
        val denied get() = code == 401 || code == 403
    }

    private fun execute(request: Request.Builder): Answer = try {
        http.newCall(request.build()).execute().use { Answer(it.code, it.body?.string().orEmpty()) }
    } catch (e: IOException) {
        throw IOException("Can't reach Tidarr at ${login.baseUrl}. Is it running, and is the address right?", e)
    }

    private fun Answer.text(): String {
        if (code !in 200..299) throw IOException("Tidarr answered HTTP $code.")
        return body
    }

    /**
     * Sends [request], signed in the way this Tidarr takes: with nothing (no password set), the
     * API key, or a sign-in token from its password (kept until Tidarr stops taking it).
     */
    private suspend fun send(request: () -> Request.Builder): String = withContext(Dispatchers.IO) {
        val secret = login.apiKey.trim()
        tokens[login]?.let { token ->
            val r = execute(request().header("Authorization", "Bearer $token"))
            if (!r.denied) return@withContext r.text()
            tokens.remove(login)
        }
        val r = execute(if (secret.isEmpty()) request() else request().header("X-Api-Key", secret))
        if (!r.denied) return@withContext r.text()
        if (secret.isEmpty()) throw IOException("Tidarr has a password. Enter it, or Tidarr's API key, in Settings → Tidarr.")
        // Not an API key: maybe it's the password.
        val token = signIn(secret) ?: throw IOException("Tidarr didn't accept that password or API key.")
        tokens[login] = token
        val again = execute(request().header("Authorization", "Bearer $token"))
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
     * Adds [item] to Tidarr's download queue. Songs TIDAL only gives in Dolby Atmos fail the first
     * time (Tidarr skips Dolby Atmos unless told) and are sent again asking for it.
     */
    suspend fun add(item: TidarrItem) {
        send { Request.Builder().url(url("/api/save")).post(TidarrApi.saveBody(item).toString().toRequestBody(JSON)) }
    }

    /** Tidarr's settings (reading them also makes Tidarr load its TIDAL sign-in from disk again). */
    private suspend fun settings(): String = send { Request.Builder().url(url("/api/settings")).get() }

    /** Tidarr's TIDAL sign-in as its settings say. */
    suspend fun tidalSession(): TidarrApi.Session = TidarrApi.session(settings())

    /**
     * Signs Tidarr in to TIDAL again, the way Tidarr's own settings do: the sign-in that no longer
     * works is forgotten (only if there is one), then TIDAL gives a link ([onLink]) where you
     * approve Tidarr, like signing in a TV. Returns once Tidarr has its new sign-in; throws when
     * it ends without one. Cancelling stops it (Tidarr stops waiting when the stream closes).
     */
    suspend fun signInToTidal(onLink: (String) -> Unit): Unit = withContext(Dispatchers.IO) {
        val session = tidalSession() // also signs in to Tidarr with its password first
        if (session.signedIn) send { Request.Builder().url(url("/api/token")).delete() }
        val request = authorized(Request.Builder().url(url("/api/run-token")).get().header("Accept", "text/event-stream"))
        val waiting = http.newBuilder()
            .readTimeout(0, java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(SIGN_IN_MINUTES, java.util.concurrent.TimeUnit.MINUTES)
            .build()
        val call = waiting.newCall(request.build())
        val began = System.currentTimeMillis()
        val job = currentCoroutineContext()[kotlinx.coroutines.Job]
        val stop = job?.invokeOnCompletion { call.cancel() }
        try {
            call.execute().use { r ->
                if (r.code == 403) throw IOException("Tidarr didn't accept the password or API key in Settings → Tidarr.")
                if (!r.isSuccessful) throw IOException("Tidarr answered HTTP ${r.code}.")
                val source = r.body?.source() ?: throw IOException("Tidarr sent nothing.")
                var linked = false
                var loggedIn = false
                while (true) {
                    val line = source.readUtf8Line() ?: break
                    val text = TidarrApi.plainText(line.removePrefix("data:")).trim()
                    if (text.isEmpty()) continue
                    if (!linked) TidarrApi.signInLink(text)?.let {
                        linked = true
                        onLink(it)
                    }
                    when {
                        "Authenticated!" in text -> return@withContext
                        "Logged in!" in text -> loggedIn = true
                        "Already logged in" in text -> throw IOException("Tidarr says it's still signed in to TIDAL. Open Tidarr and sign out of TIDAL there first.")
                        "has expired" in text -> throw IOException("The TIDAL link ran out before it was approved. Try again.")
                        text.startsWith("closing") -> throw IOException("Tidarr's TIDAL sign-in stopped without signing in.")
                    }
                }
                if (!loggedIn) throw IOException(TidarrApi.cutOff(linked, (System.currentTimeMillis() - began) / 1000, login.baseUrl))
            }
        } finally {
            stop?.dispose()
        }
    }

    /** [request] with this Tidarr's sign-in: its token from the password, or the API key. */
    private fun authorized(request: Request.Builder): Request.Builder {
        val token = tokens[login]
        val secret = login.apiKey.trim()
        return when {
            token != null -> request.header("Authorization", "Bearer $token")
            secret.isNotEmpty() -> request.header("X-Api-Key", secret)
            else -> request
        }
    }

    /** What's in Tidarr's queue, by TIDAL id. */
    suspend fun queue(): Map<String, TidarrStatus> =
        // The whole queue: Tidarr 1.2.10 gives only the newest one when no limit is asked for.
        TidarrApi.queue(send { Request.Builder().url(url("/api/queue/list?limit=$QUEUE_LIMIT")).get() })

    /**
     * Why Tidarr couldn't download [id]: its console output for it (from the same stream Tidarr's
     * own page reads), put in plain words. Call after [queue], so a password sign-in is done.
     */
    suspend fun failure(id: String): TidarrFailure = withContext(Dispatchers.IO) {
        val u = url("/api/stream-item-output").newBuilder().addPathSegment(id).build()
        val request = authorized(Request.Builder().url(u).get().header("Accept", "text/event-stream"))
        // A stream that never ends: only its first message (the output so far) is read.
        val reader = http.newBuilder()
            .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
            .build()
        val data = reader.newCall(request.build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("Tidarr answered HTTP ${r.code}.")
            val source = r.body?.source() ?: throw IOException("Tidarr sent nothing.")
            var line: String? = source.readUtf8Line()
            while (line != null && !line.startsWith("data:")) line = source.readUtf8Line()
            line?.removePrefix("data:")?.trim().orEmpty()
        }
        TidarrApi.failure(TidarrApi.outputOf(data))
    }

    companion object {
        private val JSON = "application/json".toMediaType()

        /** Asked for explicitly: more than any queue has. */
        private const val QUEUE_LIMIT = 10_000

        /** How long a TIDAL sign-in waits for you to approve it (TIDAL's link lasts about five minutes). */
        private const val SIGN_IN_MINUTES = 10L

        /** Sign-in tokens from a Tidarr's password, by login. */
        private val tokens = java.util.concurrent.ConcurrentHashMap<TidarrLogin, String>()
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
            .put("artist", item.artist)
            // Tidarr's own setting otherwise (which skips Dolby Atmos).
            .apply { if (item.atmos) put("atmosFilter", "allow") },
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

    /** Tidarr's TIDAL sign-in: whether it has one, and when it runs out (seconds since 1970). */
    data class Session(val signedIn: Boolean, val expiresAt: Long?)

    fun session(json: String): Session {
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return Session(false, null)
        val auth = o.optJSONObject("tiddl_config")?.optJSONObject("auth")
        val token = auth?.optString("token").orEmpty()
        val signedIn = !o.optBoolean("noToken", token.isEmpty())
        val expires = auth?.optLong("expires_at", 0L)?.takeIf { it > 0 }
        return Session(signedIn, expires)
    }

    /**
     * Why a TIDAL sign-in ended without signing in when Tidarr said nothing more: the wait was cut
     * off ([seconds] in). Tidarr sends nothing while it waits for your approval, so anything in
     * front of it that closes quiet connections (a proxy for an https address usually gives 60 to
     * 100 seconds) ends the wait, and Tidarr stops the sign-in with it.
     */
    fun cutOff(linked: Boolean, seconds: Long, address: String): String {
        val local = address.startsWith("http://") && Regex("//(?:10\\.|192\\.168\\.|172\\.(?:1[6-9]|2\\d|3[01])\\.|[^/.:]+[:/]|[^/]*\\.local\\b)").containsMatchIn(address)
        if (!linked) return "The connection to Tidarr closed before TIDAL gave a link. Try again."
        return "The connection to Tidarr was cut after ${seconds}s, before TIDAL had your approval, so Tidarr stopped the sign-in." +
            if (local) {
                " Try again and approve it straight away."
            } else {
                " Something in front of Tidarr closes connections that wait that long. Approve it faster (have TIDAL signed in " +
                    "on the phone's browser first), or sign in through Tidarr's home address, like http://192.168.x.x:8484, in a browser."
            }
    }

    /** The link where you approve Tidarr's TIDAL sign-in, in tiddl's "Go to '…'" line. */
    fun signInLink(text: String): String? =
        Regex("https?://(?:link\\.tidal\\.com|[a-z.]*tidal\\.com/(?:link|device))[^\\s'\"]*", RegexOption.IGNORE_CASE).find(text)?.value

    /** The console output in one of Tidarr's output messages ({"id": …, "output": "…"}). */
    fun outputOf(data: String): String = runCatching { JSONObject(data).optString("output") }.getOrDefault("")

    private val ansi = Regex("\u001B\\[[0-9;?]*[A-Za-z]|\u001B\\]8;[^\u0007\u001B]*(?:\u0007|\u001B\\\\)")

    /** [text] without terminal colours and links. */
    fun plainText(text: String): String = text.replace(ansi, "")

    private val signInRefused = Regex("(?i)\\b401/11\\d{3}\\b|token has expired|token (?:is )?invalid")

    /** Why a download failed, from Tidarr's console output for it (tiddl's lines). */
    fun failure(output: String): TidarrFailure {
        val text = plainText(output)
        val lines = text.lines().map { it.trim() }
        fun tidalSaid(): String? = lines.firstOrNull { "API Error:" in it }
            ?.substringAfter("API Error:")?.substringBefore(" (")?.trim()?.trimEnd(',')
        return when {
            "due to Dolby Atmos filter" in text -> TidarrFailure(
                TidarrFailure.Kind.ATMOS_ONLY,
                "TIDAL only gave the Dolby Atmos version, and Tidarr is set to skip Dolby Atmos.",
            )
            // tiddl with no sign-in, or TIDAL turning it down (401 with an 11xxx code is about the sign-in;
            // 401/4005 is a song that isn't ready, which signing in wouldn't fix).
            "Not logged in" in text || signInRefused.containsMatchIn(text) ->
                TidarrFailure(TidarrFailure.Kind.SIGN_IN, "Tidarr isn't signed in to TIDAL any more.")
            "manifestMimeType" in text -> TidarrFailure(
                TidarrFailure.Kind.PROTECTED,
                "TIDAL sent Tidarr a protected stream it can't read. In Tidarr's settings, sign out of TIDAL and sign in again.",
            )
            "validation error" in text -> TidarrFailure(
                TidarrFailure.Kind.UNREADABLE,
                "Tidarr's downloader (tiddl) couldn't read TIDAL's answer for it. A Tidarr update usually fixes that.",
            )
            tidalSaid() != null -> TidarrFailure(TidarrFailure.Kind.ERROR, "TIDAL said: ${tidalSaid()}.")
            else -> lines.firstOrNull { "Error:" in it }
                ?.substringAfter("Error:")?.trim()?.takeIf { it.isNotEmpty() }
                ?.let { TidarrFailure(TidarrFailure.Kind.ERROR, "Tidarr said: ${it.take(200)}") }
                ?: TidarrFailure(TidarrFailure.Kind.UNKNOWN, "Open Tidarr to see why.")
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
