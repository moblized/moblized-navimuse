package app.navimuse.mixes

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheWriter
import app.navimuse.NaviMuseApp
import app.navimuse.downloads.Downloads
import app.navimuse.net.CoverPrefetch
import app.navimuse.playback.AudioCache
import app.navimuse.playback.PlaybackService
import app.navimuse.playback.Streaming
import app.navimuse.playback.streamKey
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Keeps today's Daily Mixes in the phone's cache (Settings → Downloads → Cache Daily Mixes), so
 * they start instantly and play without a connection: the first song of every mix, then the
 * second, and so on, until they fill half the cache. On Wi-Fi only, unless caching on mobile data
 * is on. Downloaded songs and songs already cached are skipped. The cache's usual rules apply:
 * when it's full, the songs played longest ago make room.
 *
 * Their covers come first (they're small), so the mixes look right offline too. The songs wait
 * while music is playing, so what you're listening to (and the app) never has to share
 * the connection with it; the early-morning run usually does it all before you're up.
 */
@OptIn(UnstableApi::class)
object DailyMixCache {
    private val running = AtomicBoolean(false)

    /** Each account's mixes are their own: done for one isn't done for another. */
    private fun doneKey(day: DailyMixes.Day) = "${DailyMixes.account}|${day.date}"

    /** The day whose mixes are all cached (as much as fits), so there's nothing to do until tomorrow. */
    @Volatile private var doneFor: String? = null

    /** How long to wait between looks while music is playing. */
    private const val WAIT_MS = 15_000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Whether caching may run now (the settings allow it, and the network). */
    fun allowed(app: NaviMuseApp): Boolean {
        val s = app.settings.value
        return s.autoCache && s.cacheDailyMixes && (Streaming.unmetered(app) || s.cacheAheadMobile)
    }

    /** Caches [day]'s mixes in the background (it keeps going if you leave the app). */
    fun start(app: NaviMuseApp, day: DailyMixes.Day) {
        if (doneFor == doneKey(day) || running.get() || !allowed(app)) return
        scope.launch { cache(app, day) }
    }

    /** Caches [day]'s mixes; returns how many songs it cached. Only one run at a time. */
    suspend fun cache(app: NaviMuseApp, day: DailyMixes.Day): Int {
        if (!allowed(app) || !running.compareAndSet(false, true)) return 0
        try {
            return withContext(Dispatchers.IO) { fill(app, day) }
        } finally {
            running.set(false)
        }
    }

    private suspend fun fill(app: NaviMuseApp, day: DailyMixes.Day): Int {
        val api = app.api() ?: return 0
        // Covers as the rows (300 px) and the mix's own card and page (600 and 900 px) ask for them.
        val songArt = day.home.flatMap { m -> m.songs.mapNotNull { api.coverUrl(it.coverArt, 300) } }
        val mixArt = day.home.flatMap { m -> listOf(300, 600, 900).mapNotNull { px -> api.coverUrl(m.album.coverArt, px) } }
        CoverPrefetch.fetch(app, mixArt + songArt)
        val budget = AudioCache.limitBytes(app.settings.value.cacheLimitMb) / 2
        var used = 0L
        var cached = 0
        var finished = true
        for (song in DailyMixes.cacheOrder(day.home.map { it.songs })) {
            currentCoroutineContext().ensureActive()
            while (PlaybackService.playing && allowed(app)) delay(WAIT_MS)
            if (!allowed(app)) {
                finished = false
                break
            }
            val kbps = app.bitrateFor(song)
            val key = streamKey(song.id, kbps)
            // On the phone already, as a download.
            if (Downloads.isKey(key)) continue
            used += DailyMixes.estimateBytes(song, kbps)
            if (used > budget) break
            // Cached whole already: nothing to do (and no need to bother the cache).
            if (AudioCache.wholeCopyKbps(song.id, kbps) == kbps) continue
            val spec = DataSpec.Builder().setUri(api.streamUrl(song.id, kbps)).setKey(key).build()
            // Parts already cached are skipped; a song that fails just isn't cached.
            val ok = runCatching { CacheWriter(Streaming.streamCache(app).createDataSource(), spec, null, null).cache() }.isSuccess
            if (ok) cached++ else finished = false
        }
        if (finished) doneFor = doneKey(day)
        return cached
    }
}
