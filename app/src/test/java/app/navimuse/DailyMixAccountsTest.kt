package app.navimuse

import app.navimuse.mixes.DailyMixes
import app.navimuse.net.Album
import app.navimuse.net.Song
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.file.Files

class DailyMixAccountsTest {
    private fun saved(id: String) = DailyMixes.Saved(
        Album(id, "Album $id", "Artist", null, null, 10, 2400, 2020, null, false),
        listOf(Song("s$id", "Song", "Artist", null, "Album", id, null, 200, 1, 1, 2020, "flac", 900, false)),
    )

    @Test
    fun eachAccountKeepsItsOwnMixes() = runBlocking {
        val dir = Files.createTempDirectory("mixes").toFile()
        DailyMixes.initIn(dir, "me@nas")
        DailyMixes.keep(saved("mine"))
        DailyMixes.settle()

        // Someone else: their own (none yet).
        DailyMixes.use("them@nas")
        DailyMixes.settle()
        assertNull(DailyMixes.day.value)
        DailyMixes.keep(saved("theirs"))
        DailyMixes.settle()

        // Back: the same as before, not theirs.
        DailyMixes.use("me@nas")
        DailyMixes.settle()
        assertEquals("mine", DailyMixes.find("mine")?.album?.id)
        assertNull(DailyMixes.find("theirs"))

        // Removed from the phone: theirs are gone; mine stay.
        DailyMixes.forget("them@nas")
        DailyMixes.settle()
        DailyMixes.use("them@nas")
        DailyMixes.settle()
        assertNull(DailyMixes.day.value)
        DailyMixes.use("me@nas")
        DailyMixes.settle()
        assertEquals("mine", DailyMixes.find("mine")?.album?.id)

        // Signed out: nothing shown, nothing kept for no one.
        DailyMixes.use(null)
        assertEquals("", DailyMixes.account)
        DailyMixes.keep(saved("nobody"))
        assertNull(DailyMixes.day.value)
    }
}
