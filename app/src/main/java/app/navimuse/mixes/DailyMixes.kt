package app.navimuse.mixes

import android.content.Context
import app.navimuse.data.Blocklist
import app.navimuse.net.Album
import app.navimuse.net.AlbumListType
import app.navimuse.net.Song
import app.navimuse.net.SongJson
import app.navimuse.net.Starred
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
 * Daily Mixes, made the way Spotify makes them: your artists in groups that sound alike (or play
 * the same kind of music), one mix per group, so a wide taste gets more mixes (up to six) and a
 * narrow one fewer. Each mix is songs you know (the ones you play most, and your favourites) with
 * new ones that fit them in between, and part of it stays from one day to the next. Made once a
 * day and kept on the phone, so they open at once, stay the same all day and still open offline.
 * A mix made from an album's page is kept for the day too. Each account has its own, kept apart.
 *
 * [DailyMixCache] keeps their songs in the phone's cache; [SkipMemory] and [HiddenInMixes] keep
 * what you skipped and hid in each mix.
 */
object DailyMixes {
    /** Mixes kept for what you picked (your artists and genres), even with plenty of plays. */
    const val LIKED_SLOTS = 2

    /** How many Daily Mixes Home shows, at most. */
    const val COUNT = 6

    /** Albums of a mix's artists its songs you know come from (most played first). */
    private const val KNOWN_ALBUMS = 5

    /** Songs the new ones in a mix grow from (each from a different artist, when it can). */
    private const val SEEDS = 3

    /** Artists whose radio is asked for to tell which ones sound alike (the most played ones). */
    private const val SOUND_LOOKUPS = 20

    /** Of an artist's radio, the songs that count for who sounds like them (the closest ones). */
    private const val SOUND_SONGS = 25

    /** Album mixes made from album pages that are kept for the day, at most. */
    private const val OTHERS = 20

    /** One of a mix's artists. */
    data class MixArtist(val key: String, val id: String?, val name: String)

    /**
     * A Daily Mix: its [album] (its cover; the most played album of its main artist) and its
     * [songs]. Home's mixes also carry what they're made of: their [artists] (most played first),
     * the [albums] their songs you know come from and their genre ([label]). [key] says which mix
     * it is from day to day (its skips and hidden songs); a mix made from an album's page has none.
     */
    data class Saved(
        val album: Album,
        val songs: List<Song>,
        val key: String = "",
        val artists: List<MixArtist> = emptyList(),
        val albums: List<String> = emptyList(),
        val label: String? = null,
    ) {
        /** What its songs carry in the queue, so skips and hides are remembered for it. */
        val mixKey: String get() = key.ifEmpty { SkipMemory.mixKey(album) }
    }

