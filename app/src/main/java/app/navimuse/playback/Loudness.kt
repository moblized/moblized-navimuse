package app.navimuse.playback

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import app.navimuse.downloads.Downloads
import app.navimuse.net.Song
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.tan

/**
 * Loudness as people hear it (ITU-R BS.1770 / EBU R128, in LUFS): each channel K-weighted, mean
 * square over 400 ms blocks (every 100 ms), then gated (below -70 LUFS, and 10 LU under the
 * song's own level, left out) so quiet passages and silence don't count. Feed it a song's audio
 * from start to end with [add]; [integrated] is its loudness, [peak] its loudest sample.
 */
class LoudnessMeter(private val sampleRate: Int, private val channels: Int) {
    private val filters = Array(channels) { KWeighting(sampleRate.toDouble()) }

    /** Channel weights: surround channels count more, the LFE (4th of 6) not at all. */
    private val weights = DoubleArray(channels) { c ->
        when {
            channels >= 6 && c == 3 -> 0.0
            channels >= 5 && c >= channels - 2 -> 1.41
            else -> 1.0
        }
    }
    private val subBlockFrames = (sampleRate / 10).coerceAtLeast(1)
    private var subSum = 0.0
    private var subFrames = 0
    private val subBlocks = ArrayList<Double>()
    private val blocks = ArrayList<Double>()

    var peak = 0f
        private set

    /** [frames] frames of interleaved samples (-1 to 1). */
    fun add(samples: FloatArray, frames: Int) {
        var i = 0
        repeat(frames) {
            var energy = 0.0
            for (c in 0 until channels) {
                val x = samples[i++]
                val ax = abs(x)
                if (ax > peak) peak = ax
                if (weights[c] == 0.0) continue
                val y = filters[c].process(x.toDouble())
                energy += weights[c] * y * y
            }
            subSum += energy
            subFrames++
            if (subFrames == subBlockFrames) {
                subBlocks += subSum / subFrames
                subSum = 0.0
                subFrames = 0
                // A 400 ms block every 100 ms: the last four sub-blocks.
                if (subBlocks.size >= 4) {
                    val n = subBlocks.size
                    blocks += (subBlocks[n - 1] + subBlocks[n - 2] + subBlocks[n - 3] + subBlocks[n - 4]) / 4
                }
            }
        }
    }

    /** The song's loudness in LUFS, or null when it's too short or silent to tell. */
    fun integrated(): Double? {
        val loud = blocks.filter { lufs(it) > ABSOLUTE_GATE }
        if (loud.isEmpty()) return null
        val relativeGate = lufs(loud.average()) - 10
        val counted = loud.filter { lufs(it) > relativeGate }
        if (counted.isEmpty()) return null
        return lufs(counted.average())
    }

    private fun lufs(meanSquare: Double): Double = -0.691 + 10 * log10(meanSquare.coerceAtLeast(1e-20))

    /** BS.1770's K-weighting: a high shelf (head effects) then a high pass, at any sample rate. */
    private class KWeighting(fs: Double) {
        private val b: DoubleArray
        private val a: DoubleArray
        private val b2: DoubleArray
        private val a2: DoubleArray
        private var x1 = 0.0
        private var x2 = 0.0
        private var y1 = 0.0
        private var y2 = 0.0
        private var u1 = 0.0
        private var u2 = 0.0
        private var z1 = 0.0
        private var z2 = 0.0

        init {
            // Coefficients for any rate, as libebur128 derives them.
            var f0 = 1681.974450955533
            val g = 3.999843853973347
            var q = 0.7071752369554196
            var k = tan(PI * f0 / fs)
            val vh = 10.0.pow(g / 20)
            val vb = vh.pow(0.4996667741545416)
            var a0 = 1 + k / q + k * k
            b = doubleArrayOf((vh + vb * k / q + k * k) / a0, 2 * (k * k - vh) / a0, (vh - vb * k / q + k * k) / a0)
            a = doubleArrayOf(1.0, 2 * (k * k - 1) / a0, (1 - k / q + k * k) / a0)
            f0 = 38.13547087602444
            q = 0.5003270373238773
            k = tan(PI * f0 / fs)
            a0 = 1 + k / q + k * k
            b2 = doubleArrayOf(1.0, -2.0, 1.0)
            a2 = doubleArrayOf(1.0, 2 * (k * k - 1) / a0, (1 - k / q + k * k) / a0)
        }

