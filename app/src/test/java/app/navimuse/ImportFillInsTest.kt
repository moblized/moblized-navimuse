package app.navimuse

import app.navimuse.data.ImportFillIns
import app.navimuse.data.ImportFillIns.FillIn
import app.navimuse.data.WantedSong
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class ImportFillInsTest {
    private fun fill(id: String, key: String = "k1") =
        FillIn(id, WantedSong("Song $id", listOf("Artist"), 200, tidalId = id), key, "Road trip", sentAt = 1_000)

    @Before
    fun clear() = ImportFillIns.clear()

    @Test
    fun songsWaitForTheirPlaylist() {
        ImportFillIns.add(listOf(fill("1"), fill("2"), fill("9", key = "other")))
        // Sending again (the import page opened twice) doesn't double them.
        ImportFillIns.add(listOf(fill("1")))
        assertEquals(2, ImportFillIns.forImport("k1").size)

        // One came in before the playlist was saved: kept with its library copy.
        ImportFillIns.found(ImportFillIns.forImport("k1").first { it.tidalId == "1" }, "song-1")
        ImportFillIns.attach("k1", "pl-1")
        val waiting = ImportFillIns.forImport("k1")
        assertEquals(listOf("pl-1", "pl-1"), waiting.map { it.playlistId })
        assertEquals("song-1", waiting.first { it.tidalId == "1" }.songId)
        // The other import's song isn't touched.
        assertEquals(null, ImportFillIns.forImport("other").single().playlistId)

        ImportFillIns.remove(waiting)
        assertEquals(listOf("9"), ImportFillIns.all.value.map { it.tidalId })
    }

    @Test
    fun theListComesBackFromThePhone() {
        val list = listOf(fill("1").copy(playlistId = "pl", songId = "s"), fill("2"))
        assertEquals(list, ImportFillIns.fromJson(ImportFillIns.toJson(list)))
        assertEquals(emptyList<FillIn>(), ImportFillIns.fromJson("nope"))
    }
}