    /**
     * How the day's mixes are made (Settings → Daily Mixes): [size] songs each; [genres] you
     * picked; skipped songs [skipFactor] as likely (null: skips aren't learnt from); artists that
     * sound alike [together] in one mix (off: one artist per mix, always six); [familiar] percent
     * songs you know; [change] percent of each mix new each day.
     */
    data class Options(
        val size: Int,
        val genres: List<String> = emptyList(),
        val skipFactor: Double? = null,
        val together: Boolean = true,
        val familiar: Int = 60,
        val change: Int = 50,
    ) {
        companion object {
            /** The options [settings] say, with the [genres] the account picked. */
            fun of(settings: app.navimuse.data.Settings, genres: List<String>) = Options(
                size = settings.mixSize,
                genres = genres,
                skipFactor = if (settings.skipLearning) SkipMemory.factor(settings.skipStrength) else null,
                together = settings.mixGroups,
                familiar = settings.mixFamiliar,
                change = settings.mixChange,
            )
        }
    }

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
     * Makes today's mixes, unless they're made already (or [force]: made again, from scratch).
     * Returns the day's mixes, or null when there's nothing to show yet. Errors (no connection)
     * are thrown; the older mixes stay.
     */
    suspend fun refresh(api: SubsonicClient, options: Options, force: Boolean = false): Day? = lock.withLock {
        // An account just switched to: its kept mixes first, so they aren't made again over them.
        settle()
        if (!force && madeToday()) return _day.value
        // Made for whoever is signed in now; if that changes meanwhile, they aren't kept.
        val forFile = file ?: return null
        val forAccount = account
        val frequent = api.albumList(AlbumListType.FREQUENT, if (options.together) 60 else 30)
        val starred = runCatching { api.starred() }.getOrNull()
        val liked = runCatching { likedAlbums(api, options.genres, starred) }.getOrDefault(emptyList())
        val plans = if (options.together) {
            groupPlans(api, frequent, liked)
        } else {
            val random = if ((frequent + liked).distinctBy(::artistOf).size < COUNT) api.albumList(AlbumListType.RANDOM, 30) else emptyList()
            pickAlbums(frequent, random, liked).map { albumPlan(it, frequent) }
        }
        if (plans.isEmpty()) return _day.value
        // Yesterday's mixes: each of today's keeps part of the one it carries on from.
        val before = _day.value
        val yesterday = if (force || before == null || before.date == today()) emptyList() else before.home
        val turns = Semaphore(AT_ONCE)
        val favourites = starred?.songs.orEmpty()
        val made = coroutineScope {
            carryOn(plans, yesterday).map { (plan, old) ->
                async { turns.withPermit { runCatching { build(api, plan, options, favourites, old, forAccount) }.getOrNull() } }
            }.awaitAll()
        }.filterNotNull()
        if (made.isEmpty()) throw IllegalStateException("Couldn't make today's Daily Mixes.")
        if (file != forFile) return null
        val d = Day(today(), made, before?.takeIf { it.date == today() }?.others.orEmpty())
        save(d)
        d
    }

    /** Today's mixes as groups of artists that sound alike, most played first (see TasteGroups). */
    private suspend fun groupPlans(api: SubsonicClient, frequent: List<Album>, liked: List<Album>): List<Saved> {
        var tastes = TasteGroups.tastes(frequent, liked).take(TasteGroups.TOP_ARTISTS)
        // Nothing played or picked yet: some of the library, to start with.
        if (tastes.isEmpty()) tastes = TasteGroups.tastes(api.albumList(AlbumListType.RANDOM, 30)).take(TasteGroups.TOP_ARTISTS)
        val turns = Semaphore(AT_ONCE)
        val sounds = coroutineScope {
            tastes.take(SOUND_LOOKUPS).filter { it.id != null }.map { t ->
                async {
                    turns.withPermit {
                        val radio = runCatching { api.similarSongsByArtist(t.id!!, SOUND_SONGS) }.getOrDefault(emptyList())
                        t.key to radio.map(::artistOfSong).filter { it != t.key }.toSet()
                    }
                }
            }.awaitAll().toMap()
        }
        return TasteGroups.pick(TasteGroups.group(tastes, sounds)).map { g ->
            Saved(
                album = g.lead.albums.first(),
                songs = emptyList(),
                key = SkipMemory.mixKeyOf(g.lead.key),
                artists = g.artists.map { MixArtist(it.key, it.id, it.name) },
                albums = TasteGroups.takeTurns(g.artists.map { it.albums }).take(KNOWN_ALBUMS).map { it.id },
                label = g.label,
            )
        }
    }

    /** A mix of one artist, from [album] (Settings → Daily Mixes → Group artists off). */
    private fun albumPlan(album: Album, frequent: List<Album>): Saved {
        val key = artistOf(album)
        val more = frequent.filter { artistOf(it) == key && it.id != album.id }.take(KNOWN_ALBUMS - 1)
        return Saved(
            album = album,
            songs = emptyList(),
            key = SkipMemory.mixKey(album),
            artists = listOf(MixArtist(key, album.artistId, album.artist)),
            albums = listOf(album.id) + more.map { it.id },
            label = album.genre,
        )
    }

