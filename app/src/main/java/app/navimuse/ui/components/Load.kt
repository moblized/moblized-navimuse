package app.navimuse.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import app.navimuse.ui.icons.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.navimuse.ui.friendly
import kotlinx.coroutines.CancellationException

sealed interface Load<out T> {
    data object Loading : Load<Nothing>
    data class Ok<T>(val value: T) : Load<T>
    data class Failed(val message: String) : Load<Nothing>
}

class Loaded<T>(val state: Load<T>, val retry: () -> Unit) {
    val value: T? get() = (state as? Load.Ok<T>)?.value
}

/**
 * Recent results of loads given a [rememberLoad] cache name, so going back to a page shows it at
 * once instead of loading again. Kept in memory for this session only, the most recent ones.
 */
object LoadCache {
    private const val MAX = 80

    /** A result this new is shown as it is; an older one is shown while a fresh one loads. */
    const val FRESH_MS = 5 * 60_000L

    class Entry(val value: Any?, val at: Long)

    private val map = object : LinkedHashMap<List<Any?>, Entry>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<List<Any?>, Entry>): Boolean = size > MAX
    }

    @Synchronized
    fun get(key: List<Any?>): Entry? = map[key]

    @Synchronized
    fun put(key: List<Any?>, value: Any?) {
        map[key] = Entry(value, System.currentTimeMillis())
    }

    /** Forgets everything (signing in to another server, say). */
    @Synchronized
    fun clear() = map.clear()
}

/**
 * Runs [block] when [keys] change and keeps its result; [Loaded.retry] runs it again.
 *
 * With a [cache] name (one per kind of page, so two kinds never share results), a result loaded
 * before shows at once when the page comes back: as it is if it's newer than [freshMs], or while
 * a fresh one loads. If that fresh load fails, the earlier result stays.
 */
@Composable
fun <T> rememberLoad(vararg keys: Any?, cache: String? = null, freshMs: Long = LoadCache.FRESH_MS, block: suspend () -> T): Loaded<T> {
    var attempt by remember { mutableIntStateOf(0) }
    val cacheKey = cache?.let { listOf<Any?>(it) + keys.toList() }
    @Suppress("UNCHECKED_CAST")
    val initial: Load<T> = cacheKey?.let { LoadCache.get(it) }?.let { Load.Ok(it.value as T) } ?: Load.Loading
    val state by produceState(initial, *keys, attempt) {
        // Try again: a fresh load, whatever was kept.
        val hit = if (attempt == 0) cacheKey?.let { LoadCache.get(it) } else null
        if (hit != null) {
            @Suppress("UNCHECKED_CAST")
            value = Load.Ok(hit.value as T)
            if (System.currentTimeMillis() - hit.at < freshMs) return@produceState
        } else {
            value = Load.Loading
        }
        try {
            val result = block()
            cacheKey?.let { LoadCache.put(it, result) }
            value = Load.Ok(result)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (hit == null) value = Load.Failed(friendly(e))
        }
    }
    return Loaded(state) { attempt++ }
}

/** Shows a spinner, an error with Retry, or [content]. */
@Composable
fun <T> LoadBox(loaded: Loaded<T>, modifier: Modifier = Modifier, content: @Composable (T) -> Unit) {
    when (val s = loaded.state) {
        is Load.Loading -> Box(modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        is Load.Failed -> ErrorBox(s.message, loaded.retry, modifier)
        is Load.Ok -> content(s.value)
    }
}

@Composable
fun ErrorBox(message: String, retry: (() -> Unit)?, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxWidth().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(Icons.Filled.Warning, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(32.dp))
        Text(message, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
        if (retry != null) {
            FilledTonalButton(onClick = retry) {
                Icon(Icons.Filled.Refresh, null, modifier = Modifier.size(18.dp))
                Text("  Try again")
            }
        }
    }
}

@Composable
fun EmptyBox(message: String, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) {
        Text(
            message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}
