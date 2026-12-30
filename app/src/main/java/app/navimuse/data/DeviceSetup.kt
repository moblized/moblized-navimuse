package app.navimuse.data

import app.navimuse.net.AudioMuseLogin
import app.navimuse.net.ShareLogin
import app.navimuse.net.TidalLogin
import app.navimuse.net.TidarrLogin
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.Deflater
import java.util.zip.Inflater
import org.json.JSONArray
import org.json.JSONObject

/**
 * Everything NaviMuse is set up with, packed into one code (shown as a QR code) so another device
 * can be set up by scanning it: the Navidrome login, AudioMuse-AI, TIDAL, Tidarr, the NAS Trash
 * folder and the settings. Passwords are in it, so it's only shown on request and kept off
 * screenshots. A custom theme and an icon pack are per device and stay behind.
 */
object DeviceSetup {
    const val PREFIX = "navimuse-setup:1:"

    /** The Navidrome server, and the login for it unless it was left out ([username] blank). */
    data class Server(val url: String, val username: String, val password: String) {
        val hasLogin: Boolean get() = username.isNotBlank()
    }

    data class Setup(
        val server: Server? = null,
        val audioMuse: AudioMuseLogin? = null,
        val tidal: TidalLogin? = null,
        val tidarr: TidarrLogin? = null,
        val share: ShareLogin? = null,
        val settings: JSONObject? = null,
    ) {
        /** What's in it besides the Navidrome login. */
        val parts: Set<Part>
            get() = buildSet {
                if (audioMuse != null) add(Part.AUDIOMUSE)
                if (tidal != null) add(Part.TIDAL)
                if (tidarr != null) add(Part.TIDARR)
                if (share != null) add(Part.SHARE)
                if (settings != null) add(Part.SETTINGS)
            }

        /** The same setup with only [chosen] left in (and the Navidrome server, as it is). */
        fun only(chosen: Set<Part>): Setup = Setup(
            server = server,
            audioMuse = audioMuse.takeIf { Part.AUDIOMUSE in chosen },
            tidal = tidal.takeIf { Part.TIDAL in chosen },
            tidarr = tidarr.takeIf { Part.TIDARR in chosen },
            share = share.takeIf { Part.SHARE in chosen },
            settings = settings.takeIf { Part.SETTINGS in chosen },
        )
    }

    /** What can be picked to go in a code. [short] is how it's named once copied. */
    enum class Part(val label: String, val short: String, val detail: String) {
        AUDIOMUSE("AudioMuse-AI", "AudioMuse-AI", "Mood search. Its token has admin rights on AudioMuse-AI."),
        TIDAL("TIDAL app", "TIDAL", "TIDAL in Search, imports and new releases."),
        TIDARR("Tidarr", "Tidarr", "Downloads from TIDAL to your server."),
        SHARE("Music folder (NAS)", "the music folder", "For the Trash, which only admins can use. Holds your NAS password."),
        SETTINGS("Settings and look", "the settings", "Replaces the settings on their phone with yours."),
    }

    /** [setup] as a code: "navimuse-setup:1:" and the compressed JSON, URL-safe base64. */
    fun encode(setup: Setup): String {
        val json = JSONObject().put("v", 1)
        setup.server?.let { json.put("server", JSONObject().put("url", it.url).put("user", it.username).put("pass", it.password)) }
        setup.audioMuse?.let { json.put("audioMuse", JSONObject().put("url", it.baseUrl).put("token", it.token).put("server", it.serverName)) }
        setup.tidal?.let { json.put("tidal", JSONObject().put("id", it.clientId).put("secret", it.clientSecret)) }
        setup.tidarr?.let { json.put("tidarr", JSONObject().put("url", it.baseUrl).put("key", it.apiKey)) }
        setup.share?.let {
            json.put(
                "share",
                JSONObject().put("server", it.server).put("share", it.share).put("folder", it.folder)
                    .put("user", it.username).put("pass", it.password),
            )
        }
        setup.settings?.let { json.put("settings", it) }
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(deflate(json.toString().toByteArray()))
    }

