package app.navimuse.data

import android.content.Context
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Songs from a TIDAL playlist import that weren't in your library, sent to Tidarr to download.
 * Once one is downloaded and Navidrome has it, it's added to the playlist saved from that import
 * (or kept until the playlist is saved). Kept on the phone, so closing the app loses nothing.
 */
object ImportFillIns {
    /**
     * [tidalId]: the song on TIDAL (and in Tidarr's queue). [importKey]: the import it came from.
     * [playlistId]: the playlist saved from that import, once it's saved. [songId]: your
     * library's copy, once it's there. [sentAt]: when it went to Tidarr.
     */
    data class FillIn(
        val tidalId: String,
        val wanted: WantedSong,
        val importKey: String,
        val playlistName: String,
        val sentAt: Long,
        val playlistId: String? = null,
        val songId: String? = null,
        /** The account the import was made in ("user@server"; "" from before accounts). */
        val account: String = "",
    )

    /** How long a song is waited for before it's given up on. */
    const val GIVE_UP_MS = 2 * 24 * 60 * 60 * 1000L

    private var file: File? = null
    private val _all = MutableStateFlow<List<FillIn>>(emptyList())
    val all: StateFlow<List<FillIn>> = _all.asStateFlow()

    fun init(context: Context) {
        if (file != null) return
        val f = File(context.applicationContext.filesDir, "import-fill-ins.json")
        file = f
        _all.value = runCatching { fromJson(f.readText()) }.getOrDefault(emptyList())
    }

    fun forImport(key: String): List<FillIn> = _all.value.filter { it.importKey == key }

    fun add(items: List<FillIn>) = change { list -> list.filterNot { old -> items.any { it.tidalId == old.tidalId && it.importKey == old.importKey } } + items }

    /** The playlist saved from [importKey]: songs downloaded from now on go into it. */
    fun attach(importKey: String, playlistId: String) =
        change { list -> list.map { if (it.importKey == importKey) it.copy(playlistId = playlistId) else it } }

    /** [fill] was found in your library as [songId] (not yet in a playlist). */
    fun found(fill: FillIn, songId: String) = change { list -> list.map { if (same(it, fill)) it.copy(songId = songId) else it } }

    fun remove(fills: Collection<FillIn>) = change { list -> list.filterNot { old -> fills.any { same(it, old) } } }

    fun clear() = change { emptyList() }

    private fun same(a: FillIn, b: FillIn) = a.tidalId == b.tidalId && a.importKey == b.importKey

    @Synchronized
    private fun change(block: (List<FillIn>) -> List<FillIn>) {
        val next = block(_all.value)
        _all.value = next
        runCatching { file?.writeText(toJson(next)) }
    }

    fun toJson(list: List<FillIn>): String = JSONArray().apply {
        list.forEach { f ->
            put(
                JSONObject()
                    .put("tidalId", f.tidalId)
                    .put("title", f.wanted.title)
                    .put("artists", JSONArray(f.wanted.artists))
                    .put("duration", f.wanted.durationSec)
                    .put("importKey", f.importKey)
                    .put("playlistName", f.playlistName)
                    .put("sentAt", f.sentAt)
                    .put("playlistId", f.playlistId ?: "")
                    .put("songId", f.songId ?: "")
                    .put("account", f.account),
            )
        }
    }.toString()

    fun fromJson(json: String): List<FillIn> {
        val a = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("tidalId").ifEmpty { return@mapNotNull null }
            val artists = o.optJSONArray("artists")?.let { arr -> (0 until arr.length()).map { arr.optString(it) } }.orEmpty()
            FillIn(
                tidalId = id,
                wanted = WantedSong(o.optString("title"), artists, o.optInt("duration"), tidalId = id),
                importKey = o.optString("importKey"),
                playlistName = o.optString("playlistName"),
                sentAt = o.optLong("sentAt"),
                playlistId = o.optString("playlistId").ifEmpty { null },
                songId = o.optString("songId").ifEmpty { null },
                account = o.optString("account"),
            )
        }
    }
}
