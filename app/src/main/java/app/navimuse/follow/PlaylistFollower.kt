package app.navimuse.follow

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.navimuse.NaviMuseApp
import app.navimuse.data.FollowedPlaylists
import app.navimuse.data.FollowedPlaylists.Follow
import app.navimuse.data.GhostSongs
import app.navimuse.data.ImportFillIns
import app.navimuse.data.SongMatch
import app.navimuse.data.WantedSong
import app.navimuse.net.Song
import app.navimuse.net.SubsonicClient
import app.navimuse.net.SubsonicException
import app.navimuse.net.TidalClient
import app.navimuse.net.TidalLink
import app.navimuse.net.TidalLinks
import app.navimuse.net.TidarrClient
import app.navimuse.net.TidarrItem
import app.navimuse.net.TidarrStatus
import app.navimuse.playback.StreamCheck
import app.navimuse.ui.friendly
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Keeps playlists that follow a TIDAL one up to date: songs new on TIDAL are added from your
 * library, or downloaded with Tidarr first and added when they arrive. Only ever adds: a song
 * TIDAL takes off its playlist stays in yours.
 */
object PlaylistFollower {
    /** Opening the app checks again after this long. */
    private const val DUE_MS = 3 * 60 * 60 * 1000L

    private val checking = Mutex()

    /** Held while downloaded songs join their playlists, so the app and the worker never both add one. */
    val placing = Mutex()

    /** What a check did: songs [added] to playlists and [sent] to Tidarr; [problem] if one failed. */
    data class Result(val added: Int = 0, val sent: Int = 0, val problem: String? = null) {
        operator fun plus(o: Result) = Result(added + o.added, sent + o.sent, problem ?: o.problem)
    }

    /** Only links whose songs are a list that grows: not an album, nor a radio (another one each time). */
    fun canFollow(link: String): Boolean = TidalLinks.parse(link).let { it is TidalLink.Playlist || it is TidalLink.Mix }

    fun account(app: NaviMuseApp): String = app.login.value?.let { "${it.username}@${it.baseUrl}" }.orEmpty()

