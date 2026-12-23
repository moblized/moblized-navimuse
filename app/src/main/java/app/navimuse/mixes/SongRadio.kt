package app.navimuse.mixes

import app.navimuse.data.Blocklist
import app.navimuse.net.Song
import app.navimuse.net.SubsonicClient
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * The songs that follow a song in its radio (song radio, Daily Mixes, the car's radio, autoplay).
 *
 * First the songs that sound like it (AudioMuse-AI). A song AudioMuse-AI hasn't analysed yet (one
 * just downloaded, say) has none, and some have only a few: then it's topped up from its artist's
 * radio, the artist's own songs and songs of its genre, taking turns, and lastly anything from your
 * library, so a radio is never just the one song.
 */
object SongRadio {
    /** How many of the artist's own songs a topped-up radio has at most. */
    const val OWN_SONGS = 10

    /**
     * [songs] to follow the seed; [analysed]: they sound like it (AudioMuse-AI had it); otherwise
     * [madeOf] says where they came from ("HARDY and similar artists", "Country songs", …).
     */
    data class Picks(val songs: List<Song>, val analysed: Boolean, val madeOf: List<String> = emptyList()) {
        /** What the radio is made of when the song wasn't analysed, for its page; null when it was. */
        val note: String?
            get() = if (analysed || songs.isEmpty() || madeOf.isEmpty()) {
                null
            } else {
                "AudioMuse-AI hasn't analysed this song yet, so for now this radio is ${words(madeOf)}."
            }
    }

    /** "a", "a and b", "a, b and c". */
    fun words(parts: List<String>): String = when (parts.size) {
        0 -> ""
        1 -> parts[0]
        else -> parts.dropLast(1).joinToString(", ") + " and " + parts.last()
    }

    /**
     * Songs to follow [seed]. Ones of a kind of music that clashes with its own are left out, even
     * if AudioMuse-AI says they sound alike. [anything]: rather than run short, any song from your
     * library (a radio keeps playing; a mix is better shorter than with songs that don't fit).
     */
    suspend fun picks(api: SubsonicClient, seed: Song, size: Int, exclude: Set<String> = emptySet(), anything: Boolean = true): Picks {
        val skip = exclude + seed.id
        fun clean(songs: List<Song>) = Blocklist.allowed(songs).filter { it.id !in skip }.distinctBy { it.id }
        fun fitting(songs: List<Song>) = clean(songs).filterNot { TasteGroups.clashes(it.genre, listOf(seed.genre)) }
        val sound = fitting(runCatching { api.similarSongs(seed.id, size + size / 2) }.getOrDefault(emptyList()))
        if (sound.size >= size) return Picks(sound.take(size), analysed = true)
        // Too few (or none): the artist's radio, their own songs and the genre take turns.
        val more = coroutineScope {
            val radio = async { seed.artistId?.let { id -> runCatching { api.similarSongsByArtist(id, size) }.getOrNull() }.orEmpty() }
            val own = async { seed.artistId?.let { id -> runCatching { ownSongs(api, id) }.getOrNull() }.orEmpty() }
            val genre = seed.genre ?: runCatching { api.song(seed.id)?.genre }.getOrNull()
            val inGenre = async { genre?.takeIf { it.isNotBlank() }?.let { g -> runCatching { api.randomSongs(size, g) }.getOrNull() }.orEmpty() }
            Triple(fitting(radio.await()), clean(own.await()).shuffled().take(OWN_SONGS), clean(inGenre.await())) to genre
        }
        val (pools, genre) = more
        val (radio, own, inGenre) = pools
        var out = fill(sound, size, takeTurns(radio, own, inGenre))
        val library = anything && out.size < size
        if (library) out = fill(out, size, clean(runCatching { api.randomSongs(size) }.getOrDefault(emptyList())))
        val madeOf = listOfNotNull(
            when {
                radio.isNotEmpty() -> "${seed.artist} and similar artists"
                own.isNotEmpty() -> "${seed.artist}'s songs"
                else -> null
            },
            genre?.takeIf { inGenre.isNotEmpty() }?.let { "$it songs" },
            "songs from your library".takeIf { library },
        )
        return Picks(out, analysed = sound.isNotEmpty(), madeOf = madeOf)
    }

    /** A few of the artist's albums' songs. */
    private suspend fun ownSongs(api: SubsonicClient, artistId: String): List<Song> = coroutineScope {
        api.artist(artistId).albums.shuffled().take(3)
            .map { a -> async { runCatching { api.album(a.id).songs }.getOrDefault(emptyList()) } }
            .flatMap { it.await() }
    }

    /** [first], then songs from [more] it doesn't have, up to [size]. */
    fun fill(first: List<Song>, size: Int, more: List<Song>): List<Song> =
        (first + more).distinctBy { it.id }.take(size)

    /** The lists taking turns: a1, b1, c1, a2, b2, c2, … */
    fun <T> takeTurns(vararg lists: List<T>): List<T> {
        val longest = lists.maxOfOrNull { it.size } ?: 0
        return (0 until longest).flatMap { i -> lists.mapNotNull { it.getOrNull(i) } }
    }
}
