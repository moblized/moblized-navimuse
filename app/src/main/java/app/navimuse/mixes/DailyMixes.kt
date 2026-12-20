package app.navimuse.mixes

import android.content.Context
import app.navimuse.data.Blocklist
import app.navimuse.net.Album
import app.navimuse.net.AlbumListType
import app.navimuse.net.Song
import app.navimuse.net.SongJson
import app.navimuse.net.SubsonicClient
import java.io.File
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject

/**
 * Daily Mixes: one mix from each of a few albums you play a lot (one per artist), made once a day
 * and kept on the phone, so they open at once, stay the same all day and still open offline. A mix
 * made from an album's page is kept for the day too. The next day brings new ones. Each account
 * has its own, kept apart: switching back to one shows the same mixes as before.
 *
 * [DailyMixCache] keeps their songs in the phone's cache.
 */
object DailyMixes {
    /** How many Daily Mixes Home shows. */
    /** Mixes kept for what you picked (your artists and genres), even with plenty of plays. */
    const val LIKED_SLOTS = 2

    const val COUNT = 6

    /** Album mixes made from album pages that are kept for the day, at most. */
    private const val OTHERS = 20

    /** A Daily Mix: the [album] it grew from and its songs (the first is the one it started from). */
    data class Saved(val album: Album, val songs: List<Song>)

    /** One day's mixes ([date] like "2026-12-02"): [home] for Home, [others] made from album pages. */
    data class Day(val date: String, val home: List<Saved>, val others: List<Saved> = emptyList()) {
        fun find(albumId: String): Saved? =
            home.firstOrNull { it.album.id == albumId } ?: others.firstOrNull { it.album.id == albumId }
    }

    private var dir: File? = null

    /** The signed-in account's file, or null when no one is. */
    @Volatile private var file: File? = null

    /** Whose mixes these are ("user@server"; "" when no one is signed in). */
    @Volatile var account: String = ""
        private set

    private val lock = Mutex()

    /** Reads and writes the file, one at a time, off the main thread. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    /** Server requests at once while making the day's mixes, so the rest of the app isn't kept waiting. */
    private const val AT_ONCE = 2

    private val _day = MutableStateFlow<Day?>(null)

    /** The latest mixes made (today's, or older ones until today's are made). */
    val day: StateFlow<Day?> = _day.asStateFlow()

    fun init(context: Context, account: String?) = initIn(context.applicationContext.filesDir, account)

    fun initIn(dir: File, account: String?) {
        if (this.dir != null) return
        this.dir = dir
        // From before each account had its own: the signed-in one's.
        val old = File(dir, "daily-mixes.json")
        if (account != null && old.exists()) runCatching { old.renameTo(fileFor(account)) }
        use(account)
    }

    /** Shows [account]'s mixes (kept for it on the phone), or none when [account] is null. */
    fun use(account: String?) {
        val f = account?.let { fileFor(it) }
        if (f != null && f == file) return
        this.account = account.orEmpty()
        file = f
        _day.value = null
        if (f == null) return
        io.launch {
            val read = runCatching { if (f.exists()) fromJson(f.readText()) else null }.getOrNull()
            // Still this account's, and nothing made meanwhile.
            if (read != null && file == f) _day.compareAndSet(null, read)
        }
    }

    /** Forgets [account]'s mixes (it was removed from the phone). */
    fun forget(account: String) {
        val f = fileFor(account) ?: return
        if (f == file) use(null)
        io.launch { runCatching { f.delete() } }
    }

    /** Waits for the file work so far (for tests). */
    suspend fun settle() = io.launch { }.join()

    private fun fileFor(account: String): File? {
        val d = dir ?: return null
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(account.toByteArray())
            .take(8).joinToString("") { "%02x".format(it) }
        return File(d, "daily-mixes-$hash.json")
    }

