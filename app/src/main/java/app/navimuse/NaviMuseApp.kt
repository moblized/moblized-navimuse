package app.navimuse

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import app.navimuse.data.Settings
import app.navimuse.data.Store
import app.navimuse.net.AudioMuseClient
import app.navimuse.net.AudioMuseLogin
import app.navimuse.net.BlockedRequestException
import app.navimuse.net.ServerInfo
import app.navimuse.net.ServerLogin
import app.navimuse.net.SubsonicClient
import app.navimuse.downloads.Downloads
import app.navimuse.net.Song
import app.navimuse.playback.Convert
import app.navimuse.playback.Dolby
import app.navimuse.playback.Earbuds
import app.navimuse.playback.HiFi
import app.navimuse.playback.Tuning
import app.navimuse.playback.PlayerConnection
import app.navimuse.ui.symfonium.SymfoniumStyles
import app.navimuse.ui.theme.CustomThemes
import app.navimuse.update.UpdateWorker
import app.navimuse.update.Updater
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okio.Path.Companion.toOkioPath
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade

/** A request the safety guard refused, kept to show on the Safety screen. */
data class BlockedEvent(val atMillis: Long, val request: String, val reason: String)

/** App-wide pieces shared by the screens and the background player. */
class NaviMuseApp : Application(), SingletonImageLoader.Factory {
    lateinit var store: Store
        private set