        fun process(x: Double): Double {
            val y = b[0] * x + b[1] * x1 + b[2] * x2 - a[1] * y1 - a[2] * y2
            x2 = x1
            x1 = x
            y2 = y1
            y1 = y
            val z = b2[0] * y + b2[1] * u1 + b2[2] * u2 - a2[1] * z1 - a2[2] * z2
            u2 = u1
            u1 = y
            z2 = z1
            z1 = z
            return z
        }
    }

    private companion object {
        const val ABSOLUTE_GATE = -70.0
    }
}

/**
 * How loud each song is (measured by NaviMuse from the copy on the phone), and so how much to
 * turn it down for "Same volume for every song". Kept in a small file, by song id.
 */
object Loudness {
    /** Where every song is brought to (LUFS). Louder ones are turned down; quieter ones stay. */
    const val TARGET_LUFS = -16.0

    /** Until enough songs are measured: a typical song's loudness today. */
    const val TYPICAL_LUFS = -10.0

    /** The most a song is turned down (dB). */
    const val MOST_CUT_DB = 18.0

    /** What Dolby Atmos music is mastered to, for an Atmos song that isn't measured yet. */
    const val ATMOS_LUFS = -18.0

    /** The most a quiet Dolby or surround song is turned up by itself (dB). */
    const val MOST_BOOST_DB = 10.0

    /** The most "Dolby Atmos volume" adds (dB). */
    const val MAX_EXTRA_DB = 12

    /** [stereo]: measured from the stereo copy of a Dolby or surround song, not from its original. */
    data class Entry(val lufs: Double, val peak: Float, val albumId: String?, val stereo: Boolean = false)

    private val entries = java.util.concurrent.ConcurrentHashMap<String, Entry>()
    @Volatile private var file: File? = null
    @Volatile private var loaded = false

