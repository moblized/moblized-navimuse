package app.navimuse.watch

import androidx.media3.common.Player
import app.navimuse.NaviMuseApp
import app.navimuse.net.Song
import app.navimuse.playback.toSong
import app.navimuse.watchlink.WatchProtocol
import app.navimuse.watchlink.WatchProtocol.Now
import com.google.android.gms.wearable.Asset
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import okhttp3.Request

/**
 * Keeps the watch app's "now playing" in sync with the player: the song, its cover, playing or
 * paused, favourite or not. Runs with the player service. Nothing is sent when no watch with
 * NaviMuse is paired.
 */
class WatchNowPlaying(private val app: NaviMuseApp, private val player: Player, private val starred: () -> Boolean) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var pending: Job? = null

    /** The cover sent last, and the song it's for (sent again with each update, not fetched again). */
    private var artFor: String? = null
    private var art: ByteArray? = null

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.containsAny(
                    Player.EVENT_MEDIA_ITEM_TRANSITION,
                    Player.EVENT_IS_PLAYING_CHANGED,
                    Player.EVENT_PLAY_WHEN_READY_CHANGED,
                    Player.EVENT_TIMELINE_CHANGED,
                    Player.EVENT_POSITION_DISCONTINUITY,
                )
            ) {
                publish()
            }
        }
    }

    fun start() {
        current = this
        player.addListener(listener)
        publish()
    }

    /** The player is going away: the watch shows nothing playing. */
    fun stop() {
        player.removeListener(listener)
        if (current === this) current = null
        scope.cancel()
        if (watchPaired == true) {
            val request = PutDataMapRequest.create(WatchProtocol.NOW).apply {
                dataMap.putBoolean(Now.EMPTY, true)
                dataMap.putLong(Now.AT, System.currentTimeMillis())
            }.asPutDataRequest().setUrgent()
            runCatching { Wearable.getDataClient(app).putDataItem(request) }
        }
    }

    /** Sends what's playing now (a moment later, so a burst of changes is one update). */
    fun publish() {
        pending?.cancel()
        pending = scope.launch {
            delay(150)
            if (!paired()) return@launch
            val song = player.currentMediaItem?.toSong()
            val cover = song?.let { coverOf(it) }
            val request = PutDataMapRequest.create(WatchProtocol.NOW).apply {
                val m = dataMap
                m.putLong(Now.AT, System.currentTimeMillis())
                if (song == null) {
                    m.putBoolean(Now.EMPTY, true)
                } else {
                    m.putString(Now.ID, song.id)
                    m.putString(Now.TITLE, song.title)
                    m.putString(Now.ARTIST, song.artist)
                    m.putString(Now.ALBUM, song.album)
                    m.putBoolean(Now.PLAYING, player.playWhenReady)
                    m.putBoolean(Now.STARRED, starred())
                    m.putBoolean(Now.HAS_NEXT, player.hasNextMediaItem())
                    m.putLong(Now.DURATION_MS, player.duration.coerceAtLeast(0))
                    m.putLong(Now.POSITION_MS, player.currentPosition.coerceAtLeast(0))
                    cover?.let { m.putAsset(Now.ART, Asset.createFromBytes(it)) }
                }
            }.asPutDataRequest().setUrgent()
            runCatching { Wearable.getDataClient(app).putDataItem(request).await() }
        }
    }

    /** [song]'s cover, small, for the watch (fetched once per song). */
    private suspend fun coverOf(song: Song): ByteArray? {
        if (artFor == song.id) return art
        val url = app.api()?.coverUrl(song.coverArt, COVER_PX)
        val bytes = if (url == null) {
            null
        } else {
            withContext(Dispatchers.IO) {
                runCatching {
                    app.http.newCall(Request.Builder().url(url).build()).execute().use { r -> if (r.isSuccessful) r.body?.bytes() else null }
                }.getOrNull()
            }
        }
        artFor = song.id
        art = bytes
        return bytes
    }

    /** Whether a watch with NaviMuse is paired (looked up now and then, not on every update). */
    private suspend fun paired(): Boolean {
        val now = System.currentTimeMillis()
        watchPaired?.let { if (now - checkedAt < CHECK_EVERY_MS) return it }
        val found = runCatching {
            Wearable.getCapabilityClient(app)
                .getCapability(WatchProtocol.WATCH_CAPABILITY, CapabilityClient.FILTER_ALL)
                .await()
                .nodes
                .isNotEmpty()
        }.getOrDefault(false)
        watchPaired = found
        checkedAt = now
        return found
    }

    companion object {
        private const val COVER_PX = 320
        private const val CHECK_EVERY_MS = 10 * 60_000L

        /** The one running with the player service, if it's running. */
        @Volatile
        private var current: WatchNowPlaying? = null

        @Volatile
        private var watchPaired: Boolean? = null
        private var checkedAt = 0L

        /** A watch just talked to the phone: it's paired, whatever the last look said. */
        fun watchSeen() {
            watchPaired = true
            checkedAt = System.currentTimeMillis()
        }

        /** Sends what's playing now, if the player service is running. */
        fun publishNow() {
            current?.publish()
        }
    }
}
