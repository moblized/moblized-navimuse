package app.navimuse.mixes

import app.navimuse.data.Blocklist
import app.navimuse.net.Song
import app.navimuse.net.SonicMatch
import app.navimuse.net.SubsonicClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlin.random.Random

/**
 * Songs that fit a whole playlist and aren't in it: its Playlist mix, and the Suggested songs at
 * the bottom of its page.
 *
 * It starts from a few of the playlist's songs spread across its kinds of music and artists (not
 * from one of them, which would only find that one's corner), asks AudioMuse-AI what sounds like
 * each, and lets [MixPicker] choose. The starting songs are spread evenly, so a playlist that's
 * three quarters country gets a mix that's about three quarters country.
 */
object PlaylistMix {
    /** Songs of the playlist a mix starts from. */
    const val STARTS = 8

    /** Starting songs whose artist and genre are used when AudioMuse-AI knows none of them. */
    private const val FALLBACK_STARTS = 4

    /** Requests at once. */
    private const val AT_ONCE = 4

    /** How much a song from the last mix counts in a new one, so New mix brings new songs. */
    private const val SEEN_BEFORE = 0.5
    private const val JITTER = 0.1

    /** [songs], best first; [note] says what they are when AudioMuse-AI hasn't analysed the playlist. */
    data class Made(val songs: List<Song>, val note: String? = null)

    /**
     * [size] songs that fit [playlist], none of them in it. [keep] is how likely a song stays, from
     * your skips in this playlist's mix (0 leaves it out: hidden); [before] are the songs of the
     * mix this one replaces.
     */
    suspend fun make(
        api: SubsonicClient,
        playlist: List<Song>,
        size: Int,
        keep: (String) -> Double = { 1.0 },
        before: Set<String> = emptySet(),
        now: Long = System.currentTimeMillis(),
        random: Random = Random.Default,
    ): Made = withContext(Dispatchers.Default) {
        val inIt = playlist.map { it.id }.toSet()
        // Another copy of a song in the playlist (its single, say) isn't a new song either.
        val sameSongs = playlist.map(MixPicker::copyKey).toSet()
        val weight = { s: Song ->
            when {
                s.id in inIt || MixPicker.copyKey(s) in sameSongs || Blocklist.allowed(listOf(s)).isEmpty() -> 0.0
                s.id in before -> keep(s.id) * SEEN_BEFORE
                else -> keep(s.id)
            }
        }
        // A big playlist already has many of the songs that sound like it: ask for more.
        val each = (40 + playlist.size / 4).coerceAtMost(100)
        val first = starts(playlist, STARTS, random)
        val found = near(api, first, each).filter { it.isNotEmpty() }.toMutableList()
        // Some aren't analysed yet (just downloaded, say): others of its songs instead.
        val missing = first.size - found.size
        if (missing > 0) {
            val used = first.map { it.id }.toSet()
            found += near(api, starts(playlist.filter { it.id !in used }, missing, random), each).filter { it.isNotEmpty() }
        }
        if (found.isNotEmpty()) {
            val songs = MixPicker.pick(found, size, now, weight, JITTER, random)
            if (songs.isNotEmpty()) return@withContext Made(songs)
        }
        // None are: its artists' radios and genres.
        val similar = first.shuffled(random).take(FALLBACK_STARTS).map { s ->
            ranked(runCatching { SongRadio.picks(api, s, each, inIt, anything = false).songs }.getOrDefault(emptyList()))
        }
        Made(
            MixPicker.pick(similar, size, now, weight, JITTER, random),
            "AudioMuse-AI hasn't analysed this playlist's songs yet, so for now these come from its artists and genres.",
        )
    }

    /**
     * [count] of [songs] spread evenly across their kinds of music and artists, so what there's
     * more of gets more starting songs. Different ones each time.
     */
    fun starts(songs: List<Song>, count: Int, random: Random = Random.Default): List<Song> {
        val all = songs.distinctBy { it.id }.shuffled(random)
            .sortedWith(compareBy({ TasteGroups.family(it.genre).orEmpty() }, { MixPicker.artistKey(it) }))
        if (count <= 0) return emptyList()
        if (all.size <= count) return all
        val step = all.size.toDouble() / count
        val from = random.nextDouble() * step
        return (0 until count).map { all[(from + it * step).toInt().coerceAtMost(all.lastIndex)] }
    }

    /** For each of [starts], the songs that sound like it (empty: not analysed, or no answer). */
    private suspend fun near(api: SubsonicClient, starts: List<Song>, each: Int): List<List<SonicMatch>> = coroutineScope {
        val turns = Semaphore(AT_ONCE)
        starts.map { s ->
            async {
                turns.withPermit {
                    // With match scores (Navidrome 0.62 and the AudioMuse-AI plugin v8 or newer), or in order.
                    runCatching { api.sonicSimilar(s.id, each) }.getOrDefault(emptyList())
                        .ifEmpty { ranked(runCatching { api.similarSongs(s.id, each) }.getOrDefault(emptyList())) }
                        .filterNot { TasteGroups.clashes(it.song.genre, listOf(s.genre)) }
                }
            }
        }.awaitAll()
    }

    /** Songs without match scores, most alike first: from 1 down to a half, by their place. */
    fun ranked(songs: List<Song>): List<SonicMatch> =
        songs.mapIndexed { i, s -> SonicMatch(s, 1.0 - 0.5 * i / songs.size) }
}
