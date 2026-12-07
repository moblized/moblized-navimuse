package app.navimuse

import app.navimuse.data.DeviceSetup
import app.navimuse.data.Settings
import app.navimuse.net.Song
import app.navimuse.playback.Fade
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FadeTest {
    private fun song(id: String, albumId: String? = "al-$id", album: String = "Album $id", artist: String = "Artist") =
        Song(id, "Song $id", artist, "ar", album, albumId, null, 240, 1, 1, 2021, "flac", 900, false)

    private val plain: (Song) -> Boolean = { false }

    private fun fades(
        a: Song?,
        b: Song?,
        durationMs: Long = 240_000,
        seconds: Int = 5,
        albumsToo: Boolean = false,
        repeatOne: Boolean = false,
        untouched: (Song) -> Boolean = plain,
    ) = Fade.crossfades(a, b, durationMs, seconds, albumsToo, repeatOne, untouched)

    @Test
    fun songsFromDifferentAlbumsCrossfade() {
        assertTrue(fades(song("1"), song("2")))
        assertFalse("off", fades(song("1"), song("2"), seconds = 0))
        assertFalse("repeat one", fades(song("1"), song("2"), repeatOne = true))
        assertFalse("nothing next", fades(song("1"), null))
        assertFalse("the same song again", fades(song("1"), song("1")))
        assertFalse("too short for it", fades(song("1"), song("2"), durationMs = 12_000))
        assertFalse("Dolby passes through untouched", fades(song("1"), song("2"), untouched = { it.id == "2" }))
    }

    @Test
    fun anAlbumPlaysTheWayItWasMade() {
        val a = song("1", albumId = "live")
        val b = song("2", albumId = "live")
        assertFalse(fades(a, b))
        assertTrue("unless you want it", fades(a, b, albumsToo = true))
        // No album ids: the same album name and artist is the same album.
        assertFalse(fades(song("1", albumId = null, album = "Alive!"), song("2", albumId = null, album = "alive!")))
        assertTrue(fades(song("1", albumId = null, album = "Alive!"), song("2", albumId = null, album = "Alive!", artist = "Other")))
        assertTrue(fades(song("1", albumId = null, album = ""), song("2", albumId = null, album = "")))
    }

    @Test
    fun aCrossfadeKeepsTheSameLoudness() {
        assertEquals(0f, Fade.rising(0.0), 1e-6f)
        assertEquals(1f, Fade.rising(1.0), 1e-6f)
        assertEquals(1f, Fade.falling(0.0), 1e-6f)
        assertEquals(0f, Fade.falling(1.0), 1e-6f)
        for (i in 0..10) {
            val p = i / 10.0
            val power = Fade.rising(p) * Fade.rising(p) + Fade.falling(p) * Fade.falling(p)
            assertEquals("equal power at $p", 1f, power, 1e-5f)
        }
        assertEquals(1f, Fade.rising(3.0), 1e-6f)
        assertEquals(0.5f, Fade.eased(0.5), 1e-6f)
        assertEquals(1f, Fade.eased(1.0), 1e-6f)
        assertEquals(235_000L, Fade.startAt(240_000, 5))
    }

    @Test
    fun fadesGoToAnotherDeviceWithTheSetup() {
        val mine = Settings(crossfadeSeconds = 8, crossfadeAlbums = true, pauseFadeMs = 700)
        val there = DeviceSetup.applySettings(DeviceSetup.settingsJson(mine), Settings())
        assertEquals(8, there.crossfadeSeconds)
        assertTrue(there.crossfadeAlbums)
        assertEquals(700, there.pauseFadeMs)
    }
}
