package app.navimuse.watchlink

import org.json.JSONArray
import org.json.JSONObject

/**
 * What NaviMuse on the phone and NaviMuse on the watch say to each other, over the Wearable data
 * layer. The same file is in both apps (app/ and wear/), so change both together.
 *
 * - The watch sends commands ([COMMAND]) and asks for lists ([ASK]) as messages.
 * - The phone answers a list on [LIST], and keeps what's playing in a data item at [NOW].
 */
object WatchProtocol {
    /** Watch → phone: a command, as text (see [Command]). */
    const val COMMAND = "/navimuse/command"

    /** Watch → phone: asks for a list (see [Lists]); the phone answers on [LIST]. */
    const val ASK = "/navimuse/ask"

    /** Phone → watch: a list that was asked for (see [encodeList]). */
    const val LIST = "/navimuse/list"

    /** Phone → watch: what's playing, kept in sync as a data item (keys in [Now]). */
    const val NOW = "/navimuse/now"

    /** Which device has which app, so each finds the other. */
    const val PHONE_CAPABILITY = "navimuse_phone"
    const val WATCH_CAPABILITY = "navimuse_watch"

    object Command {
        /** The watch app opened: send what's playing. */
        const val HELLO = "hello"
        const val TOGGLE = "toggle"
        const val NEXT = "next"
        const val PREVIOUS = "previous"
        const val FAVOURITE = "favourite"

        /** Song radio from the song playing (it keeps playing; songs like it follow). */
        const val RADIO = "radio"
        const val VOLUME_UP = "volume_up"
        const val VOLUME_DOWN = "volume_down"
        const val SHUFFLE_FAVOURITES = "shuffle_favourites"

        fun playPlaylist(id: String, shuffle: Boolean) = "${Kind.PLAYLIST}:${if (shuffle) "s" else "-"}:$id"

        fun playAlbum(id: String) = "${Kind.ALBUM}:-:$id"
    }

    object Kind {
        const val PLAYLIST = "playlist"
        const val ALBUM = "album"
    }

    /** Something to play from a command made by [Command.playPlaylist] or [Command.playAlbum]. */
    data class Play(val kind: String, val id: String, val shuffle: Boolean)

    fun parsePlay(command: String): Play? {
        val parts = command.split(":", limit = 3)
        if (parts.size != 3 || parts[0] !in setOf(Kind.PLAYLIST, Kind.ALBUM) || parts[2].isBlank()) return null
        return Play(parts[0], parts[2], shuffle = parts[1] == "s")
    }

    object Lists {
        const val PLAYLISTS = "playlists"

        /** Albums played lately. */
        const val RECENT = "recent"

        /** Albums added lately. */
        const val NEWEST = "newest"
    }

    /** One thing in a list: a playlist or an album. */
    data class Entry(val id: String, val name: String, val detail: String)

    /** A list answer: [what] was asked for; [entries], or why there are none ([error]). */
    data class ListAnswer(val what: String, val entries: List<Entry>, val error: String? = null)

    fun encodeList(answer: ListAnswer): ByteArray = JSONObject()
        .put("what", answer.what)
        .put("error", answer.error ?: JSONObject.NULL)
        .put(
            "entries",
            JSONArray().apply {
                answer.entries.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("detail", it.detail)) }
            },
        )
        .toString()
        .toByteArray(Charsets.UTF_8)

    fun decodeList(bytes: ByteArray): ListAnswer? {
        val o = runCatching { JSONObject(String(bytes, Charsets.UTF_8)) }.getOrNull() ?: return null
        val a = o.optJSONArray("entries") ?: JSONArray()
        val entries = (0 until a.length()).mapNotNull { i ->
            val e = a.optJSONObject(i) ?: return@mapNotNull null
            val id = e.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            Entry(id, e.optString("name"), e.optString("detail"))
        }
        val error = if (o.isNull("error")) null else o.optString("error").takeIf { it.isNotBlank() }
        return ListAnswer(o.optString("what"), entries, error)
    }

    /** Keys of the [NOW] data item. */
    object Now {
        /** Nothing is playing (no other keys then). */
        const val EMPTY = "empty"
        const val ID = "id"
        const val TITLE = "title"
        const val ARTIST = "artist"
        const val ALBUM = "album"
        const val PLAYING = "playing"
        const val STARRED = "starred"
        const val HAS_NEXT = "hasNext"
        const val DURATION_MS = "durationMs"

        /** Where the song was at [AT] (a clock time in ms); it moves on from there while [PLAYING]. */
        const val POSITION_MS = "positionMs"
        const val AT = "at"

        /** The cover, a small JPEG (an asset). */
        const val ART = "art"
    }
}
