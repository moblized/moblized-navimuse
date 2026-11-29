package app.navimuse.wear

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.navimuse.watchlink.WatchProtocol
import app.navimuse.watchlink.WatchProtocol.Now
import com.google.android.gms.wearable.Asset
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMap
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.PutDataRequest
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What's playing on the phone, as the watch shows it. */
data class NowPlaying(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val playing: Boolean,
    val starred: Boolean,
    val hasNext: Boolean,
    val durationMs: Long,
    val positionMs: Long,
    /** The phone's clock when [positionMs] was read. */
    val at: Long,
    val art: ImageBitmap? = null,
) {
    /** How far into the song, 0 to 1, at [now] (it moves on while playing). */
    fun progressAt(now: Long): Float {
        if (durationMs <= 0) return 0f
        val position = if (playing) positionMs + (now - at).coerceAtLeast(0) else positionMs
        return (position.toFloat() / durationMs).coerceIn(0f, 1f)
    }
}

/** Whether the phone with NaviMuse can be reached. */
enum class Phone { LOOKING, FOUND, MISSING }

/**
 * The watch's side of NaviMuse: finds the phone with NaviMuse, sends it commands and asks it for
 * lists (see WatchProtocol), and keeps [now] in step with what the phone is playing.
 */
class PhoneLink(private val context: Context) : DataClient.OnDataChangedListener, MessageClient.OnMessageReceivedListener {
    private val data = Wearable.getDataClient(context)
    private val messages = Wearable.getMessageClient(context)
    private val capabilities = Wearable.getCapabilityClient(context)
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _now = MutableStateFlow<NowPlaying?>(null)
    val now: StateFlow<NowPlaying?> = _now.asStateFlow()

    private val _phone = MutableStateFlow(Phone.LOOKING)
    val phone: StateFlow<Phone> = _phone.asStateFlow()

    /** Lists asked for and not answered yet, by what was asked. */
    private val waiting = HashMap<String, CompletableDeferred<WatchProtocol.ListAnswer>>()

    /** The cover shown, and the song it's for (not decoded again on every update). */
    private var artFor: String? = null
    private var art: ImageBitmap? = null

    /** While the watch app is on screen. */
    fun start() {
        scope.cancel()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        data.addListener(this)
        messages.addListener(this)
        scope.launch {
            // What the phone sent last, straight away, while the phone is asked for news.
            runCatching {
                val uri = Uri.Builder().scheme(PutDataRequest.WEAR_URI_SCHEME).path(WatchProtocol.NOW).build()
                val items = data.getDataItems(uri).await()
                val map = items.firstOrNull()?.let { DataMapItem.fromDataItem(it.freeze()).dataMap }
                items.release()
                if (map != null) show(map)
            }
            send(WatchProtocol.Command.HELLO)
        }
    }

    fun stop() {
        data.removeListener(this)
        messages.removeListener(this)
        scope.cancel()
    }

    override fun onDataChanged(events: DataEventBuffer) {
        val maps = events.filter { it.type == DataEvent.TYPE_CHANGED && it.dataItem.uri.path == WatchProtocol.NOW }
            .map { DataMapItem.fromDataItem(it.dataItem.freeze()).dataMap }
        maps.lastOrNull()?.let { map -> scope.launch { show(map) } }
    }

    private suspend fun show(map: DataMap) {
        _phone.value = Phone.FOUND
        if (map.getBoolean(Now.EMPTY, false)) {
            _now.value = null
            return
        }
        val id = map.getString(Now.ID) ?: return
        val asset = map.getAsset(Now.ART)
        if (artFor != id || (art == null && asset != null)) {
            art = asset?.let { decode(it) }
            artFor = id
        }
        _now.value = NowPlaying(
            id = id,
            title = map.getString(Now.TITLE).orEmpty(),
            artist = map.getString(Now.ARTIST).orEmpty(),
            album = map.getString(Now.ALBUM).orEmpty(),
            playing = map.getBoolean(Now.PLAYING, false),
            starred = map.getBoolean(Now.STARRED, false),
            hasNext = map.getBoolean(Now.HAS_NEXT, false),
            durationMs = map.getLong(Now.DURATION_MS, 0),
            positionMs = map.getLong(Now.POSITION_MS, 0),
            at = map.getLong(Now.AT, System.currentTimeMillis()),
            art = art,
        )
    }

    private suspend fun decode(asset: Asset): ImageBitmap? = runCatching {
        val fd = data.getFdForAsset(asset).await()
        withContext(Dispatchers.IO) { fd.inputStream.use { BitmapFactory.decodeStream(it) } }?.asImageBitmap()
    }.getOrNull()

    /** The phone with NaviMuse: the nearby one if there are several. */
    private suspend fun phoneNode(): String? {
        val nodes = runCatching {
            capabilities.getCapability(WatchProtocol.PHONE_CAPABILITY, CapabilityClient.FILTER_REACHABLE).await().nodes
        }.getOrDefault(emptySet())
        val node = nodes.firstOrNull { it.isNearby } ?: nodes.firstOrNull()
        _phone.value = if (node == null) Phone.MISSING else Phone.FOUND
        return node?.id
    }

    /** Sends a command (see WatchProtocol.Command); false when the phone can't be reached. */
    suspend fun send(command: String): Boolean {
        val node = phoneNode() ?: return false
        return try {
            messages.sendMessage(node, WatchProtocol.COMMAND, command.toByteArray(Charsets.UTF_8)).await()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _phone.value = Phone.MISSING
            false
        }
    }

    /** Fire and forget, for buttons. */
    fun tap(command: String) {
        scope.launch { send(command) }
    }

    /** A list from the phone (see WatchProtocol.Lists). */
    suspend fun list(what: String): WatchProtocol.ListAnswer {
        val node = phoneNode() ?: return WatchProtocol.ListAnswer(what, emptyList(), CANT_REACH)
        val answer = CompletableDeferred<WatchProtocol.ListAnswer>()
        synchronized(waiting) { waiting[what] = answer }
        try {
            messages.sendMessage(node, WatchProtocol.ASK, what.toByteArray(Charsets.UTF_8)).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return WatchProtocol.ListAnswer(what, emptyList(), CANT_REACH)
        }
        return withTimeoutOrNull(ANSWER_MS) { answer.await() }
            ?: WatchProtocol.ListAnswer(what, emptyList(), "Your phone didn't answer. Open NaviMuse on it, then try again.")
    }

    override fun onMessageReceived(event: MessageEvent) {
        if (event.path != WatchProtocol.LIST) return
        val answer = WatchProtocol.decodeList(event.data) ?: return
        synchronized(waiting) { waiting.remove(answer.what) }?.complete(answer)
    }

    companion object {
        private const val ANSWER_MS = 15_000L
        const val CANT_REACH = "Can't reach your phone. Check it's nearby with Bluetooth on."
    }
}
