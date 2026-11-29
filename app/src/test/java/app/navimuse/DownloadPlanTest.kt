package app.navimuse

import app.navimuse.data.SongCopies
import app.navimuse.downloads.DownloadPlan
import app.navimuse.downloads.Downloads
import app.navimuse.net.Song
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadPlanTest {
    private fun song(id: String, title: String = "Mein Land", seconds: Int = 220) =
        Song(id, title, "Rammstein", "ar", "Album", "al", null, seconds, 1, 1, 2011, "flac", 900, false)

    private class Run(val plan: DownloadPlan.Plan, val probed: List<String>, val looked: List<String>, val marked: List<String>)

    /**
     * Plans [songs]. [states]: downloads so far. [ghosts]: known not to play. [gone]: files that
     * won't play when tried. [copies]: the copy that plays for a song, if any.
     */
    private fun plan(
        songs: List<Song>,
        states: Map<String, Downloads.State> = emptyMap(),
        ghosts: Set<String> = emptySet(),
        gone: Set<String> = emptySet(),
        copies: Map<String, Song> = emptyMap(),
        deleted: Set<String> = emptySet(),
    ): Run = runBlocking {
        val probed = ArrayList<String>()
        val looked = ArrayList<String>()
        val marked = ArrayList<String>()
        val plan = DownloadPlan.make(
            songs,
            state = { states[it] },
            deleted = { it.id in deleted },
            isGhost = { it.id in ghosts || it.id in marked },
            whyNot = { s -> probed += s.id; if (s.id in gone) "its file is gone" else null },
            markGhost = { s, _ -> marked += s.id },
            copyFor = { s -> looked += s.id; copies[s.id] },
        )
        Run(plan, probed, looked, marked)
    }

    @Test
    fun songsThatPlayGoStraightThrough() {
        val r = plan(listOf(song("a"), song("b")))
        assertEquals(listOf("a", "b"), r.plan.songs.map { it.id })
        // Nothing is asked of the server for them.
        assertTrue(r.probed.isEmpty() && r.looked.isEmpty())
        assertTrue(r.plan.wontDownload.isEmpty() && r.plan.clear.isEmpty())
    }

    @Test
    fun aGhostIsSwappedForACopyThatPlays() {
        val copy = song("copy")
        val r = plan(listOf(song("ghost")), states = mapOf("ghost" to Downloads.State.FAILED), ghosts = setOf("ghost"), copies = mapOf("ghost" to copy))
        assertEquals(listOf("copy"), r.plan.songs.map { it.id })
        // Its failed download goes: it would only fail again.
        assertEquals(listOf("ghost"), r.plan.clear)
        assertEquals(listOf("ghost"), r.plan.fine)
    }

    @Test
    fun aGhostWithNoCopyWontDownload() {
        val r = plan(listOf(song("ghost"), song("b")), states = mapOf("ghost" to Downloads.State.FAILED), ghosts = setOf("ghost"))
        assertEquals(listOf("b"), r.plan.songs.map { it.id })
        assertEquals(listOf("ghost"), r.plan.wontDownload.map { it.id })
        assertEquals(listOf("ghost"), r.plan.clear)
        assertFalse("ghost" in r.plan.fine)
    }

    @Test
    fun aFailedDownloadWhoseFilePlaysIsTriedAgain() {
        // It failed for another reason (the connection, say): no copy is looked for.
        val r = plan(listOf(song("a")), states = mapOf("a" to Downloads.State.FAILED))
        assertEquals(listOf("a"), r.plan.songs.map { it.id })
        assertEquals(listOf("a"), r.probed)
        assertTrue(r.looked.isEmpty() && r.marked.isEmpty() && r.plan.clear.isEmpty())
    }

    @Test
    fun aFailedDownloadWhoseFileIsGoneBecomesAGhost() {
        val copy = song("copy")
        val r = plan(listOf(song("a")), states = mapOf("a" to Downloads.State.FAILED), gone = setOf("a"), copies = mapOf("a" to copy))
        assertEquals(listOf("a"), r.marked)
        assertEquals(listOf("copy"), r.plan.songs.map { it.id })
        assertEquals(listOf("a"), r.plan.clear)
    }

    @Test
    fun aGhostAlreadyOnThePhoneIsLeftBe() {
        // Downloaded before its file went: it still plays from the phone.
        val r = plan(listOf(song("ghost")), states = mapOf("ghost" to Downloads.State.DONE), ghosts = setOf("ghost"))
        assertEquals(listOf("ghost"), r.plan.songs.map { it.id })
        assertTrue(r.looked.isEmpty() && r.plan.clear.isEmpty() && r.plan.wontDownload.isEmpty())
    }

    @Test
    fun aGhostWhoseFileCameBackDownloadsItself() {
        val ghost = song("ghost")
        val r = plan(listOf(ghost), states = mapOf("ghost" to Downloads.State.FAILED), ghosts = setOf("ghost"), copies = mapOf("ghost" to ghost))
        assertEquals(listOf("ghost"), r.plan.songs.map { it.id })
        // Its own download is tried again, not cleared.
        assertTrue(r.plan.clear.isEmpty())
    }

    @Test
    fun deletedSongsAreLeftOut() {
        val r = plan(listOf(song("deleted"), song("b")), ghosts = setOf("deleted"), deleted = setOf("deleted"))
        assertEquals(listOf("b"), r.plan.songs.map { it.id })
        assertTrue(r.looked.isEmpty() && r.plan.wontDownload.isEmpty())
    }

    @Test
    fun twoFavouritesWithTheSameCopyDownloadItOnce() {
        val copy = song("copy")
        val r = plan(listOf(song("g1"), song("g2")), ghosts = setOf("g1", "g2"), copies = mapOf("g1" to copy, "g2" to copy))
        assertEquals(listOf("copy"), r.plan.songs.map { it.id })
    }

    @Test
    fun copiesKeepTheSameLength() {
        assertTrue(SongCopies.closeLength(220, 223))
        assertTrue(SongCopies.closeLength(0, 300))
        assertFalse(SongCopies.closeLength(220, 290))
    }
}
