package app.navimuse.mixes

import app.navimuse.net.Artist
import app.navimuse.net.Genre

/** Picking what you listen to: the order artists are offered in, and what changes when you're done. */
object Tastes {
    /** Genres offered: the biggest first. */
    const val GENRES = 40

    /**
     * Every artist once: your favourites first, then the artists of your most played albums (most
     * played first, [played] in that order), then the rest, those with the most albums first.
     */
    fun order(all: List<Artist>, favourites: Set<String>, played: List<String>): List<Artist> {
        val rank = HashMap<String, Int>()
        played.forEachIndexed { i, id -> rank.putIfAbsent(id, i) }
        val unique = all.distinctBy { it.id }
        val (liked, rest) = unique.partition { it.id in favourites }
        val (known, others) = rest.partition { it.id in rank }
        return liked.sortedBy { it.name.lowercase() } +
            known.sortedBy { rank.getValue(it.id) } +
            others.sortedWith(compareByDescending<Artist> { it.albumCount }.thenBy { it.name.lowercase() })
    }

    /** The genres to offer: named ones, the biggest first. */
    fun topGenres(genres: List<Genre>): List<Genre> =
        genres.filter { it.name.isNotBlank() }
            .distinctBy { it.name.lowercase() }
            .sortedByDescending { it.songCount }
            .take(GENRES)

    /** Artists to make favourites (true) and to stop being favourites (false). */
    fun changes(before: Set<String>, after: Set<String>): Map<String, Boolean> =
        (after - before).associateWith { true } + (before - after).associateWith { false }
}