    /**
     * Each of today's [plans] with the mix from [yesterday] it carries on from (the same main
     * artist, or most of the same artists), taking its key, so its skips and hidden songs follow.
     */
    fun carryOn(plans: List<Saved>, yesterday: List<Saved>): List<Pair<Saved, Saved?>> {
        val left = yesterday.toMutableList()
        val same = plans.map { p -> left.firstOrNull { it.mixKey == p.key }?.also { left.remove(it) } }
        val used = HashSet<String>()
        return plans.mapIndexed { i, p ->
            val old = same[i] ?: left.maxByOrNull { overlap(p, it) }?.takeIf { overlap(p, it) >= 0.34 }?.also { left.remove(it) }
            var key = old?.mixKey ?: p.key
            var n = 2
            while (!used.add(key)) key = "${old?.mixKey ?: p.key}~${n++}"
            p.copy(key = key) to old
        }
    }

    /** How much of the same artists two mixes have (0 to 1). */
    private fun overlap(a: Saved, b: Saved): Double {
        fun keys(m: Saved) = m.artists.map { it.key }.ifEmpty { listOf(artistOf(m.album)) }.toSet()
        val x = keys(a)
        val y = keys(b)
        val all = (x + y).size
        return if (all == 0) 0.0 else (x intersect y).size.toDouble() / all
    }

    /**
     * Makes the songs of [plan]: songs you know from its albums and your [favourites] by its
     * artists (the more you play one, the likelier), and new songs that sound like them, spread
     * between ([Options.familiar]). Part of yesterday's mix ([old]) stays ([Options.change]).
     * Songs you hid from it never come back; songs you skip in it come back less.
     */
    suspend fun build(
        api: SubsonicClient,
        plan: Saved,
        options: Options,
        favourites: List<Song>,
        old: Saved? = null,
        forAccount: String = account,
    ): Saved {
        val key = plan.mixKey
        val hidden = HiddenInMixes.hiddenIn(forAccount, key)
        val factor = options.skipFactor
        val chance = { id: String -> if (factor == null) 1.0 else SkipMemory.keepChance(SkipMemory.count(forAccount, key, id), factor) }
        fun allowed(songs: List<Song>) = Blocklist.allowed(songs).filter { it.id !in hidden }
        fun thin(songs: List<Song>) = if (factor == null) songs else songs.filter { kotlin.random.Random.nextDouble() < chance(it.id) }

        // Songs you know: the ones you play from its albums, and your favourites by its artists.
        val albumSongs = plan.albums.ifEmpty { listOf(plan.album.id) }.flatMap { id -> runCatching { api.album(id).songs }.getOrDefault(emptyList()) }
        val artistKeys = plan.artists.map { it.key }.toSet()
        val names = plan.artists.map { it.name.lowercase() }.toSet()
        val faves = favourites.filter { artistOfSong(it) in artistKeys || it.artist.lowercase() in names }
        val faveIds = faves.map { it.id }.toSet()
        val known = allowed(MixBlend.known(albumSongs, faves))
        val knownIds = known.map { it.id }.toSet()

        val (wantKnown, wantNew) = MixBlend.counts(options.size, options.familiar)
        // The kinds of music its artists make: a new song of another kind doesn't get in.
        val genres = albumSongs.map { it.genre }.distinct() + plan.label
        fun fits(s: Song) = s.id in knownIds || artistOfSong(s) in artistKeys || !TasteGroups.clashes(s.genre, genres)
        // Part of yesterday's mix stays.
        val kept = if (old == null) emptyList() else MixBlend.keep(thin(allowed(old.songs)).filter(::fits), MixBlend.keepCount(options.size, options.change))
        val keptIds = kept.map { it.id }.toSet()
        val keptKnown = kept.filter { it.id in knownIds }
        val keptNew = kept.filter { it.id !in knownIds }

        val weight = { s: Song -> MixBlend.weight(s, s.id in faveIds) * chance(s.id) }
        val knownLeft = known.filter { it.id !in keptIds }
        val pickKnown = MixBlend.sample(knownLeft, wantKnown - keptKnown.size, weight).toMutableList()

        // New songs: ones that sound like songs you know in it, from different artists.
        val needNew = (wantNew - keptNew.size).coerceAtLeast(0) + (wantKnown - keptKnown.size - pickKnown.size).coerceAtLeast(0)
        val seeds = (pickKnown + keptKnown + known).distinctBy(::artistOfSong).take(SEEDS)
            .ifEmpty { listOfNotNull(albumSongs.randomOrNull()) }
        val pickNew = if (needNew <= 0 || seeds.isEmpty()) {
            emptyList()
        } else {
            val each = (needNew * 3 / 2) / seeds.size + 5
            val skip = knownIds + keptIds
            val radios = seeds.map { seed -> runCatching { SongRadio.picks(api, seed, each, skip, anything = false).songs.filter(::fits) }.getOrDefault(emptyList()) }
            thin(allowed(TasteGroups.takeTurns(radios).distinctBy { it.id })).take(needNew)
        }
        // Too few new ones: more you know instead.
        val short = needNew - pickNew.size
        if (short > 0) {
            val taken = (pickKnown.map { it.id } + keptIds).toSet()
            pickKnown += MixBlend.sample(knownLeft.filter { it.id !in taken }, short, weight)
        }
        val songs = MixBlend.blend((keptKnown + pickKnown).shuffled(), (keptNew + pickNew).shuffled()).take(options.size)
        if (songs.isEmpty()) throw IllegalStateException("No songs came back for this mix.")
        return plan.copy(songs = songs)
    }

