package app.navimuse.mixes

import android.content.Context
import app.navimuse.net.Album
import app.navimuse.net.Song
import org.json.JSONObject
import java.io.File
import kotlin.math.pow
import kotlin.random.Random

/**
 * Songs you skip in a Daily Mix (or a playlist's mix), so that mix plays them less: each skip makes a song less likely
 * to be picked for it again ([keepChance]), and each time you let it play counts one skip off.
 * Kept by account and by mix: a mix is known by the artist it's built around (the one you play
 * most in it), so the HARDY mix remembers its skips from day to day, and a skip there doesn't
 * touch other mixes.
 */
object SkipMemory {
    /** How much less likely each skip makes a song (Settings → Daily Mixes): gentle, normal, strong. */
    fun factor(strength: Int): Double = when (strength) {
        1 -> 0.7
        3 -> 0.25
        else -> 0.5
    }

    /** "About 30% less likely", for the setting. */
    fun lessPercent(strength: Int): Int = ((1 - factor(strength)) * 100).toInt()

    /** The chance a song skipped [skips] times is kept for its mix. */
    fun keepChance(skips: Int, factor: Double): Double = if (skips <= 0) 1.0 else factor.pow(skips)

    /**
     * Whether stopping at [positionMs] of a [durationMs] song is a skip: before the point a play
     * counts (half the song, or four minutes), as Navidrome's play counts see it.
     */
    fun isSkip(positionMs: Long, durationMs: Long): Boolean {
        val counts = if (durationMs > 0) minOf(durationMs / 2, 240_000L) else 240_000L
        return positionMs in 0 until counts
    }

    /** What the queue carries for a song from [album]'s Daily Mix (see MediaIds.contextOf). */
    fun mixKey(album: Album): String = mixKeyOf(DailyMixes.artistKey(album))

    /** A Daily Mix's key from the artist it's built around (its most played one). */
    fun mixKeyOf(artistKey: String): String = PREFIX + artistKey.replace('|', '/')

    /** A playlist's mix's key: its skips and hidden songs are remembered like a Daily Mix's. */
    fun playlistKey(playlistId: String): String = mixKeyOf("playlist:$playlistId")

    fun isMixKey(context: String?): Boolean = context?.startsWith(PREFIX) == true

    // --- kept on the phone ---------------------------------------------------------------------

    /** account → mix → song id → skips. */
    private val skips = HashMap<String, HashMap<String, HashMap<String, Int>>>()
    private var file: File? = null

    fun init(context: Context) {
        synchronized(this) { load(context) }
    }

    private fun load(context: Context) {
        if (file != null) return
        val f = File(context.applicationContext.filesDir, "daily-mix-skips.json")
        file = f
        runCatching {
            if (!f.exists()) return@runCatching
            val o = JSONObject(f.readText())
            o.keys().forEach { account ->
                val mixes = o.getJSONObject(account)
                val byMix = HashMap<String, HashMap<String, Int>>()
                mixes.keys().forEach { mix ->
                    val songs = mixes.getJSONObject(mix)
                    byMix[mix] = HashMap<String, Int>().apply { songs.keys().forEach { put(it, songs.getInt(it)) } }
                }
                skips[account] = byMix
            }
        }
    }

    fun count(account: String, mix: String, songId: String): Int = synchronized(this) {
        skips[account]?.get(mix)?.get(songId) ?: 0
    }

    /** You skipped [songId] in [mix]. */
    fun skipped(account: String, mix: String, songId: String) = synchronized(this) {
        val songs = skips.getOrPut(account) { HashMap() }.getOrPut(mix) { HashMap() }
        songs[songId] = (songs[songId] ?: 0) + 1
        save()
    }

    /** You let [songId] play in [mix]: one skip off. */
    fun played(account: String, mix: String, songId: String) = synchronized(this) {
        val songs = skips[account]?.get(mix) ?: return@synchronized
        val now = (songs[songId] ?: return@synchronized) - 1
        if (now <= 0) songs.remove(songId) else songs[songId] = now
        save()
    }

    /** Songs skipped in [account]'s mixes. */
    fun skippedSongs(account: String): Int = synchronized(this) { skips[account]?.values?.sumOf { it.size } ?: 0 }

    /** Forgets [account]'s skips. */
    fun forget(account: String) = synchronized(this) {
        skips.remove(account)
        save()
    }

    private fun save() {
        val f = file ?: return
        runCatching {
            val o = JSONObject()
            skips.forEach { (account, mixes) ->
                val m = JSONObject()
                mixes.forEach { (mix, songs) -> if (songs.isNotEmpty()) m.put(mix, JSONObject(songs as Map<*, *>)) }
                o.put(account, m)
            }
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(o.toString())
            tmp.renameTo(f)
        }
    }

    // --- making mixes --------------------------------------------------------------------------

    /**
     * [songs] with the skipped ones thinned out: each kept with its [keepChance]. Order stays;
     * songs never skipped are always kept.
     */
    fun thin(songs: List<Song>, skipsOf: (String) -> Int, factor: Double, random: Random = Random.Default): List<Song> =
        songs.filter { random.nextDouble() < keepChance(skipsOf(it.id), factor) }

    /** One of [songs] to start a mix with, the skipped ones less likely. */
    fun pickFirst(songs: List<Song>, skipsOf: (String) -> Int, factor: Double, random: Random = Random.Default): Song? {
        if (songs.isEmpty()) return null
        val weights = songs.map { keepChance(skipsOf(it.id), factor) }
        var r = random.nextDouble() * weights.sum()
        songs.forEachIndexed { i, s ->
            r -= weights[i]
            if (r <= 0) return s
        }
        return songs.last()
    }

    private const val PREFIX = "dm:"
}