    /** Checks the account's followed playlists ([only] one of them; [force]: even if checked lately). */
    suspend fun check(app: NaviMuseApp, only: String? = null, force: Boolean = false): Result = checking.withLock {
        val account = account(app)
        val api = app.api() ?: return Result()
        val now = System.currentTimeMillis()
        val due = FollowedPlaylists.of(account).filter { (only == null || it.playlistId == only) && (force || now - it.checkedAt > DUE_MS) }
        if (due.isEmpty()) return Result()
        val login = app.tidalLogin.value ?: return Result(problem = "Add your TIDAL Client ID and secret in Settings → TIDAL first.")
        val tidal = TidalClient(app.http, login)
        val tidarr = app.tidarrLogin.value?.let { TidarrClient(app.http, it) }
        var all = Result()
        for (follow in due) {
            all += try {
                val link = TidalLinks.parse(follow.link) ?: throw IllegalStateException("That TIDAL link can't be read any more.")
                val songs = tidal.read(link).tracks.map { WantedSong(it.title, it.artists, it.durationSec, tidalId = it.id) }
                update(
                    api,
                    follow,
                    songs,
                    plays = { !wontPlay(StreamCheck.run(app.http, api.streamUrl(it.id, 0), range = 1)) },
                    send = tidarr?.let { t -> { w -> t.add(TidarrItem(w.tidalId!!, TidarrItem.Kind.TRACK, w.title, w.artists.joinToString(", "))) } },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: SubsonicException) {
                // 70: not there. The playlist was deleted, so there's nothing to follow with.
                if (e.code == 70) FollowedPlaylists.remove(account, follow.playlistId)
                failed(follow, e)
            } catch (e: Exception) {
                failed(follow, e)
            }
        }
        if (all.added > 0) runCatching { app.syncAutoDownloads() }
        all
    }

    private fun failed(follow: Follow, e: Exception): Result {
        val why = friendly(e)
        FollowedPlaylists.update(follow) { it.copy(problem = why) }
        return Result(problem = why)
    }

    /**
     * Brings [follow]'s playlist up to date with [songs], TIDAL's playlist now. A song that's
     * neither in the library nor sent to Tidarr ([send] null: no Tidarr) is looked for again next time.
     */
    suspend fun update(
        api: SubsonicClient,
        follow: Follow,
        songs: List<WantedSong>,
        plays: suspend (Song) -> Boolean,
        send: (suspend (WantedSong) -> Unit)?,
        now: Long = System.currentTimeMillis(),
    ): Result {
        val fresh = songs.filter { it.tidalId != null && it.tidalId !in follow.seen }.distinctBy { it.tidalId }
        val inIt = api.playlist(follow.playlistId).songs.map { it.id }.toHashSet()
        val seen = HashSet<String>()
        val add = ArrayList<String>()
        val waiting = ArrayList<ImportFillIns.FillIn>()
        var problem: String? = null
        for (w in fresh) {
            val id = w.tidalId ?: continue
            val onTheWay = ImportFillIns.all.value.filter { it.tidalId == id }
            // Sent already, for this playlist: it joins by itself.
            if (onTheWay.any { it.playlistId == follow.playlistId }) {
                seen += id
                continue
            }
            val song = find(api, w)
            if (song != null && (song.id in inIt || plays(song))) {
                if (inIt.add(song.id)) add += song.id
                seen += id
                continue
            }
            // Tidarr didn't answer for one: not asked about the rest this time.
            if (send == null || problem != null) continue
            try {
                if (onTheWay.isEmpty()) send(w)
                waiting += ImportFillIns.FillIn(id, w, "follow:${follow.playlistId}", follow.name, now, playlistId = follow.playlistId, account = follow.account)
                seen += id
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = "Tidarr: ${friendly(e)}"
            }
        }
        // Sent ones are kept first: if adding fails, they still join later.
        if (waiting.isNotEmpty()) ImportFillIns.add(waiting)
        val sentIds = waiting.map { it.tidalId }.toSet()
        if (sentIds.isNotEmpty()) FollowedPlaylists.update(follow) { it.copy(seen = it.seen + sentIds) }
        if (add.isNotEmpty()) api.addToPlaylist(follow.playlistId, add)
        FollowedPlaylists.update(follow) { it.copy(seen = it.seen + seen, checkedAt = now, problem = problem) }
        return Result(add.size, waiting.size, problem)
    }

    /**
     * With the app closed: downloads Tidarr has finished join their playlists. Failed ones are
     * left for the app, which finds out why and may send them again.
     */
    suspend fun placeDownloads(app: NaviMuseApp) {
        val api = app.api() ?: return
        val login = app.tidarrLogin.value ?: return
        fun mine() = ImportFillIns.all.value.filter { it.account == account(app) && it.playlistId != null && it.songId == null }
        if (mine().isEmpty()) return
        val queue = TidarrClient(app.http, login).queue()
        placing.withLock {
            val done = mine().filter { queue[it.tidalId] == null || queue[it.tidalId] == TidarrStatus.FINISHED }
            var missing = false
            for (f in done) {
                val song = find(api, f.wanted)
                if (song == null || wontPlay(StreamCheck.run(app.http, api.streamUrl(song.id, 0), range = 1))) {
                    missing = true
                    continue
                }
                api.addToPlaylist(f.playlistId!!, listOf(song.id))
                ImportFillIns.remove(listOf(f))
            }
            // Downloaded, but Navidrome hasn't seen them: there by the next look.
            if (missing) runCatching { api.startQuickScan() }
        }
    }

    /** A check that means the song's file isn't there (or can't be read), so it won't play. */
    fun wontPlay(check: StreamCheck): Boolean = check == StreamCheck.Empty || (check is StreamCheck.Refused && check.songOnly)

    /**
     * Your library's copy of [w], if it has one (see SongMatch). Songs you deleted don't count.
     * No answer from the server is an error here, not a missing song (which would be downloaded).
     */
    suspend fun find(api: SubsonicClient, w: WantedSong): Song? {
        suspend fun look(q: String, n: Int): Song? {
            if (q.isBlank()) return null
            return SongMatch.best(w, GhostSongs.playable(api.search(q, songs = n, albums = 0, artists = 0).songs))
        }
        // Then the title alone: the artist may be written differently.
        return look(SongMatch.query(w), 10) ?: look(SongMatch.plain(w.title), 25)
    }
}

/** Every few hours: followed playlists are brought up to date, and finished downloads join them. */
class FollowWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as NaviMuseApp
        if (FollowedPlaylists.of(PlaylistFollower.account(app)).isEmpty()) return Result.success()
        try {
            PlaylistFollower.placeDownloads(app)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Away from home, say: next time.
        }
        PlaylistFollower.check(app)
        return Result.success()
    }

    companion object {
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<FollowWorker>(4, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("followed-playlists", ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