    /** [saved] (one of Home's mixes) made again with all new songs: its page's New mix. */
    suspend fun remake(api: SubsonicClient, saved: Saved, options: Options): Saved {
        val favourites = runCatching { api.starred().songs }.getOrDefault(emptyList())
        return build(api, saved, options.copy(change = 100), favourites)
    }

    /** A mix from [album] (its page's Daily Mix): one of its songs, then [size] songs that sound like it (see SongRadio). */
    suspend fun make(api: SubsonicClient, album: Album, size: Int, skipFactor: Double? = null): Saved {
        // Songs you skipped in this artist's mix before: less likely the more you skipped them.
        val mix = SkipMemory.mixKey(album)
        val forAccount = account
        val skipsOf = { id: String -> SkipMemory.count(forAccount, mix, id) }
        val hidden = HiddenInMixes.hiddenIn(forAccount, mix)
        val albumSongs = Blocklist.allowed(api.album(album.id).songs).filter { it.id !in hidden }
        val first = (if (skipFactor != null) SkipMemory.pickFirst(albumSongs, skipsOf, skipFactor) else albumSongs.randomOrNull())
            ?: throw IllegalStateException("This album has no songs to start a mix from.")
        // A few more than needed, so thinning out skipped and hidden songs still leaves a full mix.
        val similar = SongRadio.picks(api, first, size + size / 2, anything = false).songs.filter { it.id !in hidden }
        val kept = (if (skipFactor != null) SkipMemory.thin(similar, skipsOf, skipFactor) else similar).take(size)
        return Saved(album, (listOf(first) + kept).distinctBy { it.id })
    }

    /** "HARDY, Morgan Wallen, Luke Combs and more", for one of Home's mixes; null for others. */
    fun artistLine(saved: Saved): String? {
        if (saved.artists.isEmpty()) return null
        return saved.artists.take(3).joinToString(", ") { it.name } + " and more"
    }

    /**
     * Takes [songId] out of today's mixes known as [mix] (you hid it). Returns where it was in
     * the first one, to put it back on Undo.
     */
    fun drop(mix: String, songId: String): Int? {
        val d = _day.value ?: return null
        val (changed, at) = dropIn(d, mix, songId)
        if (changed != d) save(changed)
        return at
    }

