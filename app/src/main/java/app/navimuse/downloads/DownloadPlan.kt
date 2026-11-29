package app.navimuse.downloads

import app.navimuse.net.Song

/**
 * Which songs to download, when some of them won't play. A song whose file Navidrome can't open
 * (a ghost song, or one whose download failed for that reason) is swapped for another copy in
 * your library that plays; one with no such copy is set apart as won't download. Either way its
 * failed download, which holds nothing, is cleared, so it isn't tried again and again.
 */
object DownloadPlan {
    data class Plan(
        /** To download: the songs asked for, with another copy in place of any whose file won't play. */
        val songs: List<Song>,
        /** Won't download: Navidrome can't open their files, and no other copy plays. */
        val wontDownload: List<Song>,
        /** Ids of the songs asked for that are fine now (themselves, or through another copy). */
        val fine: List<String>,
        /** Failed downloads to clear. */
        val clear: List<String>,
    )

    /**
     * Plans downloading [songs]. [state]: each song's download so far, if it has one. [deleted]:
     * songs you deleted, left out. [whyNot]: why a song's file won't play (null: it plays, or the
     * server can't say). [copyFor]: another copy of a song that plays (or the song itself, if its
     * file came back), or null.
     */
    suspend fun make(
        songs: List<Song>,
        state: (String) -> Downloads.State?,
        deleted: (Song) -> Boolean,
        isGhost: (Song) -> Boolean,
        whyNot: suspend (Song) -> String?,
        markGhost: (Song, String) -> Unit,
        copyFor: suspend (Song) -> Song?,
    ): Plan {
        val out = ArrayList<Song>()
        val wont = ArrayList<Song>()
        val fine = ArrayList<String>()
        val clear = ArrayList<String>()
        for (s in songs.distinctBy { it.id }) {
            if (deleted(s)) continue
            val st = state(s.id)
            val failed = st == Downloads.State.FAILED
            // Already on the phone, or on its way: leave it be.
            if (st != null && !failed) {
                out += s
                fine += s.id
                continue
            }
            if (!isGhost(s)) {
                if (!failed) {
                    out += s
                    fine += s.id
                    continue
                }
                // Its download failed: is its file the trouble, or was it the connection?
                val why = whyNot(s)
                if (why == null) {
                    out += s
                    fine += s.id
                    continue
                }
                markGhost(s, why)
            }
            val copy = copyFor(s)
            if (copy != null) {
                out += copy
                fine += s.id
                if (failed && copy.id != s.id) clear += s.id
            } else {
                wont += s
                if (failed) clear += s.id
            }
        }
        return Plan(out.distinctBy { it.id }, wont, fine, clear)
    }
}
