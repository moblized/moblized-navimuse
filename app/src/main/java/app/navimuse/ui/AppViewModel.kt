package app.navimuse.ui

import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.Semaphore
import app.navimuse.net.AlbumListType
import app.navimuse.net.Genre
import app.navimuse.mixes.SkipMemory
import app.navimuse.mixes.SongRadio
import app.navimuse.mixes.Tastes
import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.navimuse.BlockedEvent
import app.navimuse.NaviMuseApp
import app.navimuse.data.Accent
import app.navimuse.data.Blocklist
import app.navimuse.playback.AudioCache
import app.navimuse.net.Credit
import app.navimuse.data.Look
import app.navimuse.data.Mood
import app.navimuse.playback.StreamCheck
import app.navimuse.data.Duplicates
import app.navimuse.data.GhostSongs
import app.navimuse.data.DeviceSetup
import app.navimuse.data.FollowedPlaylists
import app.navimuse.data.ImportFillIns
import app.navimuse.follow.PlaylistFollower
import kotlinx.coroutines.sync.withLock
import app.navimuse.data.Store
import app.navimuse.mixes.DailyMixCache
import app.navimuse.net.CoverPrefetch
import app.navimuse.mixes.DailyMixes
import app.navimuse.mixes.HiddenInMixes
import app.navimuse.mixes.PlaylistMix
import app.navimuse.data.SongLists
import app.navimuse.data.SongMatch
import app.navimuse.data.TitleWords
import app.navimuse.data.WantedSong
import app.navimuse.net.MusicShare
import app.navimuse.net.NavidromeApi
import app.navimuse.net.NavidromeLibrary
import app.navimuse.net.NavidromeNative
import app.navimuse.net.NewAccount
import app.navimuse.net.ShareLogin
import app.navimuse.net.TidalClient
import app.navimuse.net.TidalPlaylistInfo
import app.navimuse.net.TrashItem
import app.navimuse.net.NoSuchShare
import app.navimuse.net.ShareGuess
import app.navimuse.data.TrashQueue
import app.navimuse.data.DeletedPlaylists
import app.navimuse.trash.TrashMover
import app.navimuse.trash.TrashQueueWorker
import app.navimuse.net.TidalLinks
import app.navimuse.net.TidalLogin
import app.navimuse.net.TidalAlbum
import app.navimuse.net.TidalSearch
import app.navimuse.net.TidarrClient
import app.navimuse.net.TidarrFailure
import app.navimuse.net.TidarrItem
import app.navimuse.net.TidarrLogin
import app.navimuse.net.TidarrStatus
import app.navimuse.net.TidalMatch
import app.navimuse.ui.components.LoadCache
import app.navimuse.data.Settings
import app.navimuse.downloads.Downloads
import app.navimuse.net.Album
import app.navimuse.net.Artist
import app.navimuse.net.AudioMuseLogin
import app.navimuse.net.Lyrics
import app.navimuse.net.Playlist
import app.navimuse.net.PlaylistNames
import app.navimuse.net.SafetyGuard
import app.navimuse.net.ServerInfo
import app.navimuse.net.ServerLogin
import app.navimuse.net.ServerUrl
import app.navimuse.net.Song
import app.navimuse.net.SonicMatch
import app.navimuse.net.SubsonicClient
import app.navimuse.playback.Dolby
import app.navimuse.playback.PlayerUiState
import app.navimuse.playback.Streaming
import app.navimuse.ui.symfonium.AppStyle
import app.navimuse.ui.symfonium.NowPlayingStyle
import app.navimuse.ui.symfonium.SymfoniumStyles
import app.navimuse.ui.theme.CustomTheme
import app.navimuse.ui.theme.CustomThemes
import app.navimuse.ui.theme.ThemeFormatException
import app.navimuse.update.Updater
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val MAX_THEME_BYTES = 1024 * 1024

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as NaviMuseApp

    val settings: StateFlow<Settings> = app.settings
    val login: StateFlow<ServerLogin?> = app.login
    val serverInfo: StateFlow<ServerInfo?> = app.serverInfo
    val audioMuseLogin: StateFlow<AudioMuseLogin?> = app.audioMuseLogin
    val blocked: StateFlow<List<BlockedEvent>> = app.blocked
    val player = app.player
    val playerState: StateFlow<PlayerUiState> = player.state

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    /** Bumped whenever playlists change, so lists showing them reload. */
    private val _playlistsVersion = MutableStateFlow(0)
    val playlistsVersion: StateFlow<Int> = _playlistsVersion.asStateFlow()

    /** Hearts changed in this session (song/album/artist id → starred), shown before lists reload. */
    private val _stars = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val stars: StateFlow<Map<String, Boolean>> = _stars.asStateFlow()

    /** Something is being prepared (a mix, a path…), for a small progress line. */
    private val _busy = MutableStateFlow<String?>(null)
    val busy: StateFlow<String?> = _busy.asStateFlow()

    fun api(): SubsonicClient = app.api() ?: throw IllegalStateException("You're not logged in.")
    fun coverUrl(coverArt: String?, size: Int = 600): String? = app.api()?.coverUrl(coverArt, size)
    fun hasAudioMuseDirect(): Boolean = app.audioMuseLogin.value != null

    fun say(message: String) {
        _messages.tryEmit(message)
    }

    /** A message with a button, such as Undo. */
    data class Note(val text: String, val action: String, val onAction: () -> Unit)

    private val _notes = MutableSharedFlow<Note>(extraBufferCapacity = 4)
    val notes: SharedFlow<Note> = _notes.asSharedFlow()

    private fun action(busyLabel: String? = null, block: suspend () -> Unit) {
        viewModelScope.launch {
            if (busyLabel != null) _busy.value = busyLabel
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say(friendly(e))
            } finally {
                if (busyLabel != null) _busy.value = null
            }
        }
    }

    fun onForeground() {
        if (login.value == null) return
        player.connect()
        if (serverInfo.value == null) refreshServerInfo()
        refreshDailyMixes()
        // Songs from imports still on their way through Tidarr.
        if (ImportFillIns.all.value.any { it.songId == null }) watchTidarr()
        checkFollowed()
        // Favourites to download: looked at every few minutes, not on every return to the app
        // (starring a song downloads it straight away anyway).
        val now = System.currentTimeMillis()
        if (now - lastDownloadSync > DOWNLOAD_SYNC_MS) {
            lastDownloadSync = now
            syncDownloads()
        }
        emptyOldTrash()
        moveWaitingSongs()
        if (settings.value.autoUpdate && !checkedForUpdate) {
            checkedForUpdate = true
            checkForUpdate(manual = false)
        }
    }

    private var checkedForUpdate = false
    private var lastDownloadSync = 0L

    // --- offline downloads -------------------------------------------------------------------

    val downloads: StateFlow<Map<String, Downloads.Item>> = Downloads.items

    private fun waitingForWifi(): Boolean = settings.value.downloadWifiOnly && !Streaming.unmetered(app)

    /** Saves songs on the phone for offline play. */
    fun download(songs: List<Song>) {
        val api = app.api() ?: return
        val n = Downloads.add(app, api, songs, app::downloadBitrateFor)
        val what = when (n) {
            0 -> "Already on this phone"
            1 -> "Downloading 1 song"
            else -> "Downloading $n songs"
        }
        say(if (n > 0 && waitingForWifi()) "$what when you're on Wi-Fi" else what)
    }

    /** Deletes the phone's copies. Nothing on the server changes. */
    fun removeDownloads(songs: List<Song>) {
        Downloads.remove(app, songs.map { it.id })
        say(if (songs.size == 1) "Removed from this phone" else "Removed ${songs.size} songs from this phone")
    }

    fun removeAllDownloads() {
        Downloads.removeAll(app)
        say("Removed all downloads from this phone")
    }

    /** Keeps a playlist downloaded, including songs added to it later. */
    fun setPlaylistAutoDownload(playlist: Playlist, songs: List<Song>, on: Boolean) {
        updateSettings {
            it.copy(autoDownloadPlaylists = if (on) it.autoDownloadPlaylists + playlist.id else it.autoDownloadPlaylists - playlist.id)
        }
        if (on) download(songs) else removeDownloads(songs)
    }

    fun setFavouritesAutoDownload(on: Boolean) {
        updateSettings { it.copy(autoDownloadFavourites = on) }
        if (on) syncDownloads(announce = true)
    }

    fun syncDownloads(announce: Boolean = false) {
        viewModelScope.launch {
            val n = runCatching { app.syncAutoDownloads() }.getOrDefault(0)
            if (announce) say(if (n == 0) "Your favourites are already on this phone" else "Downloading $n favourite songs")
        }
    }

    fun refreshDownloadProgress() = Downloads.refreshProgress(app)

    fun downloadBytes(): Long = Downloads.bytesUsed(app)

    // --- app updates -------------------------------------------------------------------------

    val updateStatus: StateFlow<Updater.Status> = Updater.status

    fun checkForUpdate(manual: Boolean) {
        viewModelScope.launch {
            try {
                val r = Updater.checkAndDownload(app)
                if (manual && r == null) say("You have the newest version.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (manual) say(friendly(e))
            }
        }
    }

    fun installUpdate() = Updater.install(app)

    fun refreshServerInfo() {
        viewModelScope.launch {
            runCatching { api().serverInfo() }.onSuccess { app.setServerInfo(it) }
        }
    }

    // --- account ---------------------------------------------------------------------------

    /** Checks the login with the server and saves it. Returns an error message, or null on success. */
    suspend fun logIn(address: String, username: String, password: String): String? {
        val base = ServerUrl.normalize(address) ?: return "That doesn't look like a server address."
        if (username.isBlank()) return "Enter your Navidrome username."
        if (password.isEmpty()) return "Enter your password."
        val client = app.clientFor(ServerLogin(base, username.trim(), password, "check"))
        return try {
            val info = client.serverInfo()
            // Just signed in on this phone (a new account, or a new phone): ask what it listens to.
            app.store.setTastesPending("${username.trim()}@$base", true)
            app.saveLogin(base, username.trim(), password)
            _tastesPending.value = true
            app.setServerInfo(info)
            player.connect()
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            friendly(e)
        }
    }

    fun logOut() {
        app.logout()
    }

    // --- another device ------------------------------------------------------------------------

    /**
     * This phone's setup as a code for another device, with only the [parts] picked (AudioMuse-AI,
     * TIDAL, Tidarr, the NAS Trash folder, the settings) and the server's address. With [account],
     * its Navidrome login too (else the other device signs in, or stays signed in, with its own).
     */
    fun setupCode(account: Store.Account?, parts: Set<DeviceSetup.Part>): String {
        val server = account?.let { DeviceSetup.Server(it.baseUrl, it.username, it.password) }
            ?: login.value?.let { DeviceSetup.Server(it.baseUrl, "", "") }
        return DeviceSetup.encode(
            DeviceSetup.Setup(
                server = server,
                audioMuse = app.audioMuseLogin.value,
                tidal = app.tidalLogin.value,
                tidarr = app.tidarrLogin.value,
                share = app.shareLogin.value,
                settings = DeviceSetup.settingsJson(settings.value),
            ).only(parts),
        )
    }

    /** Uses a setup code scanned in Settings, and says how it went. */
    fun useScannedSetup(text: String) {
        viewModelScope.launch {
            val r = useSetup(text)
            say(
                r.error ?: buildString {
                    append(if (r.copied.isEmpty()) "Nothing else to copy in that code" else "Copied " + r.copied.joinToString(", ") { it.short })
                    if (r.address != null) append(" (you stay signed in as you are)") else login.value?.let { append(". Signed in as ${it.username}") }
                },
            )
        }
    }

    /** What using a setup code did: [error], or [copied], with [address] to sign in at when it had no login. */
    data class SetupResult(val error: String? = null, val address: String? = null, val copied: Set<DeviceSetup.Part> = emptySet())

    /**
     * Sets this phone up from a code scanned off another device. The Navidrome login is tried
     * first: if it doesn't work, nothing changes.
     */
    suspend fun useSetup(text: String): SetupResult {
        val setup = DeviceSetup.decode(text)
            ?: return SetupResult("That isn't a NaviMuse setup code. On the other device: Settings → Set up another device.")
        val server = setup.server
        if (server != null && server.hasLogin) {
            val current = login.value
            val other = current != null && (current.username != server.username || current.baseUrl != server.url)
            // Plays count for whoever is signed in.
            if (other) app.player.stopAndClear()
            logIn(server.url, server.username, server.password)?.let { return SetupResult("Couldn't sign in with the login in that code: $it") }
        }
        setup.audioMuse?.let { app.saveAudioMuse(it) }
        setup.tidal?.let { app.saveTidal(it) }
        setup.tidarr?.let { app.saveTidarr(it) }
        setup.share?.let { app.saveShare(it) }
        setup.settings?.let { o -> app.updateSettings { DeviceSetup.applySettings(o, it) } }
        return SetupResult(address = server?.url?.takeIf { !server.hasLogin }, copied = setup.parts)
    }

    // --- accounts ----------------------------------------------------------------------------

    /** Every Navidrome account signed in to on this phone. */
    val accounts: StateFlow<List<Store.Account>> get() = app.accounts

    /** "user@server" for the account in use. */
    fun accountKey(): String = login.value?.let { "${it.username}@${it.baseUrl}" }.orEmpty()

    /** Uses another saved account (playback stops; what's shown is made again for it). */
    fun switchAccount(account: Store.Account) {
        app.switchAccount(account)
        synchronized(this) { starredCall = null }
        refreshServerInfo()
        player.connect()
        dailyMixFailedAt = 0L
        refreshDailyMixes(retry = true)
        say("Signed in as ${account.username}")
    }

    /** Opens the sign-in screen for another account; the saved ones stay. */
    fun addAccount() = app.addAccount()

    /** Removes [account] from this phone (another takes over; the last one is a log out). */
    fun removeAccount(account: Store.Account) {
        val wasInUse = account.username == login.value?.username && account.baseUrl == login.value?.baseUrl
        app.removeAccount(account)
        if (wasInUse && login.value != null) {
            synchronized(this) { starredCall = null }
            refreshServerInfo()
            player.connect()
            dailyMixFailedAt = 0L
            refreshDailyMixes(retry = true)
            say("Signed in as ${login.value?.username}")
        }
    }

    // --- what you listen to --------------------------------------------------------------------

    private val _tastesPending = MutableStateFlow(false)

    /**
     * Whether to ask the account in use which artists and genres it listens to: after signing in
     * on this phone (a new account, or a new phone), until it's answered or skipped.
     */
    val tastesPending: StateFlow<Boolean> = _tastesPending.asStateFlow()

    /** What the picker shows: every artist (favourites, then most played, then the biggest), and genres. */
    data class TasteChoices(
        val artists: List<Artist>,
        /** Your favourite artists: picked already. */
        val picked: Set<String>,
        /** Artists of your most played albums: shown near the top. */
        val played: Set<String>,
        val genres: List<Genre>,
        val pickedGenres: Set<String>,
    )

    suspend fun tasteChoices(): TasteChoices = coroutineScope {
        val api = api()
        val all = async { api.artists() }
        val starred = async { runCatching { starredShared().artists }.getOrDefault(emptyList()) }
        val frequent = async { runCatching { api.albumList(AlbumListType.FREQUENT, 60) }.getOrDefault(emptyList()) }
        val genres = async { runCatching { api.genres() }.getOrDefault(emptyList()) }
        val picked = starred.await().map { it.id }.toSet()
        val played = frequent.await().mapNotNull { it.artistId }.toSet()
        TasteChoices(
            artists = Tastes.order(all.await(), picked, frequent.await().mapNotNull { it.artistId }),
            picked = picked,
            played = played,
            genres = Tastes.topGenres(genres.await()),
            pickedGenres = app.store.tasteGenres(accountKey()).toSet(),
        )
    }

    /**
     * Saves what you picked: the artists become (or stop being) your favourites on Navidrome, so
     * every phone knows them; the genres are kept for this account. Then today's Daily Mixes are
     * made again from them.
     */
    suspend fun saveTastes(choices: TasteChoices, artists: Set<String>, genres: Set<String>) {
        val api = api()
        val changes = Tastes.changes(choices.picked, artists)
        val turns = Semaphore(6)
        val failed = coroutineScope {
            changes.map { (id, on) ->
                async {
                    turns.withPermit {
                        runCatching { if (on) api.star(id, SubsonicClient.StarKind.ARTIST) else api.unstar(id, SubsonicClient.StarKind.ARTIST) }
                            .isFailure
                    }
                }
            }.awaitAll()
        }.count { it }
        _stars.update { it + changes }
        synchronized(this) { starredCall = null }
        val key = accountKey()
        app.store.saveTasteGenres(key, choices.genres.map { it.name }.filter { it in genres })
        tastesDone()
        remakeDailyMixes()
        say(
            when {
                failed > 0 -> "$failed of your artists couldn't be saved. Try again in Settings → Playback → Artists and genres you like."
                artists.isEmpty() && genres.isEmpty() -> "Saved. Your Daily Mixes come from what you play."
                else -> "Saved. Making today's Daily Mixes from what you picked…"
            },
        )
    }

    /** Doesn't ask again on this phone (skipped, or answered). */
    fun tastesDone() {
        app.store.setTastesPending(accountKey(), false)
        _tastesPending.value = false
    }

    /** Makes today's Daily Mixes again, now (after picking what you listen to). */
    private fun remakeDailyMixes() {
        val api = app.api() ?: return
        val forAccount = DailyMixes.account
        viewModelScope.launch {
            runCatching {
                DailyMixes.refresh(api, mixOptions(forAccount), force = true)
            }.getOrNull()?.let { DailyMixCache.start(app, it) }
        }
    }

    // --- admins: creating accounts, and the settings only they see ---------------------------

    private val _isAdmin = MutableStateFlow<Boolean?>(null)

    /**
     * Whether the account in use is a Navidrome admin (null: not known yet). Kept per account,
     * so it's known straight away, offline too, and asked again each time the app starts.
     */
    val isAdmin: StateFlow<Boolean?> = _isAdmin.asStateFlow()

    private val _adminUnlocked = MutableStateFlow(false)

    /** An admin showed the hidden settings on a non-admin's phone with their password (for a while). */
    val adminUnlocked: StateFlow<Boolean> = _adminUnlocked.asStateFlow()

    private val _serverSettingsShown = MutableStateFlow(true)

    /**
     * Whether Settings shows what changes the server side: Navidrome accounts, AudioMuse-AI,
     * TIDAL, Tidarr, the music folder, Trash and Duplicates, and setting up other devices.
     * Hidden only when the account in use is known not to be an admin, until an admin unlocks it.
     */
    val serverSettingsShown: StateFlow<Boolean> = _serverSettingsShown.asStateFlow()

    @Volatile private var adminCheckedFor: String? = null
    private var relock: Job? = null

    private fun showServerSettings() {
        _serverSettingsShown.value = _isAdmin.value != false || _adminUnlocked.value
    }

    init {
        // Asked as soon as an account is in use (signing in needs the server, so it's answered then).
        viewModelScope.launch {
            var last: String? = null
            login.collect {
                val key = accountKey()
                if (key != last) {
                    last = key
                    lockAdmin()
                    checkAdmin()
                    _tastesPending.value = key.isNotEmpty() && app.store.tastesPending(key)
                }
            }
        }
    }

    /** Asks Navidrome whether the account in use is an admin (once per account while the app runs). */
    fun checkAdmin(force: Boolean = false) {
        val l = login.value ?: run {
            _isAdmin.value = null
            showServerSettings()
            return
        }
        val key = accountKey()
        if (!force && adminCheckedFor == key) return
        adminCheckedFor = key
        _isAdmin.value = app.store.knownAdmin(key)
        showServerSettings()
        viewModelScope.launch {
            val answer = runCatching { NavidromeNative(app.http, l).admin() }
            if (accountKey() != key) return@launch
            answer.onSuccess { admin ->
                app.store.saveKnownAdmin(key, admin)
                _isAdmin.value = admin
                showServerSettings()
            }.onFailure { adminCheckedFor = null } // asked again next time
        }
    }

    /**
     * Shows the hidden settings on a non-admin's phone for [UNLOCK_MINUTES], once Navidrome says
     * [username] and [password] are an admin's. Returns an error, or null.
     */
    suspend fun unlockAsAdmin(username: String, password: String): String? {
        val l = login.value ?: return "Sign in first."
        if (username.isBlank() || password.isEmpty()) return "Enter an admin's username and password."
        val admin = try {
            NavidromeNative(app.http, l.copy(username = username.trim(), password = password)).admin()
        } catch (e: CancellationException) {
            throw e
        } catch (e: java.io.IOException) {
            if (e.message.orEmpty().contains("didn't accept")) return "Navidrome didn't accept that username and password."
            return friendly(e)
        } catch (e: Exception) {
            return friendly(e)
        }
        if (!admin) return "${username.trim()} isn't an admin."
        _adminUnlocked.value = true
        showServerSettings()
        relock?.cancel()
        relock = viewModelScope.launch {
            delay(UNLOCK_MINUTES * 60_000L)
            lockAdmin()
        }
        return null
    }

    /** Hides the admin settings again on a non-admin's phone. */
    fun lockAdmin() {
        relock?.cancel()
        relock = null
        _adminUnlocked.value = false
        showServerSettings()
    }

    /** Your Navidrome's music libraries (empty when it can't say). */
    suspend fun navidromeLibraries(): List<NavidromeLibrary> {
        val l = login.value ?: return emptyList()
        return runCatching { NavidromeNative(app.http, l).libraries() }.getOrDefault(emptyList())
    }

    /** The usernames of every account on your Navidrome (null when it can't say). */
    suspend fun navidromeUserNames(): List<String>? {
        val l = login.value ?: return null
        return try {
            NavidromeNative(app.http, l).userNames()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    /** What creating an account did: [error], or made; [made] can also be true with an error about its libraries. */
    data class CreateResult(val made: Boolean, val error: String? = null)

    /**
     * Creates [account] on your Navidrome, as the admin, with [libraryIds] (every library when
     * empty). With [keepHere] it's also saved on this phone, to switch to in Settings.
     */
    suspend fun createAccount(account: NewAccount, libraryIds: List<Int>, keepHere: Boolean): CreateResult {
        val l = login.value ?: return CreateResult(false, "Sign in first.")
        NavidromeApi.check(account)?.let { return CreateResult(false, it) }
        // The one place an account create is let through, right after you tap Create.
        SafetyGuard.permitAccountCreate()
        val outcome = runCatching { NavidromeNative(app.http, l).createAccount(account, libraryIds) }
        SafetyGuard.withdrawAccountCreate()
        val error = outcome.exceptionOrNull()
        val made = error == null || error is NavidromeNative.PartlyMadeException
        if (made && keepHere) app.keepAccount(Store.Account(l.baseUrl, account.userName.trim(), account.password))
        return CreateResult(made, error?.let { friendly(it) })
    }

    /** A setup code that signs another phone in as the account you just made, with the [parts] you picked. */
    fun newAccountCode(userName: String, password: String, parts: Set<DeviceSetup.Part>): String =
        setupCode(login.value?.let { Store.Account(it.baseUrl, userName.trim(), password) }, parts)

    /** Tests and saves the optional AudioMuse-AI connection. Returns an error message, or null. */
    suspend fun saveAudioMuse(address: String, token: String, serverName: String): String? {
        val base = ServerUrl.normalize(address) ?: return "That doesn't look like an address."
        val l = AudioMuseLogin(base, token.trim(), serverName.trim())
        return try {
            app.audioMuseClientFor(l).test()
            app.saveAudioMuse(l)
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            friendly(e)
        }
    }

    fun removeAudioMuse() = app.saveAudioMuse(null)

    fun updateSettings(change: (Settings) -> Settings) = app.updateSettings(change)

    // --- playing ---------------------------------------------------------------------------

    /** Where the queue came from, for "Playing from" on the playing screen. */
    data class PlaySource(val name: String, val route: Route? = null)

    private val _source = MutableStateFlow<PlaySource?>(null)
    val source: StateFlow<PlaySource?> = _source.asStateFlow()

    fun play(songs: List<Song>, index: Int = 0, shuffle: Boolean = false, from: PlaySource? = null, context: String? = null) {
        if (app.api() == null) return
        // Songs you deleted (see GhostSongs) are left out; the one tapped can't be one.
        val picked = songs.getOrNull(index)
        if (picked != null && GhostSongs.isGhost(picked)) {
            say("\"${picked.title}\" was deleted, so it won't play.")
            return
        }
        val playable = GhostSongs.playable(songs)
        if (playable.isEmpty()) return
        _source.value = from
        player.play(playable, picked?.let { p -> playable.indexOfFirst { it.id == p.id } }?.coerceAtLeast(0) ?: 0, shuffle, context)
    }

    fun playNext(songs: List<Song>) {
        @Suppress("NAME_SHADOWING")
        val songs = GhostSongs.playable(songs)
        if (songs.isEmpty()) return
        player.playNext(songs)
        say(if (songs.size == 1) "Plays next: ${songs[0].title}" else "${songs.size} songs play next")
    }

    fun addToQueue(songs: List<Song>) {
        @Suppress("NAME_SHADOWING")
        val songs = GhostSongs.playable(songs)
        if (songs.isEmpty()) return
        player.addToQueue(songs)
        say(if (songs.size == 1) "Added to queue: ${songs[0].title}" else "Added ${songs.size} songs to the queue")
    }

    private fun mixSize() = settings.value.mixSize

    /** How much less likely a skipped song is in its Daily Mix again, or null when skips aren't learnt from. */
    private fun skipFactor(): Double? = settings.value.let { if (it.skipLearning) SkipMemory.factor(it.skipStrength) else null }

    /** How the account's Daily Mixes are made (Settings → Daily Mixes). */
    private fun mixOptions(forAccount: String = DailyMixes.account) =
        DailyMixes.Options.of(settings.value, app.store.tasteGenres(forAccount))

    /** Makes today's Daily Mixes again now, with the settings as they are (Settings → Daily Mixes). */
    fun remakeDailyMixesNow() {
        val api = app.api() ?: return
        val forAccount = DailyMixes.account
        action("Making today's Daily Mixes again…") {
            DailyMixes.refresh(api, mixOptions(forAccount), force = true)?.let { DailyMixCache.start(app, it) }
            say("Today's Daily Mixes are made again.")
        }
    }

    /**
     * Hides [song] from the Daily Mix or playlist mix known as [mix] (Spotify's "Hide song"): that mix never picks
     * it again, and it leaves today's. Playing from that mix now, the next song plays. [undone]
     * runs if you tap Undo (the mix page puts the song back in its list).
     */
    fun hideInMix(song: Song, mix: String, undone: () -> Unit = {}) {
        val account = DailyMixes.account.ifEmpty { return }
        HiddenInMixes.hide(account, mix, song.id)
        val at = DailyMixes.drop(mix, song.id)
        val now = playerState.value.current
        if (now?.song?.id == song.id && now.mix == mix) player.next()
        _notes.tryEmit(
            Note("\"${song.title}\" won't play in this mix again", "Undo") {
                HiddenInMixes.unhide(account, mix, song.id)
                if (at != null) DailyMixes.restore(mix, song, at)
                undone()
            },
        )
    }

    /** How many songs the account hid from its Daily Mixes. */
    fun hiddenInMixesCount(): Int = HiddenInMixes.count(accountKey())

    /** Brings back every song the account hid from its Daily Mixes. */
    fun bringBackHiddenSongs() {
        HiddenInMixes.forget(accountKey())
        say("Hidden songs can play in your mixes again, from the next ones made.")
    }

    /** Forgets the Daily Mix skips of the account in use. */
    fun forgetMixSkips() {
        SkipMemory.forget(accountKey())
        say("Forgot your mix skips. The next mixes made start fresh.")
    }

    /** How many songs have skips in the account's mixes. */
    fun mixSkipCount(): Int = SkipMemory.skippedSongs(accountKey())

    /** Song radios, playlist mixes and surprises made this session, so going back to one shows the same songs. */
    private val mixes = HashMap<String, Mix>()

    /**
     * The mix for [seed]: the song it starts from, then songs that sound like it. Made once and
     * kept (ask for [fresh] to make a new one): a Daily Mix for the day, on the phone (it opens
     * offline too), others for this session. Nothing plays; the mix page has a Play button.
     */
    suspend fun mix(seed: MixSeed, fresh: Boolean = false): Mix {
        if (seed is MixSeed.FromAlbum) {
            val home = DailyMixes.day.value?.home.orEmpty()
            val number = home.indexOfFirst { it.album.id == seed.album.id }.takeIf { it >= 0 }
            val kept = if (fresh) null else DailyMixes.find(seed.album.id)
            val saved = kept ?: run {
                // One of Home's: its artists again, all new songs. From an album's page: from that album.
                val made = number?.let { DailyMixes.remake(api(), home[it], mixOptions()) }
                    ?: DailyMixes.make(api(), seed.album, mixSize(), skipFactor())
                DailyMixes.keep(made)
                made
            }
            val info = DailyInfo(number?.plus(1), saved.mixKey, DailyMixes.artistLine(saved), saved.label)
            return Mix(seed, saved.songs.first(), saved.songs, daily = info)
        }
        if (seed is MixSeed.FromPlaylist) return playlistMix(seed, fresh)
        if (!fresh) synchronized(mixes) { mixes[seed.key] }?.let { return it }
        val first = when (seed) {
            is MixSeed.FromSong -> seed.song
            is MixSeed.Surprise -> Blocklist.allowed(api().randomSongs(5)).firstOrNull()
                ?: throw IllegalStateException("Your library has no songs to start a mix from.")
            is MixSeed.FromAlbum, is MixSeed.FromPlaylist -> error("handled above")
        }
        val picks = SongRadio.picks(api(), first, mixSize())
        val mix = Mix(seed, first, listOf(first) + picks.songs, picks.note)
        synchronized(mixes) { mixes[seed.key] = mix }
        return mix
    }

    /**
     * The mix of [seed]'s playlist: songs that fit all of it and aren't in it. Kept for this
     * session; a [fresh] one leaves most of the last one's songs out.
     */
    private suspend fun playlistMix(seed: MixSeed.FromPlaylist, fresh: Boolean): Mix {
        val hidden = HiddenInMixes.hiddenIn(accountKey(), SkipMemory.playlistKey(seed.playlist.id))
        val last = synchronized(mixes) { mixes[seed.key] }
        if (!fresh && last != null) {
            // Songs hidden since then stay out.
            val left = last.songs.filterNot { it.id in hidden }
            if (left.isNotEmpty()) return if (left.size == last.songs.size) last else last.copy(first = left.first(), songs = left)
        }
        val songs = api().playlist(seed.playlist.id).songs
        if (songs.isEmpty()) throw IllegalStateException("This playlist is empty, so there's nothing to make a mix from.")
        val before = last?.songs.orEmpty().map { it.id }.toSet()
        val made = PlaylistMix.make(api(), songs, mixSize(), playlistKeep(seed.playlist.id), before)
        // Nothing came back: just one of its songs, so the page says so.
        val mix = Mix(seed, made.songs.firstOrNull() ?: songs.first(), made.songs.ifEmpty { songs.take(1) }, made.note)
        if (made.songs.isNotEmpty()) synchronized(mixes) { mixes[seed.key] = mix }
        return mix
    }

    /** How likely a song stays in a playlist's mix: never if you hid it there, less the more you skipped it. */
    private fun playlistKeep(playlistId: String): (String) -> Double {
        val account = accountKey()
        val key = SkipMemory.playlistKey(playlistId)
        val hidden = HiddenInMixes.hiddenIn(account, key)
        val factor = skipFactor()
        return { id ->
            when {
                id in hidden -> 0.0
                factor == null -> 1.0
                else -> SkipMemory.keepChance(SkipMemory.count(account, key, id), factor)
            }
        }
    }

    /** Songs to suggest for each playlist, by account and playlist, best first (more than it shows at once). */
    private val suggested = HashMap<String, List<Song>>()

    /** Every song suggested for each playlist this session, so asking for others brings new ones. */
    private val suggestedBefore = HashMap<String, Set<String>>()

    /** You can add to [p]: it's yours, and AudioMuse-AI won't replace it. */
    fun canAddTo(p: Playlist): Boolean = p.ownedBy(login.value?.username) && !p.isAudioMuseManaged

    /**
     * A few songs that fit [playlist] (whose songs are [songs]) to add to it. The same ones until
     * you add them or ask for [others].
     */
    suspend fun suggestedSongs(playlist: Playlist, songs: List<Song>, others: Boolean = false): List<Song> {
        val key = "${accountKey()}|${playlist.id}"
        val inIt = songs.map { it.id }.toSet()
        val (had, before) = synchronized(suggested) { suggested[key].orEmpty() to suggestedBefore[key].orEmpty() }
        val waiting = Blocklist.allowed(had).filter { it.id !in inIt }.drop(if (others) SUGGESTED else 0)
        val next = waiting.ifEmpty {
            PlaylistMix.make(api(), songs, SUGGESTED * 4, playlistKeep(playlist.id), before).songs
        }
        synchronized(suggested) {
            suggested[key] = next
            suggestedBefore[key] = before + next.map { it.id }
        }
        return next.take(SUGGESTED)
    }

    /** Plays a mix from its page. */
    fun playMix(mix: Mix, index: Int = 0, shuffle: Boolean = false) =
        play(
            mix.songs,
            index,
            shuffle,
            from = PlaySource(mix.name, Route.MixPage(mix.seed)),
            // A Daily or playlist mix's songs carry which mix they're in, so skipping or hiding one is remembered for it.
            context = mix.context,
        )

    /**
     * Song radio, playing at once: [song], then songs that sound like it. When [song] is the one
     * playing, it keeps playing and the radio follows. "Go to song radio" shows the same songs.
     */
    fun songRadio(song: Song) = action("Starting song radio…") {
        val mix = mix(MixSeed.FromSong(song))
        if (!mix.found) {
            say("No songs came back for \"${song.title}\"'s radio.")
            return@action
        }
        if (playerState.value.current?.song?.id == song.id) {
            _source.value = PlaySource(mix.name, Route.MixPage(mix.seed))
            player.keepPlayingThen(GhostSongs.playable(mix.songs.drop(1)))
            say(
                if (mix.note == null) {
                    "Song radio: songs like \"${song.title}\" play next"
                } else {
                    "Song radio: AudioMuse-AI hasn't analysed \"${song.title}\" yet, so songs by ${song.artist} and others like it play next"
                },
            )
        } else {
            playMix(mix)
            mix.note?.let { say(it) }
        }
    }

    /**
     * Fetches the covers of a list's songs in the background (rows show 300 px covers), so they're
     * there when you scroll down, and the next time.
     */
    fun prefetchCovers(songs: List<Song>) {
        val api = app.api() ?: return
        val urls = songs.asSequence().mapNotNull { api.coverUrl(it.coverArt, 300) }.distinct().take(PREFETCH_COVERS).toList()
        if (urls.isEmpty()) return
        viewModelScope.launch { CoverPrefetch.fetch(app, urls) }
    }

    // --- Daily Mixes -----------------------------------------------------------------------

    /** The latest Daily Mixes made (today's, or older ones until today's are made). */
    val dailyMixes: StateFlow<DailyMixes.Day?> = DailyMixes.day

    private val _dailyMixError = MutableStateFlow<String?>(null)

    /** Why today's Daily Mixes couldn't be made, when there are none to show. */
    val dailyMixError: StateFlow<String?> = _dailyMixError.asStateFlow()

    private var makingDailyMixes = false

    /** When making today's mixes last failed; it isn't tried again for a while (unless you tap Retry). */
    private var dailyMixFailedAt = 0L

    /**
     * Makes today's Daily Mixes if they aren't made yet, then caches them (if that's on). When
     * there are mixes to show already, it waits a few seconds so the screen you opened loads first.
     */
    fun refreshDailyMixes(retry: Boolean = false) {
        val api = app.api() ?: return
        if (makingDailyMixes) return
        if (DailyMixes.madeToday()) {
            DailyMixes.day.value?.let { DailyMixCache.start(app, it) }
            return
        }
        if (!retry && System.currentTimeMillis() - dailyMixFailedAt < DAILY_MIX_RETRY_MS) return
        makingDailyMixes = true
        _dailyMixError.value = null
        val forAccount = DailyMixes.account
        viewModelScope.launch {
            try {
                if (!retry && DailyMixes.day.value != null) delay(DAILY_MIX_WAIT_MS)
                DailyMixes.refresh(api, mixOptions(forAccount))?.let { DailyMixCache.start(app, it) }
                dailyMixFailedAt = 0L
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                dailyMixFailedAt = System.currentTimeMillis()
                // Yesterday's mixes stay on Home; only say so when there's nothing to show.
                if (DailyMixes.day.value?.home.isNullOrEmpty()) _dailyMixError.value = friendly(e)
            } finally {
                makingDailyMixes = false
            }
            // Another account was switched to meanwhile: its mixes now.
            if (DailyMixes.account != forAccount && login.value != null) refreshDailyMixes(retry = true)
        }
    }

    fun artistRadio(artist: Artist) = action("Starting artist radio…") {
        val songs = Blocklist.allowed(api().similarSongsByArtist(artist.id, mixSize()))
        if (songs.isEmpty()) say("No songs came back for ${artist.name}'s radio.") else play(songs, from = PlaySource("${artist.name} radio", Route.ArtistPage(artist.id)))
    }

    fun shuffleAll() = action("Shuffling your library…") {
        play(Blocklist.allowed(api().randomSongs(100)), from = PlaySource("Your library"))
    }

    suspend fun sonicSimilar(song: Song): List<SonicMatch> = api().sonicSimilar(song.id, 40)

    suspend fun sonicPath(start: Song, end: Song, length: Int): List<Song> =
        api().sonicPath(start.id, end.id, length).map { it.song }

    /** AudioMuse-AI mood search, with full song details from Navidrome. */
    suspend fun moodSearch(query: String): List<Song> {
        val am = app.audioMuse() ?: throw IllegalStateException("Connect AudioMuse-AI in Settings first.")
        val hits = am.moodSearch(query, 40)
        return api().songs(hits.map { it.itemId })
    }

    /** Songs for a mood in Discover, and where they came from. */
    data class MoodMix(val songs: List<Song>, val note: String)

    /**
     * A fresh mix for [mood]: by how songs sound when AudioMuse-AI is connected directly,
     * otherwise random songs from the library's genres that fit the mood.
     */
    suspend fun moodMix(mood: Mood): MoodMix {
        val am = app.audioMuse()
        if (am != null) {
            try {
                // Ask for more than needed and pick from them, so "New mix" isn't the same list again.
                val hits = am.moodSearch(mood.query, 120).shuffled().take(60)
                val songs = Blocklist.allowed(api().songs(hits.map { it.itemId }))
                if (songs.isNotEmpty()) return MoodMix(songs, "Picked by how they sound, with AudioMuse-AI")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Fall back to genres below.
            }
        }
        val fitting = Mood.matchGenres(mood, api().genres().filter { it.songCount > 0 }.map { it.name })
        if (fitting.isEmpty()) {
            return MoodMix(
                emptyList(),
                "None of your genres fit this mood. Connect AudioMuse-AI in Settings to pick songs by how they sound.",
            )
        }
        // A few of the best-fitting genres, mixed up a little so each mix differs.
        val chosen = (fitting.take(4) + fitting.drop(4).shuffled().take(2)).shuffled().take(5)
        val songs = coroutineScope {
            chosen.map { g -> async { runCatching { api().randomSongs(20, genre = g) }.getOrDefault(emptyList()) } }.awaitAll()
        }.flatten().distinctBy { it.id }.shuffled()
        return MoodMix(Blocklist.allowed(songs).take(60), "From your genres: " + chosen.joinToString(", "))
    }

    /** Songs for a playlist made from its title, and in plain words where they came from. */
    data class TitleMix(val songs: List<Song>, val note: String)

    /**
     * Fills a new playlist from its title alone, like Tidal does: "Gym", "Rainy Sunday", "Late
     * night drive", "Skillet and friends". Artists the title names bring their radio. The rest
     * comes from AudioMuse-AI's mood search, given the title as it is, when it's connected;
     * otherwise from the genres the title names or the moods its words point to.
     */
    suspend fun titleMix(title: String, size: Int = 50): TitleMix = coroutineScope {
        val t = title.trim()
        // Artists named in the title: look each word up, then keep the names the title really says.
        val lookups = TitleWords.words(t).trim().split(" ").filter { it.length >= 3 }.distinct().take(5)
        val found = lookups.map { w ->
            async { runCatching { api().search(w, songs = 0, albums = 0, artists = 6).artists }.getOrDefault(emptyList()) }
        }.awaitAll().flatten().distinctBy { it.id }
        val artists = TitleWords.artistsIn(t, found.map { it.name }).mapNotNull { n -> found.firstOrNull { it.name == n } }.take(3)
        val fromArtists = artists.map { a ->
            async { runCatching { api().similarSongsByArtist(a.id, 25) }.getOrDefault(emptyList()) }
        }

        // The sound of it: AudioMuse-AI's mood search reads the title as it is.
        var how: String? = null
        var bySound = emptyList<Song>()
        app.audioMuse()?.let { am ->
            try {
                val hits = am.moodSearch(t, 120).shuffled().take(size)
                bySound = api().songs(hits.map { it.itemId })
                if (bySound.isNotEmpty()) how = "picked by how they sound, with AudioMuse-AI"
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Read the words instead, below.
            }
        }
        // Without it: genres the title names, then genres that fit the moods its words point to.
        var byGenre = emptyList<Song>()
        if (bySound.isEmpty()) {
            val genres = runCatching { api().genres().filter { it.songCount > 0 }.map { it.name } }.getOrDefault(emptyList())
            val named = TitleWords.genresIn(t, genres)
            val moods = TitleWords.moodsIn(t)
            val fitting = (named + moods.flatMap { Mood.matchGenres(it, genres).take(4) }).distinct().take(6)
            if (fitting.isNotEmpty()) {
                byGenre = fitting.map { g -> async { runCatching { api().randomSongs(20, genre = g) }.getOrDefault(emptyList()) } }
                    .awaitAll().flatten()
                how = when {
                    moods.isNotEmpty() && named.isEmpty() -> "for ${moods.take(2).joinToString(" and ") { it.label.lowercase() }}, from your genres: ${fitting.joinToString(", ")}"
                    else -> "from your genres: ${fitting.joinToString(", ")}"
                }
            }
        }
        val radio = fromArtists.awaitAll().flatten()
        // The artists' songs and the rest, mixed together.
        val songs = Blocklist.allowed((radio + bySound + byGenre).distinctBy { it.id }.shuffled()).take(size)
        val parts = listOfNotNull(
            artists.takeIf { it.isNotEmpty() }?.let { "built around " + it.joinToString(" and ") { a -> a.name } },
            how,
        )
        val note = when {
            songs.isEmpty() && app.audioMuse() == null ->
                "Nothing in your library matched \"$t\". Try a mood (chill, gym, late night), a genre or an artist, " +
                    "or connect AudioMuse-AI in Settings so any words work."
            songs.isEmpty() -> "Nothing in your library matched \"$t\". Try other words: a mood, a genre or an artist."
            else -> "${songs.size} songs " + parts.joinToString(", ") + "."
        }
        TitleMix(songs, note)
    }

    // --- checking a song plays --------------------------------------------------------------

    /** What the server sends for song [id]'s original file: one byte of audio is enough to know it's there. */
    private suspend fun probe(id: String): StreamCheck = StreamCheck.run(app.http, api().streamUrl(id, 0), range = 1)

    /** A check that means the song's file isn't there (or can't be read), so it won't play. */
    private fun StreamCheck.wontPlay(): Boolean = this == StreamCheck.Empty || (this is StreamCheck.Refused && songOnly)

    // --- duplicates, and moving songs to the Trash on the NAS -------------------------------

    val shareLogin: StateFlow<ShareLogin?> get() = app.shareLogin

    fun saveShare(login: ShareLogin?) {
        app.saveShare(login)
        say(if (login == null) "Music folder removed" else "Music folder saved")
    }

    /** What Test found: the music folder that works (maybe tidied from what you typed), and where. */
    data class ShareTest(val login: ShareLogin, val message: String)

    /**
     * Tries [entered]: finds one of your songs' files on the share, and says where. What you typed
     * is read kindly (the NAS address in Share, the whole path in Folder): the share and folder
     * splits it could mean are tried in turn, and the one that works is saved.
     */
    suspend fun testShare(entered: ShareLogin): ShareTest {
        val guesses = ShareGuess.guesses(entered)
        if (guesses.isEmpty()) throw IllegalStateException("Fill in the NAS address and Share (the share's name on your NAS, like \"media\").")
        val host = guesses[0].server
        if (!TrashMover.reachable(host)) throw IllegalStateException("Can't reach $host from here. Test this on your home Wi-Fi.")
        // A few songs that play, to look for: not a ghost song, whose file is gone (that would
        // look like the wrong folder).
        val native = NavidromeNative(app.http, app.login.value ?: throw IllegalStateException("Not signed in."))
        val files = ArrayList<NavidromeNative.SongFile>()
        for (s in api().allSongs(0, 50).filterNot { GhostSongs.isGhost(it.id) }) {
            if (files.size >= TEST_SONGS) break
            runCatching { native.lookup(s.id) }.getOrNull()?.takeIf { !it.missing }?.let { files += it }
        }
        val file = files.firstOrNull() ?: throw IllegalStateException("Couldn't find a song in your library to look for.")
        val missing = ArrayList<String>()
        var opened: ShareLogin? = null
        for (g in guesses) {
            val found = try {
                withContext(Dispatchers.IO) { MusicShare(g).use { ms -> files.firstNotNullOfOrNull { ms.locate(it.path) } } }
            } catch (e: NoSuchShare) {
                missing += e.share
                continue
            }
            if (found != null) {
                app.saveShare(g)
                val tidied = g.share != entered.share.trim() || g.folder != entered.folder.trim().trim('/', '\\') || g.server != entered.server.trim()
                val where = if (g.folder.isEmpty()) "Share \"${g.share}\" (the whole share)" else "Share \"${g.share}\", Folder \"${g.folder}\""
                return ShareTest(g, "Works: found $found." + if (tidied) " Set to $where and saved." else " Saved.")
            }
            if (opened == null) opened = g
        }
        opened?.let {
            throw IllegalStateException(
                "Opened the share \"${it.share}\", but \"${file.path}\" isn't in it. Set Folder to the one that holds the music Navidrome reads.",
            )
        }
        throw IllegalStateException(
            "There's no share called " + missing.distinct().joinToString(" or ") { "\"$it\"" } + " on $host. " +
                "Share is the share's name as your NAS lists it (TrueNAS: Shares → Windows (SMB) Shares), not the NAS address.",
        )
    }

    private val dupPrefs by lazy { app.getSharedPreferences("navimuse_duplicates", android.content.Context.MODE_PRIVATE) }
    private fun dismissedDuplicates(): Set<String> = dupPrefs.getStringSet("dismissed", emptySet()).orEmpty()

    /** A look through the library for duplicates, and what it found. */
    data class DuplicateScan(val songs: Int, val groups: List<Duplicates.Group>, val done: Boolean, val error: String? = null)

    private val _duplicates = MutableStateFlow<DuplicateScan?>(null)
    val duplicates: StateFlow<DuplicateScan?> = _duplicates.asStateFlow()
    private var duplicateJob: Job? = null

    /** Reads every song in the library and groups the same song found more than once. */
    fun lookForDuplicates() {
        if (duplicateJob?.isActive == true) return
        duplicateJob = viewModelScope.launch {
            val all = ArrayList<Song>()
            _duplicates.value = DuplicateScan(0, emptyList(), done = false)
            try {
                var offset = 0
                while (true) {
                    val page = api().allSongs(offset, 500)
                    all += page
                    _duplicates.value = DuplicateScan(all.size, emptyList(), done = false)
                    if (page.size < 500) break
                    offset += page.size
                }
                // Songs you deleted (still listed until Navidrome's next scan) aren't copies to keep.
                val groups = withContext(Dispatchers.Default) { Duplicates.find(all.filterNot(GhostSongs::isGhost), { false }, dismissedDuplicates()) }
                _duplicates.value = DuplicateScan(all.size, groups, done = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _duplicates.value = DuplicateScan(all.size, emptyList(), done = true, error = friendly(e))
            }
        }
    }

    /** Group [key] isn't really duplicates: never show it again. */
    fun notDuplicates(key: String) {
        dupPrefs.edit().putStringSet("dismissed", dismissedDuplicates() + key).apply()
        _duplicates.update { s -> s?.copy(groups = s.groups.filterNot { it.key == key }) }
    }

    /**
     * Moves [song]'s file to the Trash folder in your music folder on the NAS (nothing is deleted;
     * Put back undoes it). NaviMuse stops showing it at once, and asks Navidrome for a quick scan
     * so it drops off Navidrome's lists too (if you're an admin; otherwise the next scan does it).
     * Away from home, where the NAS can't be reached, it waits (hidden) and moves next time the
     * phone is on home Wi-Fi.
     */
    fun moveToTrash(song: Song) {
        viewModelScope.launch {
            try {
                val outcome = TrashMover.trashOrQueue(app, song)
                _duplicates.update { s ->
                    s?.copy(
                        groups = s.groups.mapNotNull { g ->
                            val left = g.songs.filterNot { it.id == song.id }
                            if (left.size < 2) null else g.copy(songs = left, keep = g.keep?.takeIf { it != song.id })
                        },
                    )
                }
                say(
                    when (outcome) {
                        is TrashMover.Outcome.Moved ->
                            "Moved \"${song.title}\" to the Trash." + if (outcome.scanned) "" else " Navidrome drops it at its next scan."
                        TrashMover.Outcome.Queued ->
                            "Can't reach your NAS from here, so \"${song.title}\" moves to the Trash next time you're on home Wi-Fi. It's hidden until then."
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say(friendly(e))
            }
        }
    }

    /** Songs deleted away from home, waiting for the NAS. */
    val trashQueue: StateFlow<List<TrashQueue.Entry>> get() = TrashQueue.all

    /** Keeps a song that was waiting to move to the Trash: it's back in your lists. */
    fun keepWaitingSong(entry: TrashQueue.Entry) {
        TrashQueue.remove(entry.songId)
        GhostSongs.clear(entry.songId)
        TrashQueueWorker.sync(app)
        say("Kept \"${entry.title}\"")
    }

    /** Moves the songs waiting for home, if the NAS answers now (when the app opens). */
    private fun moveWaitingSongs() {
        if (TrashQueue.waiting().isEmpty()) return
        viewModelScope.launch {
            val run = runCatching { TrashMover.runQueue(app, retryProblems = false) }.getOrNull() ?: return@launch
            TrashQueueWorker.sync(app)
            when (run.moved.size) {
                0 -> {}
                1 -> say("Back home: moved \"${run.moved[0].title}\" to the Trash.")
                else -> say("Back home: moved ${run.moved.size} songs to the Trash.")
            }
        }
    }

    /**
     * What's in the Trash on the NAS (after moving the songs waiting for home, and emptying what's
     * been there 30 days, if that's on).
     */
    suspend fun trash(): List<TrashItem> {
        val share = app.shareLogin.value ?: return emptyList()
        if (!TrashMover.reachable(share.server)) {
            throw IllegalStateException("Can't reach your NAS from here. The Trash opens on your home Wi-Fi.")
        }
        TrashMover.runQueue(app, retryProblems = true)
        TrashQueueWorker.sync(app)
        return withContext(Dispatchers.IO) {
            MusicShare(share).use { ms ->
                if (settings.value.trashAutoEmpty) runCatching { ms.emptyOld() }
                ms.trash()
            }
        }
    }

    private var emptiedTrash = false

    /** Deletes for good the songs 30 days in the Trash: once a session, quietly, when it's on. */
    private fun emptyOldTrash() {
        if (emptiedTrash || !settings.value.trashAutoEmpty) return
        val share = app.shareLogin.value ?: return
        emptiedTrash = true
        viewModelScope.launch(Dispatchers.IO) {
            // Away from home: try again next time the app opens.
            if (!TrashMover.reachable(share.server)) {
                emptiedTrash = false
                return@launch
            }
            runCatching { MusicShare(share).use { it.emptyOld() } }
        }
    }

    /** Puts a song back from the Trash where it was, and has Navidrome pick it up again. */
    suspend fun putBack(item: TrashItem) {
        val share = app.shareLogin.value ?: throw IllegalStateException("No music folder set up.")
        val back = withContext(Dispatchers.IO) { MusicShare(share).use { it.putBack(item.path) } }
        runCatching {
            val native = NavidromeNative(app.http, app.login.value ?: return@runCatching)
            if (native.admin()) api().startQuickScan()
        }
        // It's where Navidrome expects it again: back in your lists.
        val trashed = item.path.trim('/').let { if (it.startsWith(SafetyGuard.TRASH + "/")) it else "${SafetyGuard.TRASH}/$it" }
        GhostSongs.clear(GhostSongs.all.value.values.filter { it.reason == "${GhostSongs.TRASHED} ($trashed)" }.map { it.id })
        say("Put back: $back")
    }

    // --- importing playlists (TIDAL links, song lists) -------------------------------------

    val tidalLogin: StateFlow<TidalLogin?> get() = app.tidalLogin

    fun saveTidal(login: TidalLogin?) {
        app.saveTidal(login)
        say(if (login == null) "TIDAL removed" else "TIDAL saved")
    }

    // --- TIDAL in Search, downloaded through Tidarr ----------------------------------------

    val tidarrLogin: StateFlow<TidarrLogin?> get() = app.tidarrLogin

    fun saveTidarr(login: TidarrLogin?) {
        app.saveTidarr(login)
        say(if (login == null) "Tidarr removed" else "Tidarr saved")
    }

    /** Checks Tidarr's address and key: null when they work, else what's wrong. */
    suspend fun testTidarr(login: TidarrLogin): String? = try {
        TidarrClient(app.http, login).check()
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        friendly(e)
    }

    /** One TIDAL client for searches, so its sign-in and its spacing between requests carry over. */
    private var tidalSearcher: Pair<TidalLogin, TidalClient>? = null

    private fun tidalBrowser(): TidalClient? {
        val login = app.tidalLogin.value ?: return null
        return tidalSearcher?.takeIf { it.first == login }?.second
            // Browsing shouldn't sit waiting out TIDAL's limits: one wait, then say so.
            ?: TidalClient(app.http, login, maxRetries = 1).also { tidalSearcher = login to it }
    }

    /** TIDAL's songs, albums and artists for [query]; null when no TIDAL app is set up. */
    suspend fun searchTidal(query: String): TidalSearch? = tidalBrowser()?.search(query)

    /**
     * Every album in your library by the artist called [name] (all of their albums, not only what
     * a search turns up), to tell which of their TIDAL albums you have already.
     */
    suspend fun libraryAlbumsBy(name: String): List<Album> {
        val found = api().search(name)
        val artists = found.artists.filter { TidalMatch.plain(it.name) == TidalMatch.plain(name) }
        val theirs = artists.flatMap { api().artist(it.id).albums }
        return (theirs + found.albums).distinctBy { it.id }
    }

    /** An artist's albums on TIDAL, newest first. */
    suspend fun tidalArtistAlbums(id: String, name: String): List<TidalAlbum> =
        (tidalBrowser() ?: throw IllegalStateException("Add your TIDAL app in Settings → TIDAL first.")).artistAlbums(id, name)

    private val _tidarrDownloads = MutableStateFlow<Map<String, TidarrStatus>>(emptyMap())

    /** Downloads sent to Tidarr from the app, by TIDAL id, and where they are. */
    val tidarrDownloads: StateFlow<Map<String, TidarrStatus>> = _tidarrDownloads.asStateFlow()

    private val tidarrTitles = HashMap<String, String>()
    private var tidarrWatch: Job? = null

    /** What was sent from here, so a download Tidarr skipped for a fixable reason can be sent again. */
    private val tidarrSent = HashMap<String, TidarrItem>()

    /** Failed downloads already looked into (each once, unless it's sent again). */
    private val tidarrExplained = HashSet<String>()

    private val _tidarrProblems = MutableStateFlow<Map<String, String>>(emptyMap())

    /** Why Tidarr couldn't download each failed one, by TIDAL id, in plain words. */
    val tidarrProblems: StateFlow<Map<String, String>> = _tidarrProblems.asStateFlow()

    /** Sends a song or album to Tidarr's download queue, then follows it there. */
    fun downloadWithTidarr(item: TidarrItem) {
        val login = app.tidarrLogin.value
        if (login == null) {
            say("Add your Tidarr in Settings → Tidarr first.")
            return
        }
        // Sent already: not twice.
        if (_tidarrDownloads.value[item.id].let { it != null && it != TidarrStatus.FAILED }) {
            say("${item.title} is in Tidarr already")
            return
        }
        tidarrTitles[item.id] = item.title
        tidarrSent[item.id] = item
        tidarrExplained.remove(item.id)
        _tidarrProblems.update { it - item.id }
        _tidarrDownloads.value = _tidarrDownloads.value + (item.id to TidarrStatus.QUEUED)
        viewModelScope.launch {
            try {
                TidarrClient(app.http, login).add(item)
                say("Sent to Tidarr: ${item.title}")
                watchTidarr()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _tidarrDownloads.value = _tidarrDownloads.value - item.id
                say(friendly(e))
            }
        }
    }

    // --- signing Tidarr in to TIDAL again ---------------------------------------------------------

    /** Where signing Tidarr in to TIDAL again is (null: not asked). */
    sealed interface TidarrSignIn {
        data class Needed(val reason: String) : TidarrSignIn
        data object Starting : TidarrSignIn
        data class Approve(val link: String) : TidarrSignIn
        data class Done(val sending: Int) : TidarrSignIn
        data class Failed(val reason: String) : TidarrSignIn
    }

    private val _tidarrSignIn = MutableStateFlow<TidarrSignIn?>(null)
    val tidarrSignIn: StateFlow<TidarrSignIn?> = _tidarrSignIn.asStateFlow()

    /** Downloads that waited for Tidarr's TIDAL sign-in: sent once it's back. */
    private val waitingForTidal = LinkedHashMap<String, TidarrItem>()
    private var tidarrSignInJob: Job? = null

    /** Offers to sign Tidarr in to TIDAL again (from Settings → Tidarr). */
    fun askTidarrSignIn() {
        _tidarrSignIn.value = TidarrSignIn.Needed("Sign Tidarr in to TIDAL again when its downloads say it isn't signed in.")
    }

    /**
     * Signs Tidarr in to TIDAL again: TIDAL gives a link where you approve it, and once Tidarr has
     * its new sign-in, the downloads that waited are sent.
     */
    fun signTidarrInToTidal() {
        val login = app.tidarrLogin.value ?: run {
            _tidarrSignIn.value = TidarrSignIn.Failed("Add your Tidarr in Settings → Tidarr first.")
            return
        }
        tidarrSignInJob?.cancel()
        _tidarrSignIn.value = TidarrSignIn.Starting
        tidarrSignInJob = viewModelScope.launch {
            try {
                TidarrClient(app.http, login).signInToTidal { link -> _tidarrSignIn.value = TidarrSignIn.Approve(link) }
                val waiting = waitingForTidal.values.toList()
                waitingForTidal.clear()
                _tidarrSignIn.value = TidarrSignIn.Done(waiting.size)
                // They were shown as still on their way: sent again for real now.
                _tidarrDownloads.value = _tidarrDownloads.value - waiting.map { it.id }.toSet()
                waiting.forEach { downloadWithTidarr(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _tidarrSignIn.value = TidarrSignIn.Failed(friendly(e))
            }
        }
    }

    /** Closes the sign-in (stopping it, if it's waiting for your approval). */
    fun closeTidarrSignIn() {
        tidarrSignInJob?.cancel()
        tidarrSignInJob = null
        _tidarrSignIn.value = null
    }

    /**
     * Follows Tidarr's queue while something sent from here isn't done. When downloads finish,
     * asks Navidrome for a quick scan so they show up (Tidarr can do that too), and songs for an
     * imported playlist are added to it once Navidrome has them.
     */
    private fun watchTidarr() {
        if (tidarrWatch?.isActive == true) return
        tidarrWatch = viewModelScope.launch {
            var lastScan = 0L
            var lastLook = 0L
            while (true) {
                val searching = _tidarrDownloads.value.values.any { it in TIDARR_ACTIVE }
                // Quick while something's on its way; slower while only imports wait.
                delay(if (searching) TIDARR_POLL_MS else TIDARR_SLOW_POLL_MS)
                val login = app.tidarrLogin.value ?: break
                val client = TidarrClient(app.http, login)
                val queue = try {
                    client.queue().toMutableMap()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                val fillIns = ImportFillIns.all.value
                val forImports = fillIns.map { it.tidalId }.toSet()
                // Newly failed ones (sent from here, or for an import): why? Some are sent again.
                if (queue != null) {
                    val failed = queue.filter { (id, status) ->
                        status == TidarrStatus.FAILED && id !in tidarrExplained && (id in _tidarrDownloads.value || id in forImports)
                    }.keys
                    val lostForImports = ArrayList<String>()
                    for (id in failed) {
                        val item = tidarrSent[id] ?: fillIns.firstOrNull { it.tidalId == id }?.let {
                            TidarrItem(id, TidarrItem.Kind.TRACK, it.wanted.title, it.wanted.artists.joinToString(", "))
                        }
                        if (explainFailure(client, id, item)) {
                            queue[id] = TidarrStatus.QUEUED
                        } else if (id in forImports) {
                            lostForImports += id
                        }
                    }
                    // Waiting for Tidarr's TIDAL sign-in: still on its way, not given up on.
                    waitingForTidal.keys.forEach { if (queue[it] == TidarrStatus.FAILED) queue[it] = TidarrStatus.QUEUED }
                    if (lostForImports.isNotEmpty()) {
                        val why = lostForImports.firstNotNullOfOrNull { _tidarrProblems.value[it] } ?: "Open Tidarr to see why."
                        say(
                            (if (lostForImports.size == 1) "Tidarr couldn't download a song for your import. " else "Tidarr couldn't download ${lostForImports.size} songs for your imports. ") + why,
                        )
                    }
                }
                if (queue != null) {
                    val before = _tidarrDownloads.value
                    // Gone from the queue (cleared in Tidarr): left as it was.
                    val now = before.mapValues { (id, status) -> queue[id] ?: status }
                    _tidarrDownloads.value = now
                    val done = now.filter { (id, status) -> status == TidarrStatus.FINISHED && before[id] != TidarrStatus.FINISHED }.keys
                    val importDone = fillIns.any { it.songId == null && queue[it.tidalId] == TidarrStatus.FINISHED }
                    if ((done.isNotEmpty() || importDone) && System.currentTimeMillis() - lastScan > SCAN_GAP_MS) {
                        runCatching { api().startQuickScan() }
                        lastScan = System.currentTimeMillis()
                        LoadCache.clear()
                    }
                    // Songs for imports are announced when they join their playlist instead.
                    val names = done.filter { it !in forImports }.mapNotNull { tidarrTitles[it] }
                    if (names.isNotEmpty()) {
                        say(
                            if (names.size == 1) "Downloaded: ${names.first()}. It shows up once Navidrome's scan finishes."
                            else "Downloaded ${names.size} from TIDAL. They show up once Navidrome's scan finishes.",
                        )
                    }
                    failedNow(before, now).filter { it !in forImports }.forEach { id ->
                        val why = _tidarrProblems.value[id] ?: "Open Tidarr to see why."
                        say("Tidarr couldn't download ${tidarrTitles[id] ?: "it"}. $why")
                    }
                }
                if (fillIns.isNotEmpty() && System.currentTimeMillis() - lastLook > FILL_IN_LOOK_MS) {
                    lastLook = System.currentTimeMillis()
                    fillIn(queue)
                }
                val waiting = ImportFillIns.all.value.any { it.songId == null }
                if (_tidarrDownloads.value.values.none { it in TIDARR_ACTIVE } && !waiting) break
            }
        }
    }

    /**
     * Imported songs Tidarr has downloaded: once Navidrome has them (and they play), they're
     * added to their playlist, or kept for it until it's saved. Ones Tidarr couldn't download,
     * or still missing after two days, are let go.
     */
    private suspend fun fillIn(queue: Map<String, TidarrStatus>?): Unit = PlaylistFollower.placing.withLock {
        val now = System.currentTimeMillis()
        // Playlists belong to the account they were saved in: only its songs go in now.
        val me = accountKey()
        val all = ImportFillIns.all.value.filter { it.account.isEmpty() || it.account == me }
        val failed = all.filter { it.songId == null && queue?.get(it.tidalId) == TidarrStatus.FAILED }
        val stale = all.filter { now - it.sentAt > ImportFillIns.GIVE_UP_MS }
        ImportFillIns.remove(failed + stale)
        if (failed.isNotEmpty()) {
            val names = failed.joinToString(", ") { it.wanted.title }
            say("Tidarr couldn't download ${if (failed.size == 1) names else "${failed.size} songs"} for \"${failed.first().playlistName}\". Open Tidarr to see why.")
        }
        // Done in Tidarr, or gone from its queue (cleared after finishing): in the library yet?
        val look = (all - (failed + stale).toSet()).filter { f ->
            f.songId == null && now - f.sentAt > FILL_IN_FIRST_LOOK_MS &&
                (queue == null || queue[f.tidalId] == TidarrStatus.FINISHED || queue[f.tidalId] == null)
        }.take(FILL_IN_BATCH)
        val placed = HashMap<String, MutableList<Pair<ImportFillIns.FillIn, String>>>()
        for (f in look) {
            val song = findInLibrary(f.wanted) ?: continue
            // An old copy that won't play: wait for the scan to bring in the new one.
            if (runCatching { probe(song.id) }.getOrNull()?.wontPlay() == true) continue
            val playlistId = f.playlistId
            if (playlistId == null) {
                ImportFillIns.found(f, song.id)
            } else {
                placed.getOrPut(playlistId) { ArrayList() }.add(f to song.id)
            }
        }
        for ((playlistId, items) in placed) {
            val ok = runCatching { api().addToPlaylist(playlistId, items.map { it.second }) }.isSuccess
            if (!ok) continue
            ImportFillIns.remove(items.map { it.first })
            _playlistsVersion.update { it + 1 }
            val name = items.first().first.playlistName
            say(if (items.size == 1) "Added \"${items.first().first.wanted.title}\" to \"$name\"" else "Added ${items.size} downloaded songs to \"$name\"")
        }
    }

    /**
     * Looks into a download Tidarr couldn't do (once): one TIDAL only gave in Dolby Atmos is sent
     * again asking for that version, and one that failed for Tidarr's TIDAL sign-in waits for it to
     * be signed in again (both true: still on its way); otherwise the reason is kept to show.
     */
    private suspend fun explainFailure(client: TidarrClient, id: String, item: TidarrItem?): Boolean {
        tidarrExplained += id
        val failure = try {
            client.failure(id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            TidarrFailure(TidarrFailure.Kind.UNKNOWN, "Open Tidarr to see why.")
        }
        if (failure.kind == TidarrFailure.Kind.ATMOS_ONLY && item != null && !item.atmos) {
            val again = item.copy(atmos = true)
            val sent = try {
                client.add(again)
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            }
            if (sent) {
                tidarrSent[id] = again
                tidarrExplained -= id
                if (id in _tidarrDownloads.value) _tidarrDownloads.value = _tidarrDownloads.value + (id to TidarrStatus.QUEUED)
                return true
            }
        }
        if (failure.kind == TidarrFailure.Kind.SIGN_IN) {
            // Waits, and is sent again once Tidarr is signed in to TIDAL again (offered right away).
            if (_tidarrSignIn.value == null) _tidarrSignIn.value = TidarrSignIn.Needed(failure.reason)
            if (item != null) {
                waitingForTidal[id] = item
                return true
            }
        }
        _tidarrProblems.update { it + (id to failure.reason) }
        return false
    }

    private fun failedNow(before: Map<String, TidarrStatus>, now: Map<String, TidarrStatus>): List<String> =
        now.filter { (id, status) -> status == TidarrStatus.FAILED && before[id] != TidarrStatus.FAILED }.keys.toList()

    /** Where an import's songs come from: a TIDAL playlist link, or a list (pasted or a file). */
    sealed interface ImportSource {
        data class Tidal(val link: String) : ImportSource
        data class SongList(val name: String, val text: String) : ImportSource
    }

    /** An import so far: which songs were found in your library, which weren't. */
    data class ImportProgress(
        val name: String,
        val total: Int,
        val done: Int,
        val found: List<Song>,
        val missing: List<WantedSong>,
        /** In your library, but its file won't play: left out of the playlist. */
        val unplayable: List<Song> = emptyList(),
        /** The songs missing (or not playing) that were sent to Tidarr, once the import is done. */
        val tidarr: TidarrSend? = null,
    ) {
        val finished: Boolean get() = done >= total
    }

    /** Missing songs from a TIDAL import sent to Tidarr: [sent] of them; [left] not, because of [problem]. */
    /** Songs sent to Tidarr; [left] not sent ([problem] says why). */
    data class TidarrSend(val sent: Int, val left: Int, val problem: String? = null)

    private val imports = HashMap<String, ImportSource>()

    /** Holds [source] for the import page (a list can be long, so it isn't put in the route). */
    fun stageImport(source: ImportSource): String {
        val key = java.util.UUID.randomUUID().toString()
        imports[key] = source
        return key
    }

    private val _openImport = MutableStateFlow<String?>(null)

    /** An import to open (a TIDAL link shared to the app), by its key; cleared once it's open. */
    val openImport: StateFlow<String?> = _openImport.asStateFlow()

    /** A TIDAL link shared to the app (from TIDAL's Share): opens the import of its songs. */
    fun importShared(link: String) {
        _openImport.value = stageImport(ImportSource.Tidal(link))
    }

    fun importOpened() {
        _openImport.value = null
    }

    /**
     * Reads the songs [key]'s source lists and finds each one in your library, reporting as it
     * goes. Nothing is saved: the import page saves the songs found as a new playlist when asked.
     * [onWait]: TIDAL asked to slow down, so reading its playlist waits this many seconds (0: going again).
     */
    suspend fun runImport(key: String, onWait: (Int) -> Unit = {}, onProgress: (ImportProgress) -> Unit) {
        val source = imports[key] ?: throw IllegalStateException("That import is gone. Start it again.")
        val (name, wanted) = when (source) {
            is ImportSource.Tidal -> {
                val login = app.tidalLogin.value
                    ?: throw IllegalStateException("To read TIDAL links, add your TIDAL Client ID and secret in Settings → TIDAL. Or paste the songs as a list instead.")
                val link = TidalLinks.parse(source.link)
                    ?: throw IllegalStateException("That isn't a TIDAL link the app can read: a playlist, mix, album, song or artist.")
                val tidal = TidalClient(app.http, login, onWait = { s -> withContext(Dispatchers.Main) { onWait(s) } })
                val playlist = tidal.read(link)
                playlist.name to playlist.tracks.map { WantedSong(it.title, it.artists, it.durationSec, tidalId = it.id) }
            }
            is ImportSource.SongList -> source.name to SongLists.parse(source.text)
        }
        if (wanted.isEmpty()) throw IllegalStateException("No songs came back from that. Check the link or the list.")
        val results = arrayOfNulls<Song>(wanted.size)
        val wontPlay = arrayOfNulls<Song>(wanted.size)
        var done = 0
        var sent: TidarrSend? = null
        fun report() = onProgress(
            ImportProgress(
                name,
                wanted.size,
                done,
                (0 until done).mapNotNull { results[it] },
                (0 until done).filter { results[it] == null && wontPlay[it] == null }.map { wanted[it] },
                (0 until done).mapNotNull { wontPlay[it] },
                sent,
            ),
        )
        report()
        // A few songs at a time, so a long playlist is quick without crowding the server. Each
        // song found is tried (the first byte of its file), so only songs that play get in.
        wanted.indices.chunked(6).forEach { batch ->
            coroutineScope {
                batch.map { i ->
                    async<Triple<Int, Song?, Song?>> {
                        val song = findInLibrary(wanted[i]) ?: return@async Triple(i, null, null)
                        val check = runCatching { probe(song.id) }.getOrNull()
                        if (check != null && check.wontPlay()) Triple(i, null, song) else Triple(i, song, null)
                    }
                }.awaitAll()
            }.forEach { (i, song, broken) ->
                results[i] = song
                wontPlay[i] = broken
            }
            done = batch.last() + 1
            report()
        }
        // What's missing (or won't play) comes from TIDAL through Tidarr, and joins the playlist later.
        if (source is ImportSource.Tidal) {
            sent = sendToTidarr(key, name, wanted.indices.filter { results[it] == null }.map { wanted[it] })
            if (sent != null) report()
        }
    }

    /**
     * Sends a TIDAL import's missing songs to Tidarr (once per import) and keeps them in
     * [ImportFillIns], to be added to the playlist when they're in your library. Null when
     * nothing's missing.
     */
    private suspend fun sendToTidarr(key: String, name: String, missing: List<WantedSong>): TidarrSend? {
        val fetch = missing.filter { it.tidalId != null }.distinctBy { it.tidalId }
        if (fetch.isEmpty()) return null
        val login = app.tidarrLogin.value
            ?: return TidarrSend(0, fetch.size, "Set up Tidarr in Settings → Tidarr, and songs missing from imports download by themselves.")
        // The import page opened again: what was sent stays sent.
        val already = ImportFillIns.forImport(key).map { it.tidalId }.toSet()
        val client = TidarrClient(app.http, login)
        val added = ArrayList<ImportFillIns.FillIn>()
        var failed = 0
        var problem: String? = null
        for (w in fetch) {
            val id = w.tidalId ?: continue
            if (id in already) continue
            try {
                val item = TidarrItem(id, TidarrItem.Kind.TRACK, w.title, w.artists.joinToString(", "))
                client.add(item)
                tidarrSent[id] = item
                tidarrExplained -= id
                added += ImportFillIns.FillIn(id, w, key, name, System.currentTimeMillis(), account = accountKey())
                tidarrTitles[id] = w.title
                _tidarrDownloads.value = _tidarrDownloads.value + (id to TidarrStatus.QUEUED)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed++
                problem = friendly(e)
                // Tidarr isn't answering at all: no point trying every song.
                if (added.isEmpty() && failed >= 3) break
            }
        }
        ImportFillIns.add(added)
        if (added.isNotEmpty()) watchTidarr()
        val sent = already.size + added.size
        val left = fetch.size - sent
        return TidarrSend(sent, left, problem.takeIf { left > 0 })
    }

    /**
     * Saves an import's songs as a new playlist. Songs still downloading through Tidarr join it
     * when they're in your library; ones that came in already join it now.
     */
    fun saveImport(key: String, name: String, songs: List<Song>, follow: Boolean = false) = action("Saving playlist…") {
        val safe = PlaylistNames.safe(name)
        val id = api().createPlaylist(safe, songs.map { it.id })
        ImportFillIns.attach(key, id)
        val ready = ImportFillIns.forImport(key).filter { it.songId != null }
        if (ready.isNotEmpty()) {
            api().addToPlaylist(id, ready.mapNotNull { it.songId })
            ImportFillIns.remove(ready)
        }
        _playlistsVersion.update { it + 1 }
        val link = (imports[key] as? ImportSource.Tidal)?.link
        if (follow && link != null) {
            FollowedPlaylists.put(FollowedPlaylists.Follow(id, safe, link, accountKey()))
            checkFollowed(id, force = true)
        }
        val waiting = ImportFillIns.forImport(key).size
        say(
            "Saved playlist \"$safe\"" +
                when (waiting) {
                    0 -> ""
                    1 -> "; 1 more song joins it once Tidarr has downloaded it"
                    else -> "; $waiting more songs join it as Tidarr downloads them"
                },
        )
    }

    // --- playlists that follow one on TIDAL --------------------------------------------------

    val followed: StateFlow<List<FollowedPlaylists.Follow>> = FollowedPlaylists.all

    /** The TIDAL playlist [p] follows, if it does. */
    fun followOf(p: Playlist): FollowedPlaylists.Follow? = FollowedPlaylists.find(accountKey(), p.id)

    /** Whether the import [key] is of a TIDAL playlist that can be followed. */
    fun canFollowImport(key: String): Boolean =
        (imports[key] as? ImportSource.Tidal)?.let { PlaylistFollower.canFollow(it.link) } == true

    /** Playlists of new [genre] music on TIDAL ("country"), TIDAL's own first. */
    suspend fun newMusicPlaylists(genre: String): List<TidalPlaylistInfo> {
        val tidal = tidalBrowser() ?: throw IllegalStateException("Add your TIDAL Client ID and secret in Settings → TIDAL first.")
        return tidal.searchPlaylists("new $genre")
    }

    /** Makes your playlist [p] follow the TIDAL playlist at [link]. Returns what's wrong with the link, or null. */
    fun follow(p: Playlist, link: String): String? {
        if (tidalLogin.value == null) return "Add your TIDAL Client ID and secret in Settings → TIDAL first."
        if (!PlaylistFollower.canFollow(link)) return "That isn't a TIDAL playlist link. In TIDAL, open the playlist and tap Share → Copy link."
        FollowedPlaylists.put(FollowedPlaylists.Follow(p.id, p.name, link.trim(), accountKey()))
        checkFollowed(p.id, force = true, tell = true)
        return null
    }

    fun stopFollowing(p: Playlist) {
        FollowedPlaylists.remove(accountKey(), p.id)
        say("\"${p.name}\" won't get new songs from TIDAL any more. Its songs stay.")
    }

    /** Looks on TIDAL for songs new in followed playlists ([only] one). [tell]: say so even when there are none. */
    fun checkFollowed(only: String? = null, force: Boolean = false, tell: Boolean = false) {
        if (FollowedPlaylists.of(accountKey()).isEmpty()) return
        viewModelScope.launch {
            if (tell) say("Checking TIDAL for new songs…")
            val r = try {
                PlaylistFollower.check(app, only, force)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PlaylistFollower.Result(problem = friendly(e))
            }
            if (r.added > 0) _playlistsVersion.update { it + 1 }
            if (r.sent > 0) watchTidarr()
            fun songs(n: Int) = if (n == 1) "1 new song" else "$n new songs"
            val news = listOfNotNull(
                if (r.added > 0) "Added ${songs(r.added)} from TIDAL." else null,
                if (r.sent > 0) "${songs(r.sent)} from TIDAL downloading with Tidarr." else null,
            ).joinToString(" ")
            when {
                news.isNotEmpty() -> say(news)
                tell -> say(r.problem ?: "Up to date with TIDAL.")
            }
        }
    }

    /** Your library's copy of [w], if it has one (see SongMatch). Songs you deleted don't count. */
    private suspend fun findInLibrary(w: WantedSong): Song? {
        suspend fun look(q: String, n: Int, want: WantedSong): Song? {
            if (q.isBlank()) return null
            val hits = runCatching { api().search(q, songs = n, albums = 0, artists = 0).songs }.getOrDefault(emptyList())
            return SongMatch.best(want, GhostSongs.playable(hits))
        }
        return look(SongMatch.query(w), 10, w)
            // The title alone: the artist may be written differently.
            ?: look(SongMatch.plain(w.title), 25, w)
            // A pasted "Title - Artist", the other way round.
            ?: w.artists.singleOrNull()?.let { a -> WantedSong(a, listOf(w.title), w.durationSec).let { look(SongMatch.query(it), 10, it) } }
    }

    suspend fun searchSongs(query: String): List<Song> = api().search(query, songs = 25, albums = 0, artists = 0).songs

    /** Bitrate the server converts to on the phone's current network (0 = the original file). */
    fun streamingKbps(song: Song): Int = kotlin.math.abs(app.bitrateFor(song))

    /**
     * Turns Dolby Atmos (and surround) on or off for this device. Songs in the queue switch at
     * once; downloaded ones are downloaded again in the other form.
     */
    fun setDolby(on: Boolean) {
        if (settings.value.dolbyOriginal == on) return
        val api = app.api()
        val again = if (api == null) emptyList() else downloads.value.values.map { it.song }.filter { Dolby.labelFor(it) != null }
        // Before the setting changes, so the queue doesn't go on using the old copies.
        if (again.isNotEmpty()) Downloads.remove(app, again.map { it.id })
        updateSettings { it.copy(dolbyOriginal = on) }
        if (api == null || again.isEmpty()) return
        Downloads.add(app, api, again, app::downloadBitrateFor)
        say("Downloading ${again.size} Dolby song${if (again.size == 1) "" else "s"} again ${if (on) "in Dolby" else "in stereo"}.")
    }

    // --- Dolby Atmos -------------------------------------------------------------------------

    val dolby: StateFlow<Map<String, String>> = Dolby.known

    /**
     * Finds out once per album whether it's Dolby Atmos (or other Dolby / surround), by reading
     * the start (or end) of one track. The server can't tell an Atmos .m4a from a plain one.
     */
    fun checkDolby(albumId: String, songs: List<Song>) {
        if (Dolby.albumChecked(albumId) || songs.isEmpty()) return
        // Navidrome reports channels (6 for 5.1) but not the codec, so a surround .m4a may be
        // Dolby Atmos, Dolby Digital Plus or plain multichannel AAC: look inside to name it.
        val fromServer = songs.firstNotNullOfOrNull { Dolby.hint(it) }
        val sample = songs.firstOrNull { Dolby.canSniff(it) }
        if (sample == null) {
            Dolby.rememberAlbum(albumId, fromServer)
            return
        }
        viewModelScope.launch {
            runCatching {
                val head = api().peek(sample.id, fromEnd = false)
                Dolby.sniff(head) ?: if (Dolby.needsTail(head)) Dolby.sniff(api().peek(sample.id, fromEnd = true)) else null
            }.onSuccess { Dolby.rememberAlbum(albumId, it ?: fromServer) }
        }
    }

    fun audioSessionId(): Int = app.audioSessionId

    // --- colour themes (Symfonium / Material Theme Builder) ----------------------------------

    val themes: StateFlow<List<CustomTheme>> = CustomThemes.all

    /** Symfonium now-playing and application styles in use. */
    val nowPlayingStyle: StateFlow<NowPlayingStyle?> = SymfoniumStyles.nowPlaying
    val appStyle: StateFlow<AppStyle?> = SymfoniumStyles.app

    fun removeNowPlayingStyle() {
        SymfoniumStyles.removeNowPlaying()
        say("Back to NaviMuse's playing screen")
    }

    fun removeAppStyle() {
        SymfoniumStyles.removeApp()
        say("Back to NaviMuse's layout")
    }

    /** Installs a theme or style file of any kind Symfonium shares. */
    private fun importAny(text: String, fileName: String) {
        if (SymfoniumStyles.typeOf(text) != null) {
            val name = SymfoniumStyles.install(text)
            say("Using \"$name\"")
        } else {
            addTheme(CustomThemes.parse(text, fileName))
        }
    }

    /** Picking a colour theme brings its own accent back too. */
    fun useTheme(id: String?) = updateSettings { it.copy(themeId = id, look = it.look.copy(accent = Accent.THEME)) }

    /** Changes something in Settings → Customize. */
    fun updateLook(change: (Look) -> Look) = updateSettings { it.copy(look = change(it.look).sanitized()) }

    /** A Symfonium icon pack ("<package>/<pack id>"), or null for NaviMuse's own icons. */
    fun useIconPack(id: String?) = updateSettings { it.copy(iconPack = id) }

    fun deleteTheme(theme: CustomTheme) {
        if (settings.value.themeId == theme.id) useTheme(null)
        CustomThemes.delete(theme.id)
        say("Removed \"${theme.name}\"")
    }

    private fun addTheme(theme: CustomTheme) {
        CustomThemes.save(theme)
        useTheme(theme.id)
        say("Using \"${theme.name}\"")
    }

    /** Imports a theme file picked on the phone or opened with NaviMuse. */
    fun importTheme(uri: Uri) {
        viewModelScope.launch {
            try {
                val (name, text) = withContext(Dispatchers.IO) {
                    val resolver = app.contentResolver
                    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst()) c.getString(0) else null
                    } ?: uri.lastPathSegment.orEmpty()
                    val bytes = resolver.openInputStream(uri)?.use { it.readNBytesCompat(MAX_THEME_BYTES) }
                        ?: throw ThemeFormatException("Couldn't open that file.")
                    name to String(bytes, Charsets.UTF_8)
                }
                importAny(text, name)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say(e.message ?: "Couldn't import that theme.")
            }
        }
    }

    /** Imports a theme from a Symfonium Styles page link or a direct link to a theme file. */
    fun importThemeFromLink(link: String) {
        val url = CustomThemes.downloadUrl(link) ?: run {
            say("NaviMuse opens TIDAL links (playlists, mixes, albums, songs, artists) and theme links. That's neither.")
            return
        }
        action("Downloading theme…") {
            val text = withContext(Dispatchers.IO) {
                app.http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                    if (!r.isSuccessful) throw IOException("The theme link answered ${r.code}.")
                    val bytes = r.body?.byteStream()?.use { it.readNBytesCompat(MAX_THEME_BYTES) } ?: ByteArray(0)
                    String(bytes, Charsets.UTF_8)
                }
            }
            importAny(text, url.removeSuffix("/download").substringAfterLast('/'))
        }
    }

    private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (out.size() < max) {
            val n = read(buf, 0, minOf(buf.size, max - out.size()))
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    suspend fun lyrics(song: Song): Lyrics? = api().lyrics(song.id)

    /** Shuffles every song in a genre. */
    fun playGenre(genre: String) = action("Shuffling $genre…") {
        val songs = Blocklist.allowed(api().songsByGenre(genre, 300))
        if (songs.isEmpty()) say("No songs tagged $genre.") else play(songs, shuffle = true, from = PlaySource(genre, Route.GenrePage(genre)))
    }

    // --- favourites ------------------------------------------------------------------------

    private var starredCall: Pair<Long, Deferred<app.navimuse.net.Starred>>? = null

    /**
     * Your favourites (songs, albums, artists). Home asks for them from up to three rows at once:
     * they share one request, and a result a few seconds old.
     */
    suspend fun starredShared(): app.navimuse.net.Starred {
        val now = System.currentTimeMillis()
        val call = synchronized(this) {
            starredCall?.takeIf { (at, d) -> now - at < STARRED_SHARE_MS && !(d.isCompleted && d.getCompletionExceptionOrNull() != null) }?.second
                ?: viewModelScope.async { api().starred() }.also { starredCall = now to it }
        }
        return call.await()
    }

    fun isStarred(id: String, fallback: Boolean): Boolean = _stars.value[id] ?: fallback

    fun setStar(id: String, kind: SubsonicClient.StarKind, starred: Boolean) {
        _stars.update { it + (id to starred) }
        if (kind == SubsonicClient.StarKind.SONG) player.markStarred(id, starred)
        action {
            try {
                if (starred) api().star(id, kind) else api().unstar(id, kind)
                // The next look at your favourites asks the server again.
                synchronized(this@AppViewModel) { starredCall = null }
                if (starred && kind == SubsonicClient.StarKind.SONG && settings.value.autoDownloadFavourites) runCatching { app.syncAutoDownloads() }
            } catch (e: Exception) {
                _stars.update { it + (id to !starred) }
                throw e
            }
        }
    }

    // --- auto cache ----------------------------------------------------------------------

    /** Bytes in the stream cache and how many songs they belong to. */
    fun cacheUsage(): Pair<Long, Int> = AudioCache.usage(app)

    /** Empties the stream cache (downloads stay). */
    fun clearCache() = action {
        withContext(Dispatchers.IO) { AudioCache.clear(app) }
        say("Cache cleared. Downloads are still on the phone.")
    }

    // --- song menu: credits, save for later, blocking ------------------------------------

    suspend fun credits(song: Song): List<Credit> = api().credits(song.id)

    /** Adds the song to your "Saved for later" playlist (made the first time). Only ever adds. */
    fun saveForLater(song: Song) = action {
        val existing = ownPlaylists().firstOrNull { it.name.equals(SAVED_FOR_LATER, ignoreCase = true) }
        if (existing == null) {
            api().createPlaylist(SAVED_FOR_LATER, listOf(song.id))
        } else {
            if (api().playlist(existing.id).songs.any { it.id == song.id }) {
                say("\"${song.title}\" is already saved for later")
                return@action
            }
            api().addToPlaylist(existing.id, listOf(song.id))
        }
        _playlistsVersion.update { it + 1 }
        say("Saved for later: ${song.title}")
    }

    val blockedMusic: StateFlow<Blocklist.Lists> = Blocklist.lists

    /** Blocks a song on this phone; if it's playing, moves on to the next one. */
    fun blockSong(song: Song) {
        Blocklist.blockSong(song)
        skipIfPlaying(song)
        say("Blocked \"${song.title}\". It's left out of mixes and radio, and skipped when it comes up.")
    }

    fun blockArtist(song: Song) {
        Blocklist.blockArtist(song)
        skipIfPlaying(song)
        say("Blocked ${song.artist}. Their songs are left out of mixes and radio, and skipped when they come up.")
    }

    fun unblockSong(id: String) = Blocklist.unblockSong(id)
    fun unblockArtist(id: String) = Blocklist.unblockArtist(id)

    private fun skipIfPlaying(song: Song) {
        val current = playerState.value.current?.song ?: return
        if (Blocklist.isBlocked(current) && playerState.value.hasNext) player.next()
    }

    // --- playlists (add-only) --------------------------------------------------------------

    fun savePlaylist(name: String, songs: List<Song>) = action("Saving playlist…") {
        if (songs.isEmpty()) {
            say("There's nothing to save yet.")
            return@action
        }
        val safe = PlaylistNames.safe(name)
        api().createPlaylist(safe, songs.map { it.id })
        _playlistsVersion.update { it + 1 }
        say(
            if (safe != name.trim()) "Saved as \"$safe\" (names ending in _automatic get deleted by AudioMuse-AI)"
            else "Saved playlist \"$safe\"",
        )
    }

    fun addToPlaylist(playlist: Playlist, songs: List<Song>) = action {
        api().addToPlaylist(playlist.id, songs.map { it.id })
        _playlistsVersion.update { it + 1 }
        say(if (songs.size == 1) "Added to ${playlist.name}" else "Added ${songs.size} songs to ${playlist.name}")
    }

    /** Copies an AudioMuse-AI "_automatic" playlist to a normal one, so its next run can't erase it. */
    fun keepCopy(playlist: Playlist) = action("Keeping a copy…") {
        val name = keepOne(playlist, api().playlists().map { it.name })
        _playlistsVersion.update { it + 1 }
        if (name != null) say("Kept as \"$name\". AudioMuse-AI won't touch it.")
    }

    fun keepAll(playlists: List<Playlist>) = action("Keeping copies…") {
        val names = api().playlists().map { it.name }.toMutableList()
        var kept = 0
        for (p in playlists.filter { it.isAudioMuseManaged }) {
            keepOne(p, names)?.let {
                names += it
                kept++
            }
        }
        _playlistsVersion.update { it + 1 }
        say("Kept $kept AudioMuse-AI playlist${if (kept == 1) "" else "s"}.")
    }

    private suspend fun keepOne(playlist: Playlist, existingNames: List<String>): String? {
        val songs = api().playlist(playlist.id).songs
        if (songs.isEmpty()) {
            say("${playlist.name} is empty, so there's nothing to keep.")
            return null
        }
        val name = PlaylistNames.keptCopyName(playlist.name, existingNames)
        api().createPlaylist(name, songs.map { it.id })
        return name
    }

    // --- deleting playlists (restorable for 30 days) -------------------------------------------

    val deletedPlaylists: StateFlow<List<DeletedPlaylists.Entry>> get() = DeletedPlaylists.all

    /** Your own playlists (as an admin, Navidrome would let you delete anyone's: NaviMuse won't). */
    fun canDelete(p: Playlist): Boolean = p.ownedBy(login.value?.username)

    /**
     * Deletes playlist [p] from Navidrome (its songs stay in your library). Its name and songs are
     * kept on the phone first, so Undo, or Restore within 30 days, makes it again.
     */
    fun deletePlaylist(p: Playlist) = action("Deleting playlist…") {
        if (!canDelete(p)) {
            say("\"${p.name}\" is ${p.owner}'s playlist, so NaviMuse won't delete it.")
            return@action
        }
        val songs = api().playlist(p.id).songs
        val entry = DeletedPlaylists.Entry(p.id, p.name, songs.map { it.id }, songs.sumOf { it.duration }, System.currentTimeMillis())
        DeletedPlaylists.add(entry)
        SafetyGuard.permitPlaylistDelete(p.id)
        try {
            api().deletePlaylist(p.id)
        } catch (e: Exception) {
            DeletedPlaylists.remove(p.id)
            throw e
        }
        FollowedPlaylists.remove(accountKey(), p.id)
        if (p.id in settings.value.autoDownloadPlaylists) {
            updateSettings { it.copy(autoDownloadPlaylists = it.autoDownloadPlaylists - p.id) }
        }
        _playlistsVersion.update { it + 1 }
        _notes.tryEmit(Note("Deleted \"${p.name}\". Its songs are still in your library.", "Undo") { restorePlaylist(entry) })
    }

    /** Makes a deleted playlist again, with the same name and songs. */
    fun restorePlaylist(entry: DeletedPlaylists.Entry) = action("Restoring playlist…") {
        val name = PlaylistNames.safe(entry.name)
        api().createPlaylist(name, entry.songIds)
        DeletedPlaylists.remove(entry.playlistId)
        _playlistsVersion.update { it + 1 }
        say(if (name != entry.name.trim()) "Restored as \"$name\" (AudioMuse-AI deletes names ending in _automatic)" else "Restored \"$name\"")
    }

    /** Your playlists (owner names regardless of capitals), without AudioMuse-AI's own. */
    suspend fun ownPlaylists(): List<Playlist> {
        val me = login.value?.username
        return api().playlists().filter { it.ownedBy(me) && !it.isAudioMuseManaged }
    }

    companion object {
        /** Suggested songs shown at the bottom of a playlist at once. */
        private const val SUGGESTED = 8

        /** How long an admin's unlock shows the hidden settings on a non-admin's phone. */
        const val UNLOCK_MINUTES = 10

        /** How long one favourites request is shared (see starredShared). */
        private const val STARRED_SHARE_MS = 10_000L
        /** How often coming back to the app looks for favourites to download. */
        private const val DOWNLOAD_SYNC_MS = 10 * 60_000L

        /** Covers fetched ahead for one list, at most. */
        private const val PREFETCH_COVERS = 200

        /** How often Tidarr's queue is read while a download from here isn't done. */
        private const val TIDARR_POLL_MS = 5_000L
        private const val TIDARR_SLOW_POLL_MS = 30_000L

        /** Quick scans asked for, at most this often. */
        private const val SCAN_GAP_MS = 60_000L

        /** Downloaded songs for imports: looked for in the library this often, a few at a time. */
        private const val FILL_IN_LOOK_MS = 30_000L
        private const val FILL_IN_FIRST_LOOK_MS = 30_000L
        private const val FILL_IN_BATCH = 10
        private val TIDARR_ACTIVE = setOf(TidarrStatus.QUEUED, TidarrStatus.DOWNLOADING, TidarrStatus.PROCESSING)

        /** Making today's Daily Mixes waits this long after opening, so the screen loads first. */
        private const val DAILY_MIX_WAIT_MS = 4_000L

        /** After making them failed, how long before trying again by itself. */
        private const val DAILY_MIX_RETRY_MS = 15 * 60_000L

        /** The playlist "Save for later" adds songs to. */
        const val SAVED_FOR_LATER = "Saved for later"

        /** Songs the music folder Test looks for (any one found is enough). */
        private const val TEST_SONGS = 5
    }
}
