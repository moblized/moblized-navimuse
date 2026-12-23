package app.navimuse.data

import android.content.Context
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Playlists of yours that follow one on TIDAL: songs TIDAL adds to it are added to yours (see
 * PlaylistFollower). Kept on the phone.
 */
object FollowedPlaylists {
    /**
     * Your playlist [playlistId] follows the TIDAL [link]. [seen]: TIDAL's songs already dealt
     * with, so one you take out of your playlist doesn't come back. [checkedAt]: the last check
     * that worked; [problem]: what went wrong with the latest one.
     */
    data class Follow(
        val playlistId: String,
        val name: String,
        val link: String,
        val account: String,
        val seen: Set<String> = emptySet(),
        val checkedAt: Long = 0,
        val problem: String? = null,
    )

    private var file: File? = null
    private val _all = MutableStateFlow<List<Follow>>(emptyList())
    val all: StateFlow<List<Follow>> = _all.asStateFlow()

    fun init(context: Context) {
        if (file != null) return
        val f = File(context.applicationContext.filesDir, "followed-playlists.json")
        file = f
        _all.value = runCatching { fromJson(f.readText()) }.getOrDefault(emptyList())
    }

    fun of(account: String): List<Follow> = _all.value.filter { it.account == account }

    fun find(account: String, playlistId: String): Follow? = of(account).firstOrNull { it.playlistId == playlistId }

    /** Starts following (or follows another TIDAL playlist instead). */
    fun put(follow: Follow) = change { list -> list.filterNot { same(it, follow) } + follow }

    /** Changes one still followed; one stopped meanwhile stays stopped. */
    fun update(follow: Follow, block: (Follow) -> Follow) =
        change { list -> list.map { if (same(it, follow) && it.link == follow.link) block(it) else it } }

    fun remove(account: String, playlistId: String) =
        change { list -> list.filterNot { it.account == account && it.playlistId == playlistId } }

    private fun same(a: Follow, b: Follow) = a.account == b.account && a.playlistId == b.playlistId

    @Synchronized
    private fun change(block: (List<Follow>) -> List<Follow>) {
        val next = block(_all.value)
        _all.value = next
        runCatching { file?.writeText(toJson(next)) }
    }

    fun toJson(list: List<Follow>): String = JSONArray().apply {
        list.forEach { f ->
            put(
                JSONObject()
                    .put("playlistId", f.playlistId)
                    .put("name", f.name)
                    .put("link", f.link)
                    .put("account", f.account)
                    .put("seen", JSONArray(f.seen.toList()))
                    .put("checkedAt", f.checkedAt)
                    .put("problem", f.problem ?: ""),
            )
        }
    }.toString()

    fun fromJson(json: String): List<Follow> {
        val a = JSONArray(json)
        return (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("playlistId").ifEmpty { return@mapNotNull null }
            val seen = o.optJSONArray("seen") ?: JSONArray()
            Follow(
                playlistId = id,
                name = o.optString("name"),
                link = o.optString("link"),
                account = o.optString("account"),
                seen = (0 until seen.length()).map { seen.getString(it) }.toSet(),
                checkedAt = o.optLong("checkedAt"),
                problem = o.optString("problem").ifEmpty { null },
            )
        }
    }
}
