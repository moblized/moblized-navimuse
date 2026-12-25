package app.navimuse.data

import app.navimuse.playback.EarbudProfile
import app.navimuse.playback.Fade
import android.content.Context
import android.content.SharedPreferences
import app.navimuse.net.AudioMuseLogin
import app.navimuse.net.ServerLogin
import app.navimuse.net.SubsonicAuth

enum class ThemeMode(val label: String) { SYSTEM("Follow phone"), LIGHT("Light"), DARK("Dark") }

/** How the audio details under the seek bar read. */
enum class DetailsStyle(val label: String, val example: String) {
    TIDAL("Like Tidal", "16-BIT 44.1kHZ FLAC"),
    SYMFONIUM("Like Symfonium", "FLAC • 1,411 kb/s • 44.1 kHz"),
    OFF("Off", "Hidden"),
}

/** Streaming quality. 0 = the original file, untouched. */
enum class Quality(val kbps: Int, val label: String) {
    ORIGINAL(0, "Original"),
    HIGH(320, "High (320 kbps)"),
    NORMAL(192, "Normal (192 kbps)"),
    SAVER(128, "Data saver (128 kbps)"),
}

data class Settings(
    val theme: ThemeMode = ThemeMode.DARK,
    val wifiQuality: Quality = Quality.ORIGINAL,
    val mobileQuality: Quality = Quality.NORMAL,
    val scrobble: Boolean = true,
    val mixSize: Int = 50,
    /** When the queue runs out (its last song, a single, a one-song album), add radio and keep going. */
    val autoRadio: Boolean = true,
    /** Seconds the end of a song fades into the next (0: off). */
    val crossfadeSeconds: Int = 5,
    /** Crossfade between songs of the same album too (off: an album plays without gaps or fades). */
    val crossfadeAlbums: Boolean = false,
    /** Milliseconds pausing, playing and skipping fade instead of cutting (0: off). */
    val pauseFadeMs: Int = 300,
    /** Every song at the same volume: louder ones turned down to match (measured from each song). */
    val sameVolume: Boolean = true,
    /** With a USB DAC plugged in: untouched originals at full precision (see HiFi). */
    val hiFi: Boolean = false,
    /** Earbud tuning: a correction and your own equalizer while the earbuds play (see Tuning). */
    val tuning: Boolean = false,
    val tuningProfile: EarbudProfile = EarbudProfile.ORATORY,
    /** The earbuds to tune, by Bluetooth name; blank: any WF-1000XM5. */
    val tuningDevice: String = "",
    /** Your own equalizer (dB), one for each of Tuning.HZ; empty: flat. */
    val tuningGains: List<Float> = emptyList(),
    /** Daily Mixes play songs you skip in them less (see SkipMemory). */
    val skipLearning: Boolean = true,
    /** How much each skip counts: 1 gentle, 2 normal, 3 strong. */
    val skipStrength: Int = 2,
    /** Daily Mixes group artists that sound alike, one mix per group (off: one artist per mix). */
    val mixGroups: Boolean = true,
    /** Percent of each Daily Mix that's songs you know; the rest are new to you. */
    val mixFamiliar: Int = 60,
    /** Percent of each Daily Mix that changes from one day to the next. */
    val mixChange: Int = 50,
    /** Delete songs for good once they've been in the NAS Trash for 30 days. */
    val trashAutoEmpty: Boolean = true,
    /** Quality songs are saved at for offline play. */
    val downloadQuality: Quality = Quality.ORIGINAL,
    val downloadWifiOnly: Boolean = true,
    /** Download every favourite song, and new ones as you add them. */
    val autoDownloadFavourites: Boolean = false,
    /** Playlists kept downloaded, including songs added to them later. */
    val autoDownloadPlaylists: Set<String> = emptySet(),
    /** Check GitHub for new versions twice a day and download them. */
    val autoUpdate: Boolean = true,
    /** Play Dolby Atmos and surround songs untouched on this device (off: a stereo copy instead). */
    val dolbyOriginal: Boolean = true,
    /** Turns Dolby Atmos and surround songs up on this device (dB), on top of Same volume. */
    val dolbyExtraDb: Int = 0,
    /** Imported Symfonium / Material colour theme in use, or null for NaviMuse's own colours. */
    val themeId: String? = null,
    /** Symfonium icon pack in use ("<package>/<pack id>"), or null for NaviMuse's own icons. */
    val iconPack: String? = null,
    val detailsStyle: DetailsStyle = DetailsStyle.TIDAL,
    /** Everything chosen in Settings → Customize. */
    val look: Look = Look(),
    /** Keep played and upcoming songs in the phone's cache automatically. */
    val autoCache: Boolean = true,
    /** Cache each song in full as it plays, even if you skip it partway. */
    val cacheWholeSong: Boolean = true,
    /** How many of the next songs in the queue to cache in full. */
    val cacheAhead: Int = 5,
    /** Cache ahead on mobile data too (otherwise only on Wi-Fi). */
    val cacheAheadMobile: Boolean = false,
    /** Keep each day's Daily Mixes in the cache as soon as they're made. */
    val cacheDailyMixes: Boolean = true,
    /** Most the cache may use, in MB; the least recently played songs go first. */
    val cacheLimitMb: Int = 2048,
)

