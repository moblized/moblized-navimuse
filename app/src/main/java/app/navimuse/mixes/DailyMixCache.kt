package app.navimuse.mixes

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheWriter
import app.navimuse.NaviMuseApp
import app.navimuse.downloads.Downloads
import app.navimuse.playback.AudioCache
import app.navimuse.playback.Streaming
import app.navimuse.playback.streamKey
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Keeps today's Daily Mixes in the phone's cache (Settings → Downloads → Cache Daily Mixes), so
 * they start instantly and play without a connection: the first song of every mix, then the
 * second, and so on, until they fill half the cache. On Wi-Fi only, unless caching on mobile data
 * is on. Downloaded songs and songs already cached are skipped. The cache's usual rules apply:
 * when it's full, the songs played longest ago make room.
 */
@OptIn(UnstableApi::class)
object DailyMixCache {
    private val running = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Whether caching may run now (the settings allow it, and the network). */
    fun allowed(app: NaviMuseApp): Boolean {
        val s = app.settings.value
        return s.autoCache && s.cacheDailyMixes && (Streaming.unmetered(app) || s.cacheAheadMobile)
    }

    /** Caches [day]'s mixes in the background (it keeps going if you leave the app). */
    fun start(app: NaviMuseApp, day: DailyMixes.Day) {
        if (!allowed(app)) return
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
        val budget = AudioCache.limitBytes(app.settings.value.cacheLimitMb) / 2
        var used = 0L
        var cached = 0
        for (song in DailyMixes.cacheOrder(day.home.map { it.songs })) {
            currentCoroutineContext().ensureActive()
            if (!allowed(app)) break
            val kbps = app.bitrateFor(song)
            val key = streamKey(song.id, kbps)
            // On the phone already, as a download.
            if (Downloads.isKey(key)) continue
            used += DailyMixes.estimateBytes(song, kbps)
            if (used > budget) break
            val spec = DataSpec.Builder().setUri(api.streamUrl(song.id, kbps)).setKey(key).build()
            // Parts already cached are skipped; a song that fails just isn't cached.
            val ok = runCatching { CacheWriter(Streaming.streamCache(app).createDataSource(), spec, null, null).cache() }.isSuccess
            if (ok) cached++
        }
        return cached
    }
}
