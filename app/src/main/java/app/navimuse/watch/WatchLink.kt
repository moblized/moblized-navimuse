package app.navimuse.watch

import android.media.AudioManager
import app.navimuse.NaviMuseApp
import app.navimuse.data.Blocklist
import app.navimuse.data.GhostSongs
import app.navimuse.net.AlbumListType
import app.navimuse.ui.friendly
import app.navimuse.watchlink.WatchProtocol
import app.navimuse.watchlink.WatchProtocol.Command
import app.navimuse.watchlink.WatchProtocol.Lists
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

/**
 * The phone's side of the watch app: carries out what the watch asks for. Playback goes through
 * the app's player connection, the same way the phone's own screens control it, so the watch is
 * just another remote: the music plays on the phone.
 */
object WatchLink {
    /** The player lives on the main thread. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** A command from the watch (see [WatchProtocol.Command]). */
    fun command(app: NaviMuseApp, text: String) {
        // A watch is listening: keep it up to date from now on.
        WatchNowPlaying.watchSeen()
        scope.launch {
            try {
                run(app, text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Nothing to show on the phone: the watch sees what's playing (or not).
            }
        }
    }

    private suspend fun run(app: NaviMuseApp, text: String) {
        val player = app.player
        player.connect()
        when (text) {
            Command.HELLO -> WatchNowPlaying.publishNow()
            Command.TOGGLE -> player.togglePlay()
            Command.NEXT -> player.next()
            Command.PREVIOUS -> player.previous()
            Command.FAVOURITE -> player.toggleFavourite()
            Command.RADIO -> player.startRadio()
            Command.VOLUME_UP -> volume(app, up = true)
            Command.VOLUME_DOWN -> volume(app, up = false)
            Command.SHUFFLE_FAVOURITES -> {
                val api = app.api() ?: return
                // Like a mix: not the songs and artists you blocked.
                player.play(Blocklist.allowed(api.starred().songs), shuffle = true)
            }
            else -> {
                val play = WatchProtocol.parsePlay(text) ?: return
                val api = app.api() ?: return
                val songs = when (play.kind) {
                    WatchProtocol.Kind.PLAYLIST -> api.playlist(play.id).songs
                    WatchProtocol.Kind.ALBUM -> api.album(play.id).songs
                    else -> return
                }
                // Not songs you deleted (still listed until Navidrome's next scan).
                player.play(GhostSongs.playable(songs), shuffle = play.shuffle)
            }
        }
    }

    /** The phone's music volume, a step at a time (the watch's crown turns it). */
    private fun volume(app: NaviMuseApp, up: Boolean) {
        val audio = app.getSystemService(AudioManager::class.java) ?: return
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, if (up) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, 0)
    }

    /** The watch asked for a list: answer it on [WatchProtocol.LIST]. */
    fun ask(app: NaviMuseApp, watchNode: String, what: String) {
        WatchNowPlaying.watchSeen()
        scope.launch {
            val answer = try {
                WatchProtocol.ListAnswer(what, list(app, what))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                WatchProtocol.ListAnswer(what, emptyList(), friendly(e))
            }
            runCatching {
                Wearable.getMessageClient(app).sendMessage(watchNode, WatchProtocol.LIST, WatchProtocol.encodeList(answer)).await()
            }
        }
    }

    private suspend fun list(app: NaviMuseApp, what: String): List<WatchProtocol.Entry> {
        val api = app.api() ?: throw IllegalStateException("Sign in to Navidrome in NaviMuse on your phone first.")
        return when (what) {
            Lists.PLAYLISTS -> api.playlists().map { WatchProtocol.Entry(it.id, it.name, if (it.songCount == 1) "1 song" else "${it.songCount} songs") }
            Lists.RECENT -> api.albumList(AlbumListType.RECENT, ALBUMS).map { WatchProtocol.Entry(it.id, it.name, it.artist) }
            Lists.NEWEST -> api.albumList(AlbumListType.NEWEST, ALBUMS).map { WatchProtocol.Entry(it.id, it.name, it.artist) }
            else -> emptyList()
        }
    }

    private const val ALBUMS = 25
}