    fun init(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val f = File(context.applicationContext.filesDir, "loudness.json")
            file = f
            runCatching {
                if (f.exists()) {
                    val o = JSONObject(f.readText())
                    o.keys().forEach { id ->
                        val e = o.getJSONObject(id)
                        entries[id] = Entry(e.getDouble("lufs"), e.optDouble("peak", 1.0).toFloat(), e.optString("album").ifEmpty { null }, e.optBoolean("stereo"))
                    }
                }
            }
            loaded = true
        }
    }

    fun get(songId: String): Entry? = entries[songId]

    fun put(songId: String, entry: Entry) {
        entries[songId] = entry
        save()
    }

    private fun save() {
        val f = file ?: return
        runCatching {
            val o = JSONObject()
            entries.forEach { (id, e) ->
                o.put(id, JSONObject().put("lufs", e.lufs).put("peak", e.peak.toDouble()).apply {
                    e.albumId?.let { put("album", it) }
                    if (e.stereo) put("stereo", true)
                })
            }
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(o.toString())
            tmp.renameTo(f)
        }
    }

    /** An album's loudness from its measured songs (energy-averaged), or null with none. */
    fun albumLufs(albumId: String): Double? {
        val songs = entries.values.filter { it.albumId == albumId }
        if (songs.isEmpty()) return null
        return 10 * log10(songs.map { 10.0.pow(it.lufs / 10) }.average())
    }

    /** The middle loudness of the songs measured so far (for songs not measured yet). */
    fun typicalLufs(): Double {
        val all = entries.values.map { it.lufs }.sorted()
        return if (all.size < 10) TYPICAL_LUFS else all[all.size / 2]
    }

    /**
     * How loud to play a song of [lufs] (player volume, 0 to 1): turned down to [TARGET_LUFS],
     * never up (so nothing clips), and never more than [MOST_CUT_DB].
     */
    fun level(lufs: Double): Float {
        val db = (TARGET_LUFS - lufs).coerceIn(-MOST_CUT_DB, 0.0)
        return 10.0.pow(db / 20).toFloat()
    }

    /**
     * The volume for [song]: its album's level when it's part of an album played in order
     * ([inAlbumRun]: so an album keeps its own quiet and loud songs), else its own, else a
     * typical song's until it's measured.
     */
    fun levelFor(song: Song, inAlbumRun: Boolean): Float {
        val album = song.albumId?.takeIf { inAlbumRun }?.let { albumLufs(it) }
        return level(album ?: get(song.id)?.lufs ?: typicalLufs())
    }

    /** The measurement of a Dolby or surround song in the form it plays in: [stereo], or its original. */
    fun dolbyEntry(songId: String, stereo: Boolean): Entry? = entries[songId]?.takeIf { it.stereo == stereo }

    /**
     * How loud to play a Dolby or surround song of [lufs] (null: not measured yet), where 1 is as
     * it is and more is turned up. Atmos is mastered much quieter than other music, and some
     * devices play it quieter still, so unlike other songs it's turned up to [TARGET_LUFS] too
     * ([match]: Same volume for every song is on). [extraDb] is added on top (Dolby Atmos volume).
     */
    fun dolbyLevel(lufs: Double?, match: Boolean, extraDb: Int): Float {
        val auto = if (match) (TARGET_LUFS - (lufs ?: ATMOS_LUFS)).coerceIn(-MOST_CUT_DB, MOST_BOOST_DB) else 0.0
        return 10.0.pow((auto + extraDb.coerceIn(0, MAX_EXTRA_DB)) / 20).toFloat()
    }

    /** Whether [b] follows [a] on the same album (the next track, or the first of the next disc). */
    fun follows(a: Song?, b: Song?): Boolean {
        if (a == null || b == null || a.albumId == null || a.albumId != b.albumId) return false
        return (b.disc == a.disc && b.track == a.track + 1) || (b.disc == a.disc + 1 && b.track == 1)
    }

    /**
     * Measures [song] from its whole copy on the phone (a download, or the cache), or null when
     * there's none yet. Reads only the phone's copy; never streams.
     */
    @OptIn(UnstableApi::class)
    fun measure(context: Context, song: Song, wantedKbps: Int, dolby: Boolean = false): Entry? {
        val (cache, key) = when {
            Downloads.isDownloaded(song.id) -> Downloads.cache(context) to Downloads.key(song.id)
            else -> {
                val kbps = AudioCache.wholeCopyKbps(song.id, wantedKbps) ?: return null
                // A Dolby song's original and its stereo copy aren't equally loud: only the one that plays.
                if (dolby && kbps != wantedKbps) return null
                AudioCache.get(context) to "${song.id}@$kbps"
            }
        }
        val length = ContentMetadata.getContentLength(cache.getContentMetadata(key))
        if (length <= 0 || !cache.isCached(key, 0, length)) return null
        val lufsAndPeak = CachedMedia(cache, key, length).use { decode(it) } ?: return null
        return Entry(lufsAndPeak.first, lufsAndPeak.second, song.albumId, stereo = dolby && wantedKbps != 0)
    }

    /** Decodes [media] to PCM and measures it: (LUFS, peak), or null. */
    private fun decode(media: MediaDataSource): Pair<Double, Float>? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(media)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return null
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            // Dolby is measured from this device's own decoder, since they don't all play it as loud.
            // Like the player: without an Atmos decoder, the plain Dolby Digital Plus one.
            val c = try {
                MediaCodec.createDecoderByType(mime)
            } catch (e: Exception) {
                if (mime != "audio/eac3-joc") throw e
                format.setString(MediaFormat.KEY_MIME, "audio/eac3")
                MediaCodec.createDecoderByType("audio/eac3")
            }
            codec = c
            c.configure(format, null, null, 0)
            c.start()
            var meter = LoudnessMeter(rate, channels)
            var encoding = AudioFormat.ENCODING_PCM_16BIT
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var floats = FloatArray(0)
            while (true) {
                if (!inputDone) {
                    val i = c.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val buffer = c.getInputBuffer(i)!!
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) {
                            c.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            c.queueInputBuffer(i, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val o = c.dequeueOutputBuffer(info, 10_000)
                when {
                    o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val out = c.outputFormat
                        channels = out.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        rate = out.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        if (Build.VERSION.SDK_INT >= 24 && out.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            encoding = out.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                        meter = LoudnessMeter(rate, channels)
                    }
                    o >= 0 -> {
                        val buffer = c.getOutputBuffer(o)
                        if (buffer != null && info.size > 0) {
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            floats = toFloats(buffer.slice().order(ByteOrder.nativeOrder()), encoding, floats)
                            val samples = samplesIn(info.size, encoding)
                            meter.add(floats, samples / channels)
                        }
                        c.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            }
            val lufs = meter.integrated() ?: return null
            return lufs to meter.peak
        } catch (e: Exception) {
            return null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun samplesIn(bytes: Int, encoding: Int): Int = when (encoding) {
        AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_32BIT -> bytes / 4
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> bytes / 3
        AudioFormat.ENCODING_PCM_8BIT -> bytes
        else -> bytes / 2
    }

    /** The PCM in [b] as floats (-1 to 1), reusing [into] when it's big enough. */
    private fun toFloats(b: ByteBuffer, encoding: Int, into: FloatArray): FloatArray {
        val n = samplesIn(b.remaining(), encoding)
        val out = if (into.size >= n) into else FloatArray(n)
        when (encoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> b.asFloatBuffer().get(out, 0, n)
            AudioFormat.ENCODING_PCM_32BIT -> {
                val ints = b.asIntBuffer()
                for (i in 0 until n) out[i] = ints.get(i) / 2147483648f
            }
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> for (i in 0 until n) {
                val p = i * 3
                val v = (b.get(p).toInt() and 0xff) or ((b.get(p + 1).toInt() and 0xff) shl 8) or (b.get(p + 2).toInt() shl 16)
                out[i] = v / 8388608f
            }
            AudioFormat.ENCODING_PCM_8BIT -> for (i in 0 until n) out[i] = ((b.get(i).toInt() and 0xff) - 128) / 128f
            else -> {
                val shorts = b.asShortBuffer()
                for (i in 0 until n) out[i] = shorts.get(i) / 32768f
            }
        }
        return out
    }

    /** A song's bytes in the phone's cache (never the network), for Android's decoder. */
    @OptIn(UnstableApi::class)
    private class CachedMedia(cache: Cache, private val key: String, private val length: Long) : MediaDataSource() {
        private val source = CacheDataSource(cache, null)
        private var openAt = -1L

        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (position >= length) return -1
            if (position != openAt) {
                runCatching { source.close() }
                val spec = DataSpec.Builder().setUri(Uri.parse("navimuse-cache://$key")).setKey(key).setPosition(position).build()
                source.open(spec)
                openAt = position
            }
            var read = 0
            while (read < size) {
                val n = source.read(buffer, offset + read, size - read)
                if (n == C.RESULT_END_OF_INPUT) break
                read += n
            }
            openAt += read
            return if (read == 0) -1 else read
        }

        override fun getSize(): Long = length

        override fun close() {
            runCatching { source.close() }
        }
    }
}

/**
 * Turns the player's sound up past full volume, for quiet Dolby Atmos songs: Android's own
 * loudness effect, which also keeps peaks from clipping. Off (and not even made) until needed.
 */
class VolumeBoost {
    private var effect: LoudnessEnhancer? = null
    private var session = 0
    private var level = 1f

    /** The player's audio output changed. */
    fun attach(sessionId: Int) {
        if (sessionId == session) return
        release()
        session = sessionId
        set(level)
    }

    /** [level]: 1 for as it is, 2 for 6 dB up. */
    fun set(level: Float) {
        this.level = level
        val millibels = millibels(level)
        // Some devices don't have the effect: the song just plays as it is.
        runCatching {
            if (millibels <= 0) {
                effect?.enabled = false
            } else if (session != 0) {
                val e = effect ?: LoudnessEnhancer(session).also { effect = it }
                e.setTargetGain(millibels)
                e.enabled = true
            }
        }
    }

    fun release() {
        runCatching { effect?.release() }
        effect = null
    }

    companion object {
        fun millibels(level: Float): Int = if (level <= 1f) 0 else Math.round(2000 * log10(level))
    }
}