/** Saved logins and settings, in plain SharedPreferences (the secrets inside are encrypted). */
class Store(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("navimuse", Context.MODE_PRIVATE)

    /** One random salt per install, so album-art and stream links stay the same and can be cached. */
    private val mediaSalt: String
        get() = prefs.getString("mediaSalt", null) ?: SubsonicAuth.newSalt().also {
            prefs.edit().putString("mediaSalt", it).apply()
        }

    fun server(): ServerLogin? {
        val url = prefs.getString("serverUrl", null) ?: return null
        val user = prefs.getString("username", null) ?: return null
        val pass = prefs.getString("password", null)?.let { SecretBox.decrypt(it) } ?: return null
        return ServerLogin(url, user, pass, mediaSalt)
    }

    fun saveServer(baseUrl: String, username: String, password: String) {
        prefs.edit()
            .putString("serverUrl", baseUrl)
            .putString("username", username)
            .putString("password", SecretBox.encrypt(password))
            .apply()
        saveAccount(Account(baseUrl, username, password))
    }

    /** A Navidrome account signed in to on this phone, to switch back to. */
    data class Account(val baseUrl: String, val username: String, val password: String) {
        val key: String get() = "$username@$baseUrl"
    }

    /** Every account signed in to here (the one in use too), oldest first. */
    fun accounts(): List<Account> {
        val saved = runCatching {
            val a = org.json.JSONArray(prefs.getString("accounts", "[]"))
            (0 until a.length()).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                val pass = SecretBox.decrypt(o.optString("password")) ?: return@mapNotNull null
                Account(o.optString("url"), o.optString("user"), pass).takeIf { it.baseUrl.isNotBlank() && it.username.isNotBlank() }
            }
        }.getOrDefault(emptyList())
        // From before there were several: the one signed in.
        val current = server()?.let { Account(it.baseUrl, it.username, it.password) }
        return if (current != null && saved.none { it.key == current.key }) saved + current else saved
    }

    private fun saveAccounts(list: List<Account>) {
        val a = org.json.JSONArray()
        list.forEach { acc ->
            a.put(org.json.JSONObject().put("url", acc.baseUrl).put("user", acc.username).put("password", SecretBox.encrypt(acc.password)))
        }
        prefs.edit().putString("accounts", a.toString()).apply()
    }

    /** Adds [account], or updates its password. */
    fun saveAccount(account: Account) {
        val list = accounts()
        saveAccounts(if (list.any { it.key == account.key }) list.map { if (it.key == account.key) account else it } else list + account)
    }

    fun removeAccount(key: String) {
        saveAccounts(accounts().filterNot { it.key == key })
        prefs.edit().remove("admin:$key").remove("tastesPending:$key").remove("tasteGenres:$key").apply()
    }

    /** Whether to ask account [key] what it listens to: it just signed in on this phone. */
    fun tastesPending(key: String): Boolean = prefs.getBoolean("tastesPending:$key", false)

    fun setTastesPending(key: String, pending: Boolean) {
        prefs.edit().putBoolean("tastesPending:$key", pending).apply()
    }

    /** Genres account [key] picked as what it listens to (its artists are its favourites on the server). */
    fun tasteGenres(key: String): List<String> =
        runCatching {
            val a = org.json.JSONArray(prefs.getString("tasteGenres:$key", null) ?: return emptyList())
            (0 until a.length()).map { a.getString(it) }
        }.getOrDefault(emptyList())

    fun saveTasteGenres(key: String, genres: List<String>) {
        prefs.edit().putString("tasteGenres:$key", org.json.JSONArray(genres).toString()).apply()
    }

    /** Whether account [key] was a Navidrome admin when last asked (null: never asked). */
    fun knownAdmin(key: String): Boolean? = prefs.getString("admin:$key", null)?.toBooleanStrictOrNull()

    fun saveKnownAdmin(key: String, admin: Boolean) {
        prefs.edit().putString("admin:$key", admin.toString()).apply()
    }

    fun clearServer() {
        prefs.edit().remove("serverUrl").remove("username").remove("password").apply()
    }

    fun audioMuse(): AudioMuseLogin? {
        val url = prefs.getString("amUrl", null)?.takeIf { it.isNotBlank() } ?: return null
        val token = prefs.getString("amToken", null)?.let { SecretBox.decrypt(it) }.orEmpty()
        return AudioMuseLogin(url, token, prefs.getString("amServer", null).orEmpty())
    }

    fun saveAudioMuse(login: AudioMuseLogin?) {
        val e = prefs.edit()
        if (login == null) {
            e.remove("amUrl").remove("amToken").remove("amServer")
        } else {
            e.putString("amUrl", login.baseUrl)
                .putString("amToken", if (login.token.isBlank()) null else SecretBox.encrypt(login.token))
                .putString("amServer", login.serverName)
        }
        e.apply()
    }

    /** Your own TIDAL developer app, for reading public TIDAL playlists to import. */
    fun tidal(): app.navimuse.net.TidalLogin? {
        val id = prefs.getString("tidalId", null)?.takeIf { it.isNotBlank() } ?: return null
        val secret = prefs.getString("tidalSecret", null)?.let { SecretBox.decrypt(it) }.orEmpty()
        return app.navimuse.net.TidalLogin(id, secret)
    }

    fun saveTidal(login: app.navimuse.net.TidalLogin?) {
        val e = prefs.edit()
        if (login == null || login.clientId.isBlank()) {
            e.remove("tidalId").remove("tidalSecret")
        } else {
            e.putString("tidalId", login.clientId.trim()).putString("tidalSecret", SecretBox.encrypt(login.clientSecret.trim()))
        }
        e.apply()
    }

    /** Your Tidarr, for downloading from TIDAL in Search. */
    fun tidarr(): app.navimuse.net.TidarrLogin? {
        val url = prefs.getString("tidarrUrl", null)?.takeIf { it.isNotBlank() } ?: return null
        val key = prefs.getString("tidarrKey", null)?.let { SecretBox.decrypt(it) }.orEmpty()
        return app.navimuse.net.TidarrLogin(url, key)
    }

    fun saveTidarr(login: app.navimuse.net.TidarrLogin?) {
        val e = prefs.edit()
        if (login == null || login.baseUrl.isBlank()) {
            e.remove("tidarrUrl").remove("tidarrKey")
        } else {
            e.putString("tidarrUrl", login.baseUrl.trim())
                .putString("tidarrKey", login.apiKey.trim().takeIf { it.isNotEmpty() }?.let { SecretBox.encrypt(it) })
        }
        e.apply()
    }

    /** Your music folder on the NAS over SMB, where deleted songs are moved to a Trash folder. */
    fun share(): app.navimuse.net.ShareLogin? {
        val server = prefs.getString("smbServer", null)?.takeIf { it.isNotBlank() } ?: return null
        return app.navimuse.net.ShareLogin(
            server = server,
            share = prefs.getString("smbShare", "").orEmpty(),
            folder = prefs.getString("smbFolder", "").orEmpty(),
            username = prefs.getString("smbUser", "").orEmpty(),
            password = prefs.getString("smbPassword", null)?.let { SecretBox.decrypt(it) }.orEmpty(),
        )
    }

    fun saveShare(login: app.navimuse.net.ShareLogin?) {
        val e = prefs.edit()
        if (login == null) {
            e.remove("smbServer").remove("smbShare").remove("smbFolder").remove("smbUser").remove("smbPassword")
        } else {
            e.putString("smbServer", login.server.trim()).putString("smbShare", login.share.trim())
                .putString("smbFolder", login.folder.trim()).putString("smbUser", login.username.trim())
                .putString("smbPassword", SecretBox.encrypt(login.password))
        }
        e.apply()
    }

    fun settings(): Settings = Settings(
        theme = enumOr(prefs.getString("theme", null), ThemeMode.DARK),
        wifiQuality = enumOr(prefs.getString("wifiQuality", null), Quality.ORIGINAL),
        mobileQuality = enumOr(prefs.getString("mobileQuality", null), Quality.NORMAL),
        scrobble = prefs.getBoolean("scrobble", true),
        mixSize = prefs.getInt("mixSize", 50),
        autoRadio = prefs.getBoolean("autoRadio", true),
        crossfadeSeconds = prefs.getInt("crossfadeSeconds", 5).coerceIn(0, Fade.MAX_CROSSFADE_SECONDS),
        crossfadeAlbums = prefs.getBoolean("crossfadeAlbums", false),
        pauseFadeMs = prefs.getInt("pauseFadeMs", 300).coerceIn(0, Fade.MAX_PAUSE_FADE_MS),
        sameVolume = prefs.getBoolean("sameVolume", true),
        hiFi = prefs.getBoolean("hiFi", false),
        tuning = prefs.getBoolean("tuning", false),
        tuningProfile = enumOr(prefs.getString("tuningProfile", null), EarbudProfile.ORATORY),
        tuningDevice = prefs.getString("tuningDevice", "").orEmpty(),
        tuningGains = prefs.getString("tuningGains", null)?.split(',')?.mapNotNull { it.toFloatOrNull() }.orEmpty(),
        skipLearning = prefs.getBoolean("skipLearning", true),
        skipStrength = prefs.getInt("skipStrength", 2).coerceIn(1, 3),
        mixGroups = prefs.getBoolean("mixGroups", true),
        mixFamiliar = prefs.getInt("mixFamiliar", 60).coerceIn(0, 100),
        mixChange = prefs.getInt("mixChange", 50).coerceIn(0, 100),
        trashAutoEmpty = prefs.getBoolean("trashAutoEmpty", true),
        downloadQuality = enumOr(prefs.getString("downloadQuality", null), Quality.ORIGINAL),
        downloadWifiOnly = prefs.getBoolean("downloadWifiOnly", true),
        autoDownloadFavourites = prefs.getBoolean("autoDownloadFavourites", false),
        autoDownloadPlaylists = prefs.getStringSet("autoDownloadPlaylists", null)?.toSet().orEmpty(),
        autoUpdate = prefs.getBoolean("autoUpdate", true),
        dolbyOriginal = prefs.getBoolean("dolbyOriginal", true),
        dolbyExtraDb = prefs.getInt("dolbyExtraDb", 0).coerceIn(0, app.navimuse.playback.Loudness.MAX_EXTRA_DB),
        themeId = prefs.getString("customTheme", null),
        iconPack = prefs.getString("iconPack", null),
        detailsStyle = enumOr(prefs.getString("detailsStyle", null), DetailsStyle.TIDAL),
        look = Look.fromJson(prefs.getString("look", null)),
        autoCache = prefs.getBoolean("autoCache", true),
        cacheWholeSong = prefs.getBoolean("cacheWholeSong", true),
        cacheAhead = prefs.getInt("cacheAhead", 5),
        cacheAheadMobile = prefs.getBoolean("cacheAheadMobile", false),
        cacheDailyMixes = prefs.getBoolean("cacheDailyMixes", true),
        cacheLimitMb = prefs.getInt("cacheLimitMb", 2048),
    )

    fun saveSettings(s: Settings) {
        prefs.edit()
            .putString("theme", s.theme.name)
            .putString("wifiQuality", s.wifiQuality.name)
            .putString("mobileQuality", s.mobileQuality.name)
            .putBoolean("scrobble", s.scrobble)
            .putInt("mixSize", s.mixSize)
            .putBoolean("autoRadio", s.autoRadio)
            .putInt("crossfadeSeconds", s.crossfadeSeconds)
            .putBoolean("crossfadeAlbums", s.crossfadeAlbums)
            .putInt("pauseFadeMs", s.pauseFadeMs)
            .putBoolean("sameVolume", s.sameVolume)
            .putBoolean("hiFi", s.hiFi)
            .putBoolean("tuning", s.tuning)
            .putString("tuningProfile", s.tuningProfile.name)
            .putString("tuningDevice", s.tuningDevice)
            .putString("tuningGains", s.tuningGains.joinToString(","))
            .putBoolean("skipLearning", s.skipLearning)
            .putInt("skipStrength", s.skipStrength)
            .putBoolean("mixGroups", s.mixGroups)
            .putInt("mixFamiliar", s.mixFamiliar)
            .putInt("mixChange", s.mixChange)
            .putBoolean("trashAutoEmpty", s.trashAutoEmpty)
            .putString("downloadQuality", s.downloadQuality.name)
            .putBoolean("downloadWifiOnly", s.downloadWifiOnly)
            .putBoolean("autoDownloadFavourites", s.autoDownloadFavourites)
            .putStringSet("autoDownloadPlaylists", HashSet(s.autoDownloadPlaylists))
            .putBoolean("autoUpdate", s.autoUpdate)
            .putBoolean("dolbyOriginal", s.dolbyOriginal)
            .putInt("dolbyExtraDb", s.dolbyExtraDb)
            .putString("customTheme", s.themeId)
            .putString("iconPack", s.iconPack)
            .putString("detailsStyle", s.detailsStyle.name)
            .putString("look", s.look.toJson())
            .putBoolean("autoCache", s.autoCache)
            .putBoolean("cacheWholeSong", s.cacheWholeSong)
            .putInt("cacheAhead", s.cacheAhead)
            .putBoolean("cacheAheadMobile", s.cacheAheadMobile)
            .putBoolean("cacheDailyMixes", s.cacheDailyMixes)
            .putInt("cacheLimitMb", s.cacheLimitMb)
            .apply()
    }

    private inline fun <reified E : Enum<E>> enumOr(name: String?, default: E): E =
        runCatching { enumValueOf<E>(name ?: "") }.getOrDefault(default)
}
