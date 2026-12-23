package app.navimuse.playback

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import app.navimuse.data.Settings
import app.navimuse.net.Song
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** The arithmetic of fades: when songs crossfade, and how loud each is along the way. */
object Fade {
    const val MAX_CROSSFADE_SECONDS = 12
    const val MAX_PAUSE_FADE_MS = 2_000

    /** Skipping fades out for at most this long, so it stays quick. */
    const val MAX_SKIP_FADE_MS = 300

    /** How long before a crossfade the end of the song is made ready to carry on playing. */
    const val PREPARE_MS = 4_000L

    /**
     * At the hand-over, both copies of the song that's ending play together for this long (one
     * fading in as the other fades out), so there's no gap while the second one starts.
     */
    const val HANDOVER_MS = 120L

    /** Rising loudness (0 to 1) at [p] (0 to 1) of a crossfade. Equal power: no dip in the middle. */
    fun rising(p: Double): Float = sin(p.coerceIn(0.0, 1.0) * PI / 2).toFloat()

    /** Falling loudness (1 to 0) at [p] of a crossfade. */
    fun falling(p: Double): Float = cos(p.coerceIn(0.0, 1.0) * PI / 2).toFloat()

    /** Smooth start and end, for pausing and playing. */
    fun eased(p: Double): Float = ((1 - cos(p.coerceIn(0.0, 1.0) * PI)) / 2).toFloat()

    /** Where in a [durationMs] song a [seconds] crossfade starts. */
    fun startAt(durationMs: Long, seconds: Int): Long = durationMs - seconds * 1_000L

    /**
     * Whether [current] (playing, [durationMs] long) fades into [next]. Not with repeat one, not
     * for songs too short for it, not for Dolby Atmos or surround (passed through untouched), and
     * not between songs of the same album unless [albumsToo]: an album plays the way it was made.
     */
    fun crossfades(
        current: Song?,
        next: Song?,
        durationMs: Long,
        seconds: Int,
        albumsToo: Boolean,
        repeatOne: Boolean,
        untouched: (Song) -> Boolean = { Dolby.labelFor(it) != null },
    ): Boolean = when {
        seconds <= 0 || repeatOne || current == null || next == null -> false
        current.id == next.id -> false
        durationMs < seconds * 2_000L + PREPARE_MS -> false
        untouched(current) || untouched(next) -> false
        !albumsToo && sameAlbum(current, next) -> false
        else -> true
    }

    fun sameAlbum(a: Song, b: Song): Boolean = when {
        a.albumId != null || b.albumId != null -> a.albumId == b.albumId
        else -> a.album.isNotBlank() && a.album.equals(b.album, ignoreCase = true) && a.artist.equals(b.artist, ignoreCase = true)
    }
}

/**
 * Fades: the end of a song fading into the next (crossfade), and pausing, playing and skipping
 * fading instead of cutting.
 *
 * The crossfade: a few seconds before a song ends, a second player (the tail) is made ready at the
 * crossfade's start, from the cache. When the song gets there, the tail takes it over (both play it
 * together for a moment, so there's no gap), and the main player moves on to the next song, fading
 * it in as the tail fades out. The main player is the only one anything else sees (the app, the car,
 * the notification, play reports), so the queue works the same as without a fade; the next song
 * just starts [Settings.crossfadeSeconds] early. If the tail isn't ready in time, the songs change
 * the usual way.
 *
 * [sessionPlayer] is what the media session gets: the main player, with fades on pause, play and
 * skip ([Settings.pauseFadeMs]). Pauses that aren't asked for (a call, headphones unplugged) stay instant.
 */
