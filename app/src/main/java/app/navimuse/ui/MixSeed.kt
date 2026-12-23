package app.navimuse.ui

import app.navimuse.mixes.SkipMemory
import app.navimuse.net.Album
import app.navimuse.net.Playlist
import app.navimuse.net.PlaylistNames
import app.navimuse.net.Song

/**
 * What a mix starts from: a song (its song radio), an album (a Daily Mix, kept for the day), a
 * playlist (songs that fit all of it) or a random song (a surprise). Opening one shows the mix; nothing plays until you press Play.
 */
sealed interface MixSeed {
    /** Same seed, same mix (until "New mix"). */
    val key: String

    /** What the mix is called: "Song radio", "Daily Mix", "Playlist mix" or "Surprise mix". */
    val kind: String

    data class FromSong(val song: Song) : MixSeed {
        override val key get() = "song:${song.id}"
        override val kind get() = "Song radio"
    }

    data class FromAlbum(val album: Album) : MixSeed {
        override val key get() = "album:${album.id}"
        override val kind get() = "Daily Mix"
    }

    /** Songs that fit the whole of [playlist] and aren't in it (see PlaylistMix). */
    data class FromPlaylist(val playlist: Playlist) : MixSeed {
        override val key get() = "playlist:${playlist.id}"
        override val kind get() = "Playlist mix"

        /** "Gym" ("Rock Fast" for AudioMuse-AI's "Rock_Fast_automatic"). */
        val name: String get() = if (playlist.isAudioMuseManaged) PlaylistNames.pretty(playlist.name) else playlist.name
    }

    /** A mix from a random song in the library; [made] keeps each surprise its own. */
    data class Surprise(val made: Long = System.currentTimeMillis()) : MixSeed {
        override val key get() = "surprise:$made"
        override val kind get() = "Surprise mix"
    }
}

/**
 * What a Daily Mix is: its [number] on Home (null for one made from an album's page), the [key]
 * its songs carry in the queue (for its skips and hidden songs), its [artists] ("HARDY, Morgan
 * Wallen and more") and genre ([label]).
 */
data class DailyInfo(val number: Int?, val key: String, val artists: String? = null, val label: String? = null)

/**
 * A mix: [first], then songs like it. [note] says what it's made of when that isn't songs that
 * sound like it (AudioMuse-AI hasn't analysed the song yet). [daily] when it's a Daily Mix.
 */
data class Mix(
    val seed: MixSeed,
    val first: Song,
    val songs: List<Song>,
    val note: String? = null,
    val daily: DailyInfo? = null,
) {
    /** One of Home's Daily Mixes ("Daily Mix 2"). */
    private val homeNumber: Int? get() = daily?.takeIf { it.artists != null }?.number

    /** Shown big on its page: the mix's number, or the album, playlist or song it starts from. */
    val title: String
        get() = homeNumber?.let { "Daily Mix $it" } ?: when (seed) {
            is MixSeed.FromAlbum -> seed.album.name
            is MixSeed.FromPlaylist -> "${seed.name} mix"
            else -> first.title
        }

    /** "White Flag radio", "Daily Mix 2", "Daily Mix: Poetic Rage"; also the name it's saved under. */
    val name: String
        get() = homeNumber?.let { "Daily Mix $it" } ?: when (seed) {
            is MixSeed.FromSong -> "${first.title} radio"
            is MixSeed.FromAlbum -> "Daily Mix: ${seed.album.name}"
            is MixSeed.FromPlaylist -> "${seed.name} mix"
            is MixSeed.Surprise -> "Surprise mix: ${first.title}"
        }

    /** "Based on White Flag by Fall Of Envy"; "Country · HARDY, Morgan Wallen and more" for Home's. */
    val basedOn: String
        get() = daily?.let { d -> d.artists?.let { artists -> d.label?.let { "$it · $artists" } ?: artists } } ?: when (seed) {
            is MixSeed.FromAlbum -> "Based on ${seed.album.name} by ${seed.album.artist}"
            is MixSeed.FromPlaylist -> "Songs that fit ${seed.name} and aren't in it yet"
            is MixSeed.Surprise -> "A surprise, based on ${first.title} by ${first.artist}"
            is MixSeed.FromSong -> "Based on ${first.title} by ${first.artist}"
        }

    /** What its songs carry in the queue: a Daily or playlist mix's key, so skips and hides are remembered for it. */
    val context: String?
        get() = daily?.key ?: (seed as? MixSeed.FromPlaylist)?.let { SkipMemory.playlistKey(it.playlist.id) }

    /** False when nothing similar came back, so there's only the first song. */
    val found: Boolean get() = songs.size > 1
}
