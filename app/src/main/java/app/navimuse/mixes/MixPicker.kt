package app.navimuse.mixes

import app.navimuse.data.Duplicates
import app.navimuse.net.Song
import app.navimuse.net.SonicMatch
import kotlin.random.Random

/**
 * Picks a mix's songs from the ones that sound like its starting songs (AudioMuse-AI's matches):
 *
 * 1. Score: how close a song is to all the starting songs together ([CLOSE]), how much you like it
 *    ([LIKED]: favourites and plays) and how long since you heard it ([RESTED]).
 * 2. Share: each starting song picks in turn, so every sound gets its part of the mix.
 * 3. Vary: at most [PER_ARTIST] songs per artist, with [APART] others between them.
 *
 * Each turn takes the best song left, so a mix starts with the closest ones and drifts outward.
 */
object MixPicker {
    const val CLOSE = 0.60
    const val LIKED = 0.25
    const val RESTED = 0.15

    /** Songs by one artist in a mix, at most (unless there aren't enough others). */
    const val PER_ARTIST = 3

    /** Songs by others between two by the same artist, at least (unless there aren't enough). */
    const val APART = 4

    /** A song you haven't heard for this long counts as fully rested. */
    private const val RESTED_DAYS = 30.0
    private const val DAY_MS = 86_400_000.0

    /** What's loosened, step by step, when no song left fits: (songs per artist, songs apart). */
    private val LOOSER = listOf(PER_ARTIST to 1, PER_ARTIST * 2 to 1, Int.MAX_VALUE to 1, Int.MAX_VALUE to 0)

    fun artistKey(song: Song): String = song.artistId ?: song.artist.lowercase()

    /** The same for two copies of a song (its single and its album's, say). */
    fun copyKey(song: Song): String =
        Duplicates.key(song).takeUnless { it.startsWith("|") || it.endsWith("|") } ?: song.id

    /** How much you like a song, 0 to 1: favourites fully, others by plays (5 plays: half). */
    fun liking(song: Song): Double = if (song.starred) 1.0 else song.playCount.coerceAtLeast(0).let { it / (it + 5.0) }

    /** How rested a song is, 0 (just heard) to 1 (a month ago, or never). */
    fun rested(song: Song, now: Long): Double =
        if (song.lastPlayed <= 0) 1.0 else ((now - song.lastPlayed) / DAY_MS / RESTED_DAYS).coerceIn(0.0, 1.0)

    /** A song's score from how close it is ([closeness], 0 to 1), your plays and favourites, and rest. */
    fun score(song: Song, closeness: Double, now: Long): Double =
        CLOSE * closeness + LIKED * liking(song) + RESTED * rested(song, now)

    /**
     * Up to [size] songs from [near] (for each starting song, the songs that sound like it).
     *
     * A song's closeness is its matches with all the starting songs added up, against the best such
     * total around the same starting song: close to several beats close to one. [weight] makes a
     * song less likely (skipped: 0.5, say) or leaves it out (0). [jitter] shuffles near-equal songs,
     * so a new mix isn't the same one again. The same song from two albums counts once.
     */
    fun pick(
        near: List<List<SonicMatch>>,
        size: Int,
        now: Long,
        weight: (Song) -> Double = { 1.0 },
        jitter: Double = 0.0,
        random: Random = Random.Default,
    ): List<Song> {
        val songs = LinkedHashMap<String, Song>()
        val total = HashMap<String, Double>()
        // The starting song each one is closest to, and how close.
        val home = HashMap<String, Pair<Int, Double>>()
        val weights = HashMap<String, Double>()
        near.forEachIndexed { i, matches ->
            matches.distinctBy { it.song.id }.forEach { m ->
                if (weights.getOrPut(m.song.id) { weight(m.song) } <= 0.0) return@forEach
                val s = m.similarity.coerceIn(0.0, 1.0)
                songs.putIfAbsent(m.song.id, m.song)
                total[m.song.id] = (total[m.song.id] ?: 0.0) + s
                if (s > (home[m.song.id]?.second ?: -1.0)) home[m.song.id] = i to s
            }
        }
        val once = songs.values.sortedByDescending { total.getValue(it.id) }.distinctBy(::copyKey)
        val turns = near.indices.map { i ->
            val mine = once.filter { home.getValue(it.id).first == i }
            val best = mine.maxOfOrNull { total.getValue(it.id) }?.takeIf { it > 0 } ?: 1.0
            mine.map { it to (score(it, total.getValue(it.id) / best, now) + random.nextDouble() * jitter) * weights.getValue(it.id) }
                .sortedByDescending { it.second }
                .map { it.first }
                .toMutableList()
        }
        return takeTurns(turns, size)
    }

    /** The lists' songs in turn, each giving the first one left that fits [PER_ARTIST] and [APART]. */
    private fun takeTurns(turns: List<MutableList<Song>>, size: Int): List<Song> {
        val out = ArrayList<Song>()
        val byArtist = HashMap<String, Int>()
        fun fits(s: Song, most: Int, apart: Int): Boolean {
            val artist = artistKey(s)
            return (byArtist[artist] ?: 0) < most && out.takeLast(apart).none { artistKey(it) == artist }
        }
        fun give(list: MutableList<Song>, most: Int, apart: Int): Boolean {
            val i = list.indexOfFirst { fits(it, most, apart) }
            if (i < 0) return false
            val s = list.removeAt(i)
            out += s
            byArtist[artistKey(s)] = (byArtist[artistKey(s)] ?: 0) + 1
            return true
        }
        while (out.size < size && turns.any { it.isNotEmpty() }) {
            var gave = false
            for (list in turns) if (out.size < size && give(list, PER_ARTIST, APART)) gave = true
            // Nothing fits any more: loosen the rules for one song, then try as before.
            if (!gave && LOOSER.none { (most, apart) -> turns.any { give(it, most, apart) } }) break
        }
        return out
    }
}