@OptIn(UnstableApi::class)
class Fades(
    private val main: ExoPlayer,
    private val scope: CoroutineScope,
    private val settings: () -> Settings,
    private val newTail: () -> ExoPlayer,
    /** How loud to play the song now playing: 1 as it is, less for turned down, more for turned up (quiet Atmos). */
    private val levelOf: (MediaItem) -> Float = { 1f },
    /** You skipped to the next song (from the app, the car, the notification or the watch): the song, where, how long. */
    private val onSkip: (MediaItem, Long, Long) -> Unit = { _, _, _ -> },
    /** Turns the sound up by this much (1: not at all), which the player's own volume can't. */
    private val boost: (Float) -> Unit = {},
) {
    private var tail: ExoPlayer? = null

    /** The song the tail is ready for. */
    private var tailFor: String? = null

    /** A song that changes without a crossfade this time (its tail wasn't ready, or you skipped into its end). */
    private var noFadeFor: String? = null

    /** When the hand-over began (0: not handing over). */
    private var handoverSince = 0L

    /** When the crossfade into the next song began (0: none). */
    private var fadingSince = 0L
    private var fadeMs = 0L

    /** Loudness of the main player's song in a crossfade. */
    private var inGain = 1f

    /** Loudness of the tail. */
    private var outGain = 1f

    /** Loudness from pausing and playing. */
    private var softGain = 1f

    /** The playing song's own level (Same volume for every song), set when it starts. */
    private var mainLevel = 1f

    /** The level of the song the tail is finishing. */
    private var tailLevel = 1f

    private var soft: Job? = null
    private var ticker: Job? = null

    private val busy get() = fadingSince != 0L || handoverSince != 0L

    val sessionPlayer: Player = object : ForwardingPlayer(main) {
        override fun play() = playSoftly()
        override fun pause() = pauseSoftly()
        override fun setPlayWhenReady(playWhenReady: Boolean) = if (playWhenReady) playSoftly() else pauseSoftly()
        override fun seekToNext() = skipSoftly(next = true) { main.seekToNext() }
        override fun seekToNextMediaItem() = skipSoftly(next = true) { main.seekToNextMediaItem() }
        override fun seekToPrevious() = skipSoftly { main.seekToPrevious() }
        override fun seekToPreviousMediaItem() = skipSoftly { main.seekToPreviousMediaItem() }
        override fun seekTo(mediaItemIndex: Int, positionMs: Long) = skipSoftly { main.seekTo(mediaItemIndex, positionMs) }
        override fun seekToDefaultPosition(mediaItemIndex: Int) = skipSoftly { main.seekToDefaultPosition(mediaItemIndex) }
    }

    private val listener = object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!playWhenReady) return
            // Played some other way (the car, coming back from a call) after a soft pause: not silent.
            if (softGain < 1f && soft?.isActive != true) soft = scope.launch { rampSoft(1f, settings().pauseFadeMs) }
            tick()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) tick()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            // A new song: a tail made ready for the last one isn't needed (unless it's fading out now).
            if (!busy) dropTail()
            noFadeFor = null
            refreshLevel()
        }
    }

    fun start() {
        main.volume = 1f
        main.addListener(listener)
        refreshLevel()
        tick()
    }

    /**
     * Sets the playing song's level (when it starts, or when Same volume for every song is turned
     * on or off). Never changed partway through a song by a new measurement: that's for next time.
     */
    fun refreshLevel() {
        val level = main.currentMediaItem?.let { runCatching { levelOf(it) }.getOrDefault(1f) } ?: 1f
        mainLevel = level.coerceAtMost(1f)
        // Only Dolby and surround songs are ever turned up, and those never crossfade, so this
        // never touches a song the tail is finishing.
        boost(level.coerceAtLeast(1f))
        apply()
    }

    fun release() {
        ticker?.cancel()
        soft?.cancel()
        main.removeListener(listener)
        tail?.release()
        tail = null
    }

    private fun apply() {
        main.volume = (inGain * softGain * mainLevel).coerceIn(0f, 1f)
        tail?.volume = (outGain * softGain * tailLevel).coerceIn(0f, 1f)
    }

    // --- pausing, playing and skipping ------------------------------------------------------

    private fun playSoftly() {
        val ms = settings().pauseFadeMs
        soft?.cancel()
        if (ms <= 0) {
            softGain = 1f
            apply()
            main.play()
            return
        }
        if (!main.playWhenReady) {
            softGain = 0f
            apply()
        }
        soft = scope.launch { rampSoft(1f, ms) }
        main.play()
    }

    private fun pauseSoftly() {
        val ms = settings().pauseFadeMs
        soft?.cancel()
        if (ms <= 0 || !main.isPlaying) {
            main.pause()
            return
        }
        soft = scope.launch {
            rampSoft(0f, ms)
            main.pause()
        }
    }

    private fun skipSoftly(next: Boolean = false, skip: () -> Unit) {
        if (next) {
            main.currentMediaItem?.let { item ->
                runCatching { onSkip(item, main.currentPosition, main.duration.takeIf { it != C.TIME_UNSET } ?: 0L) }
            }
        }
        val ms = settings().pauseFadeMs
        soft?.cancel()
        if (ms <= 0 || !main.isPlaying) {
            skip()
            return
        }
        soft = scope.launch {
            rampSoft(0f, min(ms, Fade.MAX_SKIP_FADE_MS))
            skip()
            rampSoft(1f, ms)
        }
    }

    /** Moves [softGain] to [to], taking [fullMs] for the whole way (less for part of it). */
    private suspend fun rampSoft(to: Float, fullMs: Int) {
        val from = softGain
        val ms = max(1L, (abs(to - from) * fullMs).toLong())
        val began = SystemClock.elapsedRealtime()
        while (true) {
            val q = ((SystemClock.elapsedRealtime() - began).toDouble() / ms).coerceAtMost(1.0)
            softGain = from + (to - from) * Fade.eased(q)
            apply()
            if (q >= 1.0) return
            delay(16)
        }
    }

    // --- crossfade ---------------------------------------------------------------------------

    private fun tick() {
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            while (isActive) {
                val wait = runCatching { step() }.getOrElse {
                    endCrossfade()
                    1_000L
                }
                if (!main.playWhenReady && !busy) break
                delay(wait)
            }
        }
    }

    /** One look at where the song is; returns how long until the next look. */
    private fun step(): Long {
        val now = SystemClock.elapsedRealtime()
        if (busy && (!main.playWhenReady || main.playbackState == Player.STATE_IDLE)) {
            // Paused (or stopped) in the middle of it: the next song just carries on when you play.
            endCrossfade()
            return IDLE_MS
        }
        if (handoverSince != 0L) {
            val q = (now - handoverSince).toDouble() / Fade.HANDOVER_MS
            if (q < 1.0) {
                outGain = Fade.rising(q)
                inGain = Fade.falling(q)
                apply()
                return FINE_MS
            }
            // The tail carries the song now: the main player moves on, fading the next one in.
            handoverSince = 0L
            fadingSince = now
            outGain = 1f
            inGain = 0f
            apply()
            main.seekToNextMediaItem()
            return STEP_MS
        }
        if (fadingSince != 0L) {
            val p = (now - fadingSince).toDouble() / fadeMs
            if (p >= 1.0) {
                endCrossfade()
                return STEP_MS
            }
            inGain = Fade.rising(p)
            outGain = Fade.falling(p)
            apply()
            return STEP_MS
        }
        if (!main.isPlaying) return IDLE_MS
        val item = main.currentMediaItem ?: return IDLE_MS
        val song = item.toSong()
        val duration = main.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: song?.duration?.times(1_000L) ?: return IDLE_MS
        val s = settings()
        val seconds = s.crossfadeSeconds
        if (seconds <= 0) {
            dropTail()
            return IDLE_MS
        }
        val start = Fade.startAt(duration, seconds)
        val left = start - main.currentPosition
        if (left > Fade.PREPARE_MS) return min(IDLE_MS, max(STEP_MS, left - Fade.PREPARE_MS))
        if (item.mediaId == noFadeFor) return IDLE_MS
        val next = if (main.hasNextMediaItem()) main.getMediaItemAt(main.nextMediaItemIndex).toSong() else null
        if (!Fade.crossfades(song, next, duration, seconds, s.crossfadeAlbums, main.repeatMode == Player.REPEAT_MODE_ONE)) {
            // Asked again in a moment: the queue or the settings may change.
            dropTail()
            return STEP_MS
        }
        if (tailFor != item.mediaId) {
            if (left <= 0) {
                noFadeFor = item.mediaId
                return IDLE_MS
            }
            prepareTail(item, start)
            return STEP_MS
        }
        if (left > 0) return if (left < 300) FINE_MS else STEP_MS
        val t = tail ?: return STEP_MS
        if (t.playbackState != Player.STATE_READY || left < -LATE_MS) {
            // Not ready in time (or you skipped into the song's end): this one changes the usual way.
            if (left < -LATE_MS) {
                noFadeFor = item.mediaId
                dropTail()
            }
            return STEP_MS
        }
        fadeMs = max(1_000L, seconds * 1_000L - Fade.HANDOVER_MS)
        outGain = 0f
        // The tail carries on the same song, at the same level.
        tailLevel = mainLevel
        apply()
        t.play()
        handoverSince = now
        return FINE_MS
    }

    private fun prepareTail(item: MediaItem, start: Long) {
        val t = tail ?: newTail().also { tail = it }
        t.stop()
        // The same audio session, so your phone's equalizer and effects sound the same on it.
        runCatching { t.setAudioSessionId(main.audioSessionId) }
        t.volume = 0f
        t.playWhenReady = false
        t.setMediaItem(item, start)
        t.prepare()
        tailFor = item.mediaId
    }

    private fun dropTail() {
        if (tailFor == null) return
        tail?.let {
            it.stop()
            it.clearMediaItems()
        }
        tailFor = null
    }

    private fun endCrossfade() {
        handoverSince = 0L
        fadingSince = 0L
        inGain = 1f
        outGain = 1f
        dropTail()
        apply()
    }

    private companion object {
        const val IDLE_MS = 1_000L
        const val STEP_MS = 40L
        const val FINE_MS = 10L

        /** How far past the crossfade's start it may still begin. */
        const val LATE_MS = 400L
    }
}
