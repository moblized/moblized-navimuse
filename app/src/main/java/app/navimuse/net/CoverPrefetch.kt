package app.navimuse.net

import android.content.Context
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Fetches album art ahead into the phone's image cache, so it's there when you scroll to it (and
 * offline). Covers already on the phone cost nothing; the rest come a few at a time, in order,
 * so the ones on screen aren't kept waiting.
 */
object CoverPrefetch {
    private const val AT_ONCE = 4

    suspend fun fetch(context: Context, urls: List<String>) {
        val loader = SingletonImageLoader.get(context)
        val turns = Semaphore(AT_ONCE)
        coroutineScope {
            urls.distinct().forEach { url ->
                launch {
                    turns.withPermit {
                        val request = ImageRequest.Builder(context)
                            .data(url)
                            // Only the file is wanted (the disk cache keeps it whole): a tiny
                            // picture is quick to make, and it stays out of the memory cache.
                            .size(8, 8)
                            .memoryCachePolicy(CachePolicy.DISABLED)
                            .build()
                        runCatching { loader.execute(request) }
                    }
                }
            }
        }
    }
}