    val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            // A screen of covers loads together, not five at a time (OkHttp's usual limit per
            // server), and the connections stay open for the next screen instead of being
            // set up again (slow over a VPN on mobile data).
            .dispatcher(Dispatcher().apply { maxRequestsPerHost = 16 })
            .connectionPool(ConnectionPool(16, 5, TimeUnit.MINUTES))
            .build()
    }

    /**
     * Album art: over the app's own connections to the server (already open and warm), kept on
     * the phone (up to 512 MB) so a cover seen once shows at once after that, offline too.
     */
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components { add(OkHttpNetworkFetcherFactory(callFactory = { http })) }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache").toOkioPath())
                    .maxSizeBytes(512L * 1024 * 1024)
                    .build()
            }
            .crossfade(true)
            .build()

    private val _settings = MutableStateFlow(Settings())
    val settings: StateFlow<Settings> = _settings.asStateFlow()

    private val _login = MutableStateFlow<ServerLogin?>(null)
    val login: StateFlow<ServerLogin?> = _login.asStateFlow()

    private val _audioMuse = MutableStateFlow<AudioMuseLogin?>(null)
    val audioMuseLogin: StateFlow<AudioMuseLogin?> = _audioMuse.asStateFlow()
    private val _tidal by lazy { MutableStateFlow(store.tidal()) }
    /** Your TIDAL developer app's Client ID and secret, for importing public TIDAL playlists. */
    val tidalLogin: StateFlow<app.navimuse.net.TidalLogin?> by lazy { _tidal.asStateFlow() }

    private val _share by lazy { MutableStateFlow(store.share()) }
    /** Your music folder on the NAS (SMB), for moving deleted songs to its Trash. */
    val shareLogin: StateFlow<app.navimuse.net.ShareLogin?> by lazy { _share.asStateFlow() }

    fun saveShare(login: app.navimuse.net.ShareLogin?) {
        store.saveShare(login)
        _share.value = store.share()
    }

    private val _tidarr by lazy { MutableStateFlow(store.tidarr()) }

    /** Your Tidarr, if set up (Settings → TIDAL). */
    val tidarrLogin: StateFlow<app.navimuse.net.TidarrLogin?> by lazy { _tidarr.asStateFlow() }

    fun saveTidarr(login: app.navimuse.net.TidarrLogin?) {
        store.saveTidarr(login)
        _tidarr.value = store.tidarr()
    }

    fun saveTidal(login: app.navimuse.net.TidalLogin?) {
        store.saveTidal(login)
        _tidal.value = store.tidal()
    }

    private val _serverInfo = MutableStateFlow<ServerInfo?>(null)
    val serverInfo: StateFlow<ServerInfo?> = _serverInfo.asStateFlow()

    private val _blocked = MutableStateFlow<List<BlockedEvent>>(emptyList())
    val blocked: StateFlow<List<BlockedEvent>> = _blocked.asStateFlow()

    @Volatile private var apiCache: SubsonicClient? = null
    @Volatile private var audioMuseCache: AudioMuseClient? = null

    val player: PlayerConnection by lazy { PlayerConnection(this) }

    override fun onCreate() {
        super.onCreate()
        store = Store(this)
        _settings.value = store.settings()
        _login.value = store.server()
        _audioMuse.value = store.audioMuse()
        Dolby.init(this)
        app.navimuse.playback.HiFi.init(this)
        Earbuds.init(this)
        // Earbud tuning comes and goes with the earbuds, Hi-Fi mode and its settings.
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).launch {
            combine(_settings, Earbuds.name, HiFi.dac) { s, name, _ -> Tuning.wanted(s, name, HiFi.active(s)) }
                .collect { Tuning.applied.value = it }
        }
        app.navimuse.mixes.SkipMemory.init(this)
        app.navimuse.mixes.HiddenInMixes.init(this)
        Convert.init(this)
        CustomThemes.init(this)
        SymfoniumStyles.init(this)
        app.navimuse.data.Blocklist.init(this)
        app.navimuse.data.GhostSongs.init(this)
        app.navimuse.data.DeletedPlaylists.init(this)
        // Songs deleted away from home: keep checking (on Wi-Fi) until they're in the Trash.
        app.navimuse.data.TrashQueue.init(this)
        app.navimuse.data.ImportFillIns.init(this)
        app.navimuse.data.FollowedPlaylists.init(this)
        app.navimuse.mixes.DailyMixes.init(this, store.server()?.let { "${it.username}@${it.baseUrl}" })
        // Songs marked because they wouldn't play (NaviMuse no longer looks for those): only the
        // ones you deleted stay hidden.
        app.navimuse.data.GhostSongs.forgetFound()
        app.navimuse.trash.TrashQueueWorker.sync(this)
        app.navimuse.trash.HomeWatch.start(this)
        // Loads the list of downloads, so songs saved on the phone play from it straight away.
        Downloads.manager(this)
        UpdateWorker.schedule(this, _settings.value.autoUpdate)
        // Each morning: the day's Daily Mixes, made and cached before you open the app.
        app.navimuse.mixes.DailyMixWorker.schedule(this)
        // Playlists that follow one on TIDAL get its new songs, with the app closed too.
        app.navimuse.follow.FollowWorker.schedule(this)
        Updater.restoreReady(this)
    }

    private fun recordBlocked(e: BlockedRequestException) {
        _blocked.update { (listOf(BlockedEvent(System.currentTimeMillis(), e.request, e.message.orEmpty())) + it).take(50) }
    }

    /** The Navidrome connection, or null when nobody is logged in. */
    fun api(): SubsonicClient? {
        val l = _login.value ?: return null
        apiCache?.let { if (it.login == l) return it }
        return SubsonicClient(l, http, ::recordBlocked).also { apiCache = it }
    }

    /** The optional direct AudioMuse-AI connection (mood search). */
    fun audioMuse(): AudioMuseClient? {
        val l = _audioMuse.value ?: return null
        audioMuseCache?.let { if (it.login == l) return it }
        return AudioMuseClient(l, http, ::recordBlocked).also { audioMuseCache = it }
    }

    fun clientFor(login: ServerLogin) = SubsonicClient(login, http, ::recordBlocked)
    fun audioMuseClientFor(login: AudioMuseLogin) = AudioMuseClient(login, http, ::recordBlocked)

    fun saveLogin(baseUrl: String, username: String, password: String) {
        store.saveServer(baseUrl, username, password)
        // Pages kept from another server (or sign-in) mustn't show.
        app.navimuse.ui.components.LoadCache.clear()
        // This account's own Daily Mixes (as they were, if it's been signed in today).
        app.navimuse.mixes.DailyMixes.use("$username@$baseUrl")
        _login.value = store.server()
        _accounts.value = store.accounts()
    }

    private val _accounts by lazy { MutableStateFlow(store.accounts()) }

    /** Every Navidrome account signed in to on this phone. */
    val accounts: StateFlow<List<app.navimuse.data.Store.Account>> by lazy { _accounts.asStateFlow() }

    /**
     * Uses another saved account: playback stops (plays count for whoever is signed in), and
     * what's shown and Daily Mixes are made again for it. Downloads stay: same music.
     */
    fun switchAccount(account: app.navimuse.data.Store.Account) {
        player.stopAndClear()
        Dolby.clear()
        saveLogin(account.baseUrl, account.username, account.password)
        _serverInfo.value = null
    }

    /** Keeps [account] on this phone, to switch to later, without switching to it now. */
    fun keepAccount(account: app.navimuse.data.Store.Account) {
        store.saveAccount(account)
        _accounts.value = store.accounts()
    }

    /** Signs out to add another account; the saved ones (and downloads) stay. */
    fun addAccount() {
        player.stopAndClear()
        store.clearServer()
        app.navimuse.ui.components.LoadCache.clear()
        app.navimuse.mixes.DailyMixes.use(null)
        _login.value = null
        _serverInfo.value = null
    }

    /**
     * Removes [account] from this phone. If it's the one in use, another saved one takes over;
     * with none left it's a full log out (downloads go too).
     */
    fun removeAccount(account: app.navimuse.data.Store.Account) {
        store.removeAccount(account.key)
        val rest = store.accounts().filterNot { it.key == account.key }
        val inUse = _login.value?.let { it.username == account.username && it.baseUrl == account.baseUrl } == true
        app.navimuse.mixes.DailyMixes.forget(account.key)
        when {
            !inUse -> _accounts.value = rest
            rest.isNotEmpty() -> switchAccount(rest.first())
            else -> logout()
        }
    }

    fun logout() {
        player.stopAndClear()
        // Downloads belong to this login; the phone's copies go with it. Nothing on the server changes.
        Downloads.removeAll(this)
        Dolby.clear()
        store.clearServer()
        app.navimuse.ui.components.LoadCache.clear()
        _login.value?.let {
            store.removeAccount("${it.username}@${it.baseUrl}")
            app.navimuse.mixes.DailyMixes.forget("${it.username}@${it.baseUrl}")
        }
        app.navimuse.mixes.DailyMixes.use(null)
        _login.value = null
        _serverInfo.value = null
        _accounts.value = store.accounts()
    }

    fun saveAudioMuse(login: AudioMuseLogin?) {
        store.saveAudioMuse(login)
        _audioMuse.value = store.audioMuse()
    }

    fun setServerInfo(info: ServerInfo?) {
        _serverInfo.value = info
    }

    fun updateSettings(change: (Settings) -> Settings) {
        val before = _settings.value
        val next = change(before)
        _settings.value = next
        store.saveSettings(next)
        Downloads.onSettingsChanged(this, next)
        if (next.cacheLimitMb != before.cacheLimitMb) app.navimuse.playback.AudioCache.setLimit(this, next.cacheLimitMb)
        if (next.autoUpdate != before.autoUpdate) UpdateWorker.schedule(this, next.autoUpdate)
    }

    /**
     * Downloads favourites and chosen playlists that aren't on the phone yet. Runs when the app
     * opens and when those lists change. Returns how many songs were queued.
     */
    suspend fun syncAutoDownloads(): Int {
        val s = _settings.value
        val api = api() ?: return 0
        if (!s.autoDownloadFavourites && s.autoDownloadPlaylists.isEmpty()) return 0
        val songs = withContext(Dispatchers.IO) {
            buildList<app.navimuse.net.Song> {
                if (s.autoDownloadFavourites) addAll(runCatching { api.starred().songs }.getOrDefault(emptyList()))
                s.autoDownloadPlaylists.forEach { id -> addAll(runCatching { api.playlist(id).songs }.getOrDefault(emptyList())) }
            }
        }
        return withContext(Dispatchers.Main) { Downloads.add(this@NaviMuseApp, api, songs, ::downloadBitrateFor) }
    }

    /**
     * Stream bitrate for this song: for Dolby Atmos and surround songs the original file, or a
     * stereo copy (MP3, which is never surround) when Dolby Atmos is off on this device; otherwise
     * the setting for the current network.
     */
    fun bitrateFor(song: Song): Int {
        Convert.preferred(song)?.let { return it }
        if (Dolby.labelFor(song) != null) return dolbyBitrate()
        // Hi-Fi mode: the original, even on mobile data.
        if (app.navimuse.playback.HiFi.active(_settings.value)) return 0
        val wanted = currentMaxBitRate()
        return cachedInstead(song.id, wanted) ?: wanted
    }

    /**
     * A whole copy already in the cache at another quality plays instead, from the phone: on
     * mobile data always (Daily Mixes cached on Wi-Fi then use no data), on Wi-Fi only when it's
     * as good as what would stream.
     */
    private fun cachedInstead(songId: String, wanted: Int): Int? {
        if (Downloads.isDownloaded(songId)) return null
        val cached = app.navimuse.playback.AudioCache.wholeCopyKbps(songId, wanted) ?: return null
        if (cached == wanted) return null
        val asGood = cached == 0 || (wanted != 0 && cached >= wanted)
        return if (asGood || !unmetered()) cached else null
    }

    private fun unmetered(): Boolean {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return false
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
    }

    fun downloadBitrateFor(song: Song): Int =
        Convert.preferred(song)
            ?: if (Dolby.labelFor(song) != null) dolbyBitrate() else _settings.value.downloadQuality.kbps

    private fun dolbyBitrate(): Int = if (_settings.value.dolbyOriginal) 0 else Convert.MP3

    /** Id of the player's audio output, for the phone's sound effects (Dolby Atmos, equalizer). */
    @Volatile var audioSessionId: Int = 0

    /** Stream bitrate for the network the phone is on right now (0 = original file). */
    fun currentMaxBitRate(): Int {
        val s = _settings.value
        val cm = getSystemService(ConnectivityManager::class.java) ?: return s.wifiQuality.kbps
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        val unmetered = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
        return if (unmetered) s.wifiQuality.kbps else s.mobileQuality.kbps
    }
}
