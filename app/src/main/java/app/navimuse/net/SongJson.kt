package app.navimuse.net

import org.json.JSONObject

/** Songs and albums as JSON, for lists kept on the phone (downloads, Daily Mixes). */
object SongJson {
    fun of(s: Song): JSONObject = JSONObject()
        .put("id", s.id).put("title", s.title).put("artist", s.artist).put("artistId", s.artistId ?: "")
        .put("album", s.album).put("albumId", s.albumId ?: "").put("coverArt", s.coverArt ?: "")
        .put("duration", s.duration).put("track", s.track).put("disc", s.disc).put("year", s.year)
        .put("suffix", s.suffix ?: "").put("bitRate", s.bitRate).put("starred", s.starred).put("channels", s.channels)
        .put("genre", s.genre ?: "").put("samplingRate", s.samplingRate).put("bitDepth", s.bitDepth).put("size", s.size)
        .put("explicit", s.explicit)

    fun song(o: JSONObject): Song? {
        val id = o.optString("id").ifEmpty { return null }
        return Song(
            id = id,
            title = o.optString("title"),
            artist = o.optString("artist"),
            artistId = o.optString("artistId").ifEmpty { null },
            album = o.optString("album"),
            albumId = o.optString("albumId").ifEmpty { null },
            coverArt = o.optString("coverArt").ifEmpty { null },
            duration = o.optInt("duration"),
            track = o.optInt("track"),
            disc = o.optInt("disc"),
            year = o.optInt("year"),
            suffix = o.optString("suffix").ifEmpty { null },
            bitRate = o.optInt("bitRate"),
            starred = o.optBoolean("starred"),
            channels = o.optInt("channels"),
            genre = o.optString("genre").ifEmpty { null },
            samplingRate = o.optInt("samplingRate"),
            bitDepth = o.optInt("bitDepth"),
            size = o.optLong("size"),
            explicit = o.optBoolean("explicit"),
        )
    }

    fun of(a: Album): JSONObject = JSONObject()
        .put("id", a.id).put("name", a.name).put("artist", a.artist).put("artistId", a.artistId ?: "")
        .put("coverArt", a.coverArt ?: "").put("songCount", a.songCount).put("duration", a.duration)
        .put("year", a.year).put("genre", a.genre ?: "").put("starred", a.starred)

    fun album(o: JSONObject): Album? {
        val id = o.optString("id").ifEmpty { return null }
        return Album(
            id = id,
            name = o.optString("name"),
            artist = o.optString("artist"),
            artistId = o.optString("artistId").ifEmpty { null },
            coverArt = o.optString("coverArt").ifEmpty { null },
            songCount = o.optInt("songCount"),
            duration = o.optInt("duration"),
            year = o.optInt("year"),
            genre = o.optString("genre").ifEmpty { null },
            starred = o.optBoolean("starred"),
        )
    }
}
