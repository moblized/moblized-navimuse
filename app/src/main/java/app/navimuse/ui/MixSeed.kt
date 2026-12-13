package app.navimuse.ui

import app.navimuse.net.Album
import app.navimuse.net.Song

/**
 * What a mix starts from: a song (its song radio), an album (a Daily Mix, kept for the day) or a
 * random song (a surprise). Opening one shows the mix; nothing plays until you press Play.
 */
sealed interface MixSeed {
    /** Same seed, same mix (until "New mix"). */
    val key: String

    /** What the mix is called: "Song radio", "Daily Mix" or "Surprise mix". */
    val kind: String

    data class FromSong(val song: Song) : MixSeed {
        override val key get() = "song:${song.id}"
        override val kind get() = "Song radio"
    }

    data class FromAlbum(val album: Album) : MixSeed {
        override val key get() = "album:${album.id}"
        override val kind get() = "Daily Mix"
    }

    /** A mix from a random song in the library; [made] keeps each surprise its own. */
    data class Surprise(val made: Long = System.currentTimeMillis()) : MixSeed {
        override val key get() = "surprise:$made"
        override val kind get() = "Surprise mix"
    }
}

/** A made mix: the song it grew from first, then songs that sound like it. */
/**
 * A mix: [first], then songs like it. [note] says what it's made of when that isn't songs that
 * sound like it (AudioMuse-AI hasn't analysed the song yet).
 */
data class Mix(val seed: MixSeed, val first: Song, val songs: List<Song>, val note: String? = null) {
    /** Shown big on its page: the album or song it starts from. */
    val title: String
        get() = (seed as? MixSeed.FromAlbum)?.album?.name ?: first.title

    /** "White Flag radio", "Daily Mix: Poetic Rage"; also the name it's saved under. */
    val name: String
        get() = when (seed) {
            is MixSeed.FromSong -> "${first.title} radio"
            is MixSeed.FromAlbum -> "Daily Mix: ${seed.album.name}"
            is MixSeed.Surprise -> "Surprise mix: ${first.title}"
        }

    /** "Based on White Flag by Fall Of Envy". */
    val basedOn: String
        get() = when (seed) {
            is MixSeed.FromAlbum -> "Based on ${seed.album.name} by ${seed.album.artist}"
            is MixSeed.Surprise -> "A surprise, based on ${first.title} by ${first.artist}"
            is MixSeed.FromSong -> "Based on ${first.title} by ${first.artist}"
        }

    /** False when nothing similar came back, so there's only the first song. */
    val found: Boolean get() = songs.size > 1
}
