package app.navimuse.mixes

import app.navimuse.net.Song
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * How a Daily Mix is put together, Spotify's way: songs you already know (the ones you play most,
 * and your favourites) with new ones that fit them spread between, and part of yesterday's mix
 * kept so it changes a bit each day instead of all at once.
 */
object MixBlend {
    /** How many of [size] songs are ones you know ([familiarPercent]) and how many are new. */
    fun counts(size: Int, familiarPercent: Int): Pair<Int, Int> {
        val known = (size * familiarPercent.coerceIn(0, 100) / 100.0).roundToInt()
        return known to size - known
    }

    /** How many of yesterday's songs stay when [changePercent] of a [size]-song mix changes each day. */
    fun keepCount(size: Int, changePercent: Int): Int =
        (size * (100 - changePercent.coerceIn(0, 100)) / 100.0).roundToInt()

    /**
     * Songs you know: the ones you've played from [albumSongs] (the mix's albums you play most)
     * and your [favourites]. When the server doesn't count plays (and none are favourites), all of
     * [albumSongs]: they're from the albums you play most.
     */
    fun known(albumSongs: List<Song>, favourites: List<Song>): List<Song> {
        val played = albumSongs.filter { it.playCount > 0 || it.starred }
        val pool = if (played.isEmpty() && favourites.isEmpty()) albumSongs else played + favourites
        return pool.distinctBy { it.id }
    }

    /** How strongly a song you know is picked: the more you play it, the likelier; favourites more so. */
    fun weight(song: Song, favourite: Boolean): Double =
        (song.playCount.coerceAtLeast(0) + 1.0) * if (favourite || song.starred) 3.0 else 1.0

    /**
     * [k] of [items] at random, each as likely as its [weight] (0: never), the likelier ones
     * tending to come first. Different each time, but your most played come up most.
     */
    fun <T> sample(items: List<T>, k: Int, weight: (T) -> Double, random: Random = Random.Default): List<T> {
        if (k <= 0) return emptyList()
        return items.mapNotNull { item ->
            val w = weight(item)
            if (w <= 0.0) null else item to ln(random.nextDouble().coerceAtLeast(1e-12)) / w
        }.sortedByDescending { it.second }.take(k).map { it.first }
    }

    /**
     * Songs you know and new ones spread evenly through each other, starting with one you know:
     * with as many of each, known, new, known, new…
     */
    fun blend(known: List<Song>, fresh: List<Song>): List<Song> {
        val total = known.size + fresh.size
        val out = ArrayList<Song>(total)
        var k = 0
        var f = 0
        for (i in 0 until total) {
            // Songs you know there should be by now (rounded), and the mix starts with one.
            val due = if (i == 0) 1 else ((i + 1) * known.size * 2 + total) / (2 * total)
            if (k < known.size && (k < due || f >= fresh.size)) out += known[k++] else out += fresh[f++]
        }
        return out.distinctBy { it.id }
    }

    /** [count] of yesterday's [songs] that stay, at random. */
    fun keep(songs: List<Song>, count: Int, random: Random = Random.Default): List<Song> =
        if (count <= 0) emptyList() else songs.distinctBy { it.id }.shuffled(random).take(count)
}
