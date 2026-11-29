package app.navimuse.data

import app.navimuse.net.Song
import app.navimuse.net.SubsonicClient
import app.navimuse.playback.SongTrouble
import app.navimuse.playback.StreamCheck
import kotlinx.coroutines.CancellationException
import okhttp3.OkHttpClient
import kotlin.math.abs

/**
 * Finding a copy of a song in your library that plays: for imports, and for downloads of songs
 * whose own file won't play (see PlayableCopy). Only reads: nothing on the server changes.
 */
object SongCopies {
    /** A check that means the song's file isn't there (or can't be read): a ghost song. */
    fun ghostly(check: StreamCheck): Boolean =
        check == StreamCheck.Empty || (check is StreamCheck.Refused && check.songOnly)

    /**
     * Why [songId] won't play, or null when it does (or the server can't say right now). Reads
     * the first byte of its file; no play is reported.
     */
    suspend fun whyNot(http: OkHttpClient, api: SubsonicClient, songId: String): String? {
        val check = try {
            StreamCheck.run(http, api.streamUrl(songId, 0), range = 1)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return null
        }
        return if (ghostly(check)) SongTrouble.reason(check) else null
    }

    /** A song you deleted: waiting to move to the Trash, or for Navidrome to drop it. Never picked. */
    fun deleted(song: Song): Boolean = TrashQueue.has(song.id) || GhostSongs.all.value[song.id]?.removed == true

    /**
     * Your library's copy of [w] that plays, if it has one. [sameLength]: only copies within a
     * few seconds of [w]'s length, so a live or remixed version doesn't stand in for the song.
     */
    suspend fun find(http: OkHttpClient, api: SubsonicClient, w: WantedSong, sameLength: Boolean = false): PlayableCopy.Outcome {
        suspend fun look(q: String, n: Int, want: WantedSong): List<Song> {
            if (q.isBlank()) return emptyList()
            val hits = try {
                api.search(q, songs = n, albums = 0, artists = 0).songs
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
            return SongMatch.ranked(want, hits).filter { !sameLength || closeLength(w.durationSec, it.duration) }
        }
        val searches = buildList<suspend () -> List<Song>> {
            add { look(SongMatch.query(w), 10, w) }
            // The title alone: the artist may be written differently, and it finds more copies.
            add { look(SongMatch.plain(w.title), 25, w) }
            // A pasted "Title - Artist", the other way round.
            w.artists.singleOrNull()?.let { a ->
                val flipped = WantedSong(a, listOf(w.title), w.durationSec)
                add { look(SongMatch.query(flipped), 10, flipped) }
            }
        }
        return PlayableCopy.find(
            searches,
            skip = ::deleted,
            knownGhost = GhostSongs::isGhost,
            whyNot = { s -> whyNot(http, api, s.id) },
        )
    }

    /** Lengths within a few seconds of each other (or one isn't known). */
    fun closeLength(a: Int, b: Int): Boolean = a <= 0 || b <= 0 || abs(a - b) <= 5
}