    /** The setup in [text] (a scanned code, or text with one in it), or null if there's none. */
    fun decode(text: String): Setup? {
        val start = text.indexOf(PREFIX).takeIf { it >= 0 } ?: return null
        val body = text.substring(start + PREFIX.length).trim().takeWhile { !it.isWhitespace() }
        val json = runCatching {
            JSONObject(String(inflate(Base64.getUrlDecoder().decode(body))))
        }.getOrNull() ?: return null
        fun JSONObject.str(name: String) = optString(name).takeIf { it != "null" }.orEmpty()
        return Setup(
            server = json.optJSONObject("server")?.let { o ->
                // Without a username: just the address (the other device signs in with its own account).
                Server(o.str("url"), o.str("user"), o.str("pass")).takeIf { it.url.isNotBlank() }
            },
            audioMuse = json.optJSONObject("audioMuse")?.let { o ->
                AudioMuseLogin(o.str("url"), o.str("token"), o.str("server")).takeIf { it.baseUrl.isNotBlank() }
            },
            tidal = json.optJSONObject("tidal")?.let { o -> TidalLogin(o.str("id"), o.str("secret")).takeIf { it.clientId.isNotBlank() } },
            tidarr = json.optJSONObject("tidarr")?.let { o -> TidarrLogin(o.str("url"), o.str("key")).takeIf { it.baseUrl.isNotBlank() } },
            share = json.optJSONObject("share")?.let { o ->
                ShareLogin(o.str("server"), o.str("share"), o.str("folder"), o.str("user"), o.str("pass")).takeIf { it.server.isNotBlank() }
            },
            settings = json.optJSONObject("settings"),
        )
    }

    /** In a code's settings: only what's changed from NaviMuse's defaults is listed. */
    private const val COMPACT = "compact"

    /**
     * [s] as JSON, for the code: everything but the custom theme and icon pack (they're per device).
     * Only what differs from the defaults is listed: all of it made a QR code too fine for a phone
     * camera to read off a screen.
     */
    fun settingsJson(s: Settings): JSONObject {
        val out = changed(allSettings(s), allSettings(Settings()))
        // The look is JSON inside the JSON: the same goes for it.
        if (out.has("look")) out.put("look", changed(JSONObject(s.look.toJson()), JSONObject(Look().toJson())).toString())
        return out.put(COMPACT, true)
    }

    /** What's in [o] that isn't the same in [defaults]. */
    private fun changed(o: JSONObject, defaults: JSONObject): JSONObject {
        val out = JSONObject()
        o.keys().forEach { k -> if (o.get(k).toString() != defaults.opt(k)?.toString()) out.put(k, o.get(k)) }
        return out
    }

    private fun allSettings(s: Settings): JSONObject = JSONObject()
        .put("theme", s.theme.name)
        .put("wifiQuality", s.wifiQuality.name)
        .put("mobileQuality", s.mobileQuality.name)
        .put("scrobble", s.scrobble)
        .put("mixSize", s.mixSize)
        .put("autoRadio", s.autoRadio)
        .put("crossfadeSeconds", s.crossfadeSeconds)
        .put("crossfadeAlbums", s.crossfadeAlbums)
        .put("pauseFadeMs", s.pauseFadeMs)
        .put("sameVolume", s.sameVolume)
        .put("skipLearning", s.skipLearning)
        .put("skipStrength", s.skipStrength)
        .put("mixGroups", s.mixGroups)
        .put("mixFamiliar", s.mixFamiliar)
        .put("mixChange", s.mixChange)
        .put("trashAutoEmpty", s.trashAutoEmpty)
        .put("downloadQuality", s.downloadQuality.name)
        .put("downloadWifiOnly", s.downloadWifiOnly)
        .put("autoDownloadFavourites", s.autoDownloadFavourites)
        .put("autoDownloadPlaylists", JSONArray(s.autoDownloadPlaylists.toList()))
        .put("autoUpdate", s.autoUpdate)
        .put("detailsStyle", s.detailsStyle.name)
        .put("look", s.look.toJson())
        .put("autoCache", s.autoCache)
        .put("cacheWholeSong", s.cacheWholeSong)
        .put("cacheAhead", s.cacheAhead)
        .put("cacheAheadMobile", s.cacheAheadMobile)
        .put("cacheDailyMixes", s.cacheDailyMixes)
        .put("cacheLimitMb", s.cacheLimitMb)