    /** [day] without [songId] in its mixes known as [mix], and where it was in the first one. */
    fun dropIn(day: Day, mix: String, songId: String): Pair<Day, Int?> {
        var at: Int? = null
        fun out(list: List<Saved>) = list.map { m ->
            val i = m.songs.indexOfFirst { it.id == songId }
            // A mix is never left empty.
            if (m.mixKey != mix || i < 0 || m.songs.size <= 1) return@map m
            if (at == null) at = i
            m.copy(songs = m.songs.filterNot { it.id == songId })
        }
        return day.copy(home = out(day.home), others = out(day.others)) to at
    }

    /** Puts [song] back into today's mix known as [mix], at [index] (Undo). */
    fun restore(mix: String, song: Song, index: Int) {
        val d = _day.value ?: return
        val changed = restoreIn(d, mix, song, index)
        if (changed != d) save(changed)
    }

    /** [day] with [song] back in its mixes known as [mix], at [index]. */
    fun restoreIn(day: Day, mix: String, song: Song, index: Int): Day {
        fun back(list: List<Saved>) = list.map { m ->
            if (m.mixKey != mix || m.songs.any { it.id == song.id }) return@map m
            m.copy(songs = m.songs.toMutableList().apply { add(index.coerceIn(0, size), song) })
        }
        return day.copy(home = back(day.home), others = back(day.others))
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
    suspend fun likedAlbums(api: SubsonicClient, genres: List<String>, starred: Starred? = null): List<Album> = coroutineScope {
        val artists = (starred?.artists ?: runCatching { api.starred().artists }.getOrDefault(emptyList())).shuffled().take(COUNT)
        val fromArtists = artists.map { a -> async { runCatching { api.artist(a.id).albums.randomOrNull() }.getOrNull() } }
        val fromGenres = genres.shuffled().take(COUNT).map { g -> async { runCatching { api.albumsByGenre(g, 30).randomOrNull() }.getOrNull() } }
        takeTurns(fromArtists.awaitAll().filterNotNull(), fromGenres.awaitAll().filterNotNull())
    }

    /** [a] and [b] taking turns: a1, b1, a2, b2, … */
    fun <T> takeTurns(a: List<T>, b: List<T>): List<T> =
        (0 until maxOf(a.size, b.size)).flatMap { i -> listOfNotNull(a.getOrNull(i), b.getOrNull(i)) }

    private fun artistOf(a: Album): String = TasteGroups.artistKey(a)

    private fun artistOfSong(s: Song): String = s.artistId ?: s.artist.lowercase()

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
                        .put("songs", JSONArray().apply { m.songs.forEach { put(SongJson.of(it)) } })
                        .put("key", m.key)
                        .put(
                            "artists",
                            JSONArray().apply {
                                m.artists.forEach { a -> put(JSONObject().put("key", a.key).put("id", a.id ?: "").put("name", a.name)) }
                            },
                        )
                        .put("albums", JSONArray(m.albums))
                        .put("label", m.label ?: ""),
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
            val artistsJson = m.optJSONArray("artists") ?: JSONArray()
            val artists = (0 until artistsJson.length()).mapNotNull { j ->
                val a = artistsJson.optJSONObject(j) ?: return@mapNotNull null
                val key = a.optString("key").ifEmpty { return@mapNotNull null }
                MixArtist(key, a.optString("id").ifEmpty { null }, a.optString("name"))
            }
            val albumsJson = m.optJSONArray("albums") ?: JSONArray()
            val albums = (0 until albumsJson.length()).mapNotNull { j -> albumsJson.optString(j).ifEmpty { null } }
            if (songs.isEmpty()) {
                null
            } else {
                Saved(album, songs, m.optString("key"), artists, albums, m.optString("label").ifEmpty { null })
            }
        }
        val date = o.optString("date").ifEmpty { return null }
        return Day(date, list(o.optJSONArray("home")), list(o.optJSONArray("others")))
    }
}