    fun dateOf(millis: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochMilli(millis).atZone(zone).toLocalDate().toString()

    fun today(): String = dateOf(System.currentTimeMillis())

    /** Whether today's mixes are made. */
    fun madeToday(): Boolean = _day.value?.let { it.date == today() && it.home.isNotEmpty() } == true

    /** The kept mix from [albumId], if there is one (opens offline too). */
    fun find(albumId: String): Saved? = _day.value?.find(albumId)

    /** Keeps a mix made, or made again, from [saved]'s album for the rest of the day. */
    fun keep(saved: Saved) {
        if (file == null) return
        val d = _day.value ?: Day(today(), emptyList())
        save(put(d, saved))
    }

    /** [day] with [saved] in place of the mix from the same album (Home's, or a page's). */
    fun put(day: Day, saved: Saved): Day =
        if (day.home.any { it.album.id == saved.album.id }) {
            day.copy(home = day.home.map { if (it.album.id == saved.album.id) saved else it })
        } else {
            day.copy(others = (day.others.filterNot { it.album.id == saved.album.id } + saved).takeLast(OTHERS))
        }



    /**
     * Makes today's mixes, unless they're made already (or [force]). Returns the day's mixes, or
     * null when there's nothing to show yet. Errors (no connection) are thrown; the older mixes stay.
     */
    suspend fun refresh(
        api: SubsonicClient,
        size: Int,
        force: Boolean = false,
        genres: List<String> = emptyList(),
        skipFactor: Double? = null,
    ): Day? = lock.withLock {
        // An account just switched to: its kept mixes first, so they aren't made again over them.
        settle()
        if (!force && madeToday()) return _day.value
        // Made for whoever is signed in now; if that changes meanwhile, they aren't kept.
        val forFile = file ?: return null
        val frequent = api.albumList(AlbumListType.FREQUENT, 30)
        val liked = runCatching { likedAlbums(api, genres) }.getOrDefault(emptyList())
        val random = if ((frequent + liked).distinctBy(::artistOf).size < COUNT) api.albumList(AlbumListType.RANDOM, 30) else emptyList()
        val albums = pickAlbums(frequent, random, liked)
        if (albums.isEmpty()) return _day.value
        val turns = Semaphore(AT_ONCE)
        val made = coroutineScope {
            albums.map { a -> async { turns.withPermit { runCatching { make(api, a, size, skipFactor) }.getOrNull() } } }.awaitAll()
        }.filterNotNull()
        if (made.isEmpty()) throw IllegalStateException("Couldn't make today's Daily Mixes.")
        if (file != forFile) return null
        val before = _day.value
        val d = Day(today(), made, before?.takeIf { it.date == today() }?.others.orEmpty())
        save(d)
        d
    }

    /** A mix from [album]: one of its songs, then [size] songs that sound like it (see SongRadio). */
    suspend fun make(api: SubsonicClient, album: Album, size: Int, skipFactor: Double? = null): Saved {
        // Songs you skipped in this artist's mix before: less likely the more you skipped them.
        val mix = SkipMemory.mixKey(album)
        val forAccount = account
        val skipsOf = { id: String -> SkipMemory.count(forAccount, mix, id) }
        val albumSongs = Blocklist.allowed(api.album(album.id).songs)
        val first = (if (skipFactor != null) SkipMemory.pickFirst(albumSongs, skipsOf, skipFactor) else albumSongs.randomOrNull())
            ?: throw IllegalStateException("This album has no songs to start a mix from.")
        if (skipFactor == null) {
            val similar = SongRadio.picks(api, first, size).songs
            return Saved(album, (listOf(first) + similar).distinctBy { it.id })
        }
        // A few more than needed, so thinning out skipped songs still leaves a full mix.
        val similar = SongRadio.picks(api, first, size + size / 2).songs
        val kept = SkipMemory.thin(similar, skipsOf, skipFactor).take(size)
        return Saved(album, (listOf(first) + kept).distinctBy { it.id })
    }

    /**
     * Albums for the day's mixes, one per artist: most played first, then from what you said you
     * listen to ([liked]: your favourite artists and picked genres), then random ones. What you
     * picked always gets [LIKED_SLOTS] mixes (more when there are few plays yet, as on a new account).
     */
    fun pickAlbums(frequent: List<Album>, random: List<Album>, liked: List<Album> = emptyList()): List<Album> {
        val plays = frequent.distinctBy { it.id }.distinctBy(::artistOf)
        val picks = liked.distinctBy { it.id }.distinctBy(::artistOf)
        val first = plays.take(COUNT - minOf(LIKED_SLOTS, picks.size))
        return (first + picks + plays + random).distinctBy { it.id }.distinctBy(::artistOf).take(COUNT)
    }

    /**
     * Albums from what you listen to: one of each of a few of your favourite artists (on the server,
     * so every phone knows them) and one from each of a few of your [genres]. Different ones each day.
     */
    suspend fun likedAlbums(api: SubsonicClient, genres: List<String>): List<Album> = coroutineScope {
        val artists = runCatching { api.starred().artists }.getOrDefault(emptyList()).shuffled().take(COUNT)
        val fromArtists = artists.map { a -> async { runCatching { api.artist(a.id).albums.randomOrNull() }.getOrNull() } }
        val fromGenres = genres.shuffled().take(COUNT).map { g -> async { runCatching { api.albumsByGenre(g, 30).randomOrNull() }.getOrNull() } }
        takeTurns(fromArtists.awaitAll().filterNotNull(), fromGenres.awaitAll().filterNotNull())
    }

    /** [a] and [b] taking turns: a1, b1, a2, b2, … */
    fun <T> takeTurns(a: List<T>, b: List<T>): List<T> =
        (0 until maxOf(a.size, b.size)).flatMap { i -> listOfNotNull(a.getOrNull(i), b.getOrNull(i)) }

    private fun artistOf(a: Album): String = a.artistId ?: a.artist.lowercase()

    /** Which artist a mix from [album] is (one Daily Mix per artist). */
    fun artistKey(album: Album): String = artistOf(album)

    /**
     * The order to cache the mixes' songs in: the first song of every mix, then the second of
     * every mix, and so on, so every mix starts instantly even when only some of it fits.
     */
    fun cacheOrder(mixes: List<List<Song>>): List<Song> {
        val seen = HashSet<String>()
        val out = ArrayList<Song>()
        val longest = mixes.maxOfOrNull { it.size } ?: 0
        for (i in 0 until longest) {
            for (m in mixes) {
                val s = m.getOrNull(i) ?: continue
                if (seen.add(s.id)) out += s
            }
        }
        return out
    }

    /** Roughly how much room [song] takes at [kbps] (0 = the original file). */
    fun estimateBytes(song: Song, kbps: Int): Long = when {
        kbps > 0 -> song.duration.toLong() * kbps * 125
        song.size > 0 -> song.size
        else -> song.duration.toLong() * song.bitRate.coerceAtLeast(320) * 125
    }

    private fun save(d: Day) {
        val f = file ?: return
        _day.value = d
        io.launch { runCatching { f.writeText(toJson(d)) } }
    }

    fun toJson(d: Day): String {
        fun list(mixes: List<Saved>) = JSONArray().apply {
            mixes.forEach { m ->
                put(
                    JSONObject()
                        .put("album", SongJson.of(m.album))
                        .put("songs", JSONArray().apply { m.songs.forEach { put(SongJson.of(it)) } }),
                )
            }
        }
        return JSONObject().put("date", d.date).put("home", list(d.home)).put("others", list(d.others)).toString()
    }

    fun fromJson(json: String): Day? {
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return null
        fun list(a: JSONArray?): List<Saved> = (0 until (a?.length() ?: 0)).mapNotNull { i ->
            val m = a!!.optJSONObject(i) ?: return@mapNotNull null
            val album = m.optJSONObject("album")?.let(SongJson::album) ?: return@mapNotNull null
            val songsJson = m.optJSONArray("songs") ?: JSONArray()
            val songs = (0 until songsJson.length()).mapNotNull { j -> songsJson.optJSONObject(j)?.let(SongJson::song) }
            if (songs.isEmpty()) null else Saved(album, songs)
        }
        val date = o.optString("date").ifEmpty { return null }
        return Day(date, list(o.optJSONArray("home")), list(o.optJSONArray("others")))
    }
}