    /**
     * [base] with the settings in [o] put in. In a compact code, anything missing is the default;
     * in one from an older NaviMuse, it stays as it is.
     */
    fun applySettings(o: JSONObject, base: Settings): Settings =
        if (o.optBoolean(COMPACT)) putIn(o, putIn(allSettings(Settings()), base)) else putIn(o, base)

    private fun putIn(o: JSONObject, base: Settings): Settings {
        fun bool(name: String, d: Boolean) = if (o.has(name)) o.optBoolean(name, d) else d
        fun int(name: String, d: Int) = if (o.has(name)) o.optInt(name, d) else d
        return base.copy(
            theme = enumOr(o.optString("theme"), base.theme),
            wifiQuality = enumOr(o.optString("wifiQuality"), base.wifiQuality),
            mobileQuality = enumOr(o.optString("mobileQuality"), base.mobileQuality),
            scrobble = bool("scrobble", base.scrobble),
            mixSize = int("mixSize", base.mixSize),
            autoRadio = bool("autoRadio", base.autoRadio),
            crossfadeSeconds = int("crossfadeSeconds", base.crossfadeSeconds).coerceIn(0, app.navimuse.playback.Fade.MAX_CROSSFADE_SECONDS),
            crossfadeAlbums = bool("crossfadeAlbums", base.crossfadeAlbums),
            pauseFadeMs = int("pauseFadeMs", base.pauseFadeMs).coerceIn(0, app.navimuse.playback.Fade.MAX_PAUSE_FADE_MS),
            sameVolume = bool("sameVolume", base.sameVolume),
            skipLearning = bool("skipLearning", base.skipLearning),
            skipStrength = int("skipStrength", base.skipStrength).coerceIn(1, 3),
            mixGroups = bool("mixGroups", base.mixGroups),
            mixFamiliar = int("mixFamiliar", base.mixFamiliar).coerceIn(0, 100),
            mixChange = int("mixChange", base.mixChange).coerceIn(0, 100),
            trashAutoEmpty = bool("trashAutoEmpty", base.trashAutoEmpty),
            downloadQuality = enumOr(o.optString("downloadQuality"), base.downloadQuality),
            downloadWifiOnly = bool("downloadWifiOnly", base.downloadWifiOnly),
            autoDownloadFavourites = bool("autoDownloadFavourites", base.autoDownloadFavourites),
            autoDownloadPlaylists = o.optJSONArray("autoDownloadPlaylists")
                ?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }.toSet() }
                ?: base.autoDownloadPlaylists,
            autoUpdate = bool("autoUpdate", base.autoUpdate),
            detailsStyle = enumOr(o.optString("detailsStyle"), base.detailsStyle),
            look = o.optString("look").takeIf { it.isNotBlank() && it != "null" }?.let { Look.fromJson(it) } ?: base.look,
            autoCache = bool("autoCache", base.autoCache),
            cacheWholeSong = bool("cacheWholeSong", base.cacheWholeSong),
            cacheAhead = int("cacheAhead", base.cacheAhead),
            cacheAheadMobile = bool("cacheAheadMobile", base.cacheAheadMobile),
            cacheDailyMixes = bool("cacheDailyMixes", base.cacheDailyMixes),
            cacheLimitMb = int("cacheLimitMb", base.cacheLimitMb),
        )
    }

    private inline fun <reified E : Enum<E>> enumOr(name: String?, default: E): E =
        runCatching { enumValueOf<E>(name ?: "") }.getOrDefault(default)

    private fun deflate(bytes: ByteArray): ByteArray {
        val d = Deflater(Deflater.BEST_COMPRESSION)
        d.setInput(bytes)
        d.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        while (!d.finished()) out.write(buf, 0, d.deflate(buf))
        d.end()
        return out.toByteArray()
    }

    private fun inflate(bytes: ByteArray): ByteArray {
        val i = Inflater()
        i.setInput(bytes)
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        while (!i.finished()) {
            val n = i.inflate(buf)
            if (n == 0 && (i.needsInput() || i.needsDictionary())) break
            out.write(buf, 0, n)
        }
        i.end()
        // Far bigger than any setup: not one.
        require(out.size() < 256 * 1024)
        return out.toByteArray()
    }
}
