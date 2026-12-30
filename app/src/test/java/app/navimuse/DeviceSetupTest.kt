package app.navimuse

import app.navimuse.data.DeviceSetup
import app.navimuse.data.DeviceSetup.Part
import app.navimuse.data.DeviceSetup.Server
import app.navimuse.data.DeviceSetup.Setup
import app.navimuse.data.Look
import app.navimuse.data.Quality
import app.navimuse.data.Settings
import app.navimuse.net.AudioMuseLogin
import app.navimuse.net.ShareLogin
import app.navimuse.net.TidalLogin
import app.navimuse.net.TidarrLogin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceSetupTest {
    private val everything = Setup(
        server = Server("http://192.168.0.26:4533", "me", "p@ss: wörd"),
        audioMuse = AudioMuseLogin("http://192.168.0.26:8000", "tok", ""),
        tidal = TidalLogin("client", "secret"),
        tidarr = TidarrLogin("http://192.168.0.26:8484", ""),
        share = ShareLogin("truenas.local", "Plex", "jellyfin/cashe/media/tidarr", "smbuser", "smbpass"),
    )

    @Test
    fun aSetupComesThroughTheCode() {
        val code = DeviceSetup.encode(everything)
        assertTrue(code.startsWith(DeviceSetup.PREFIX))
        // Small enough for a QR code a phone camera reads off a screen.
        assertTrue("code is ${code.length} long", code.length < 1500)
        val back = DeviceSetup.decode(code)!!
        assertEquals(everything.copy(settings = null), back.copy(settings = null))
        assertTrue(back.server!!.hasLogin)
    }

    @Test
    fun withoutTheLoginOnlyTheAddressGoes() {
        val back = DeviceSetup.decode(DeviceSetup.encode(Setup(server = Server("http://nas:4533", "", ""))))!!
        assertEquals("http://nas:4533", back.server!!.url)
        assertFalse(back.server!!.hasLogin)
        assertNull(back.tidal)
    }

    @Test
    fun settingsGoAcrossButTheThemeStays() {
        val mine = Settings(mixSize = 100, mobileQuality = Quality.HIGH, cacheDailyMixes = false, themeId = "my-theme", iconPack = "some.pack")
        val code = DeviceSetup.encode(Setup(settings = DeviceSetup.settingsJson(mine)))
        val there = DeviceSetup.applySettings(DeviceSetup.decode(code)!!.settings!!, Settings(themeId = "theirs"))
        assertEquals(100, there.mixSize)
        assertEquals(Quality.HIGH, there.mobileQuality)
        assertFalse(there.cacheDailyMixes)
        assertEquals(mine.look, there.look)
        // A custom theme and icon pack are per device.
        assertEquals("theirs", there.themeId)
        assertNull(there.iconPack)
    }

    @Test
    fun settingsAreSmallInTheCodeAndStillReplaceTheirs() {
        val mine = Settings(mixSize = 80, look = Look(gridColumns = 4))
        val code = DeviceSetup.encode(Setup(settings = DeviceSetup.settingsJson(mine)))
        assertTrue("code is ${code.length} long", code.length < 200)
        // What I left at the default goes back to it there, too.
        val theirs = Settings(mixSize = 20, scrobble = false, crossfadeSeconds = 9, autoDownloadPlaylists = setOf("x"), look = Look(gridColumns = 2, swipeArt = false))
        assertEquals(mine, DeviceSetup.applySettings(DeviceSetup.decode(code)!!.settings!!, theirs))
        assertEquals(Settings(), DeviceSetup.applySettings(DeviceSetup.settingsJson(Settings()), theirs))
    }

    @Test
    fun aCodeFromAnOlderVersionLeavesWhatItDoesNotSay() {
        val there = DeviceSetup.applySettings(org.json.JSONObject().put("mixSize", 100), Settings(crossfadeSeconds = 9))
        assertEquals(100, there.mixSize)
        assertEquals(9, there.crossfadeSeconds)
    }

    @Test
    fun onlyWhatWasPickedGoes() {
        val setup = everything.copy(settings = DeviceSetup.settingsJson(Settings()))
        assertEquals(Part.entries.toSet(), setup.parts)
        val back = DeviceSetup.decode(DeviceSetup.encode(setup.only(setOf(Part.TIDAL, Part.TIDARR))))!!
        assertEquals(setOf(Part.TIDAL, Part.TIDARR), back.parts)
        assertEquals(everything.tidal, back.tidal)
        assertEquals(everything.tidarr, back.tidarr)
        assertNull(back.audioMuse)
        assertNull(back.share)
        assertNull(back.settings)
        assertEquals(everything.server, back.server)
        // Each one alone is that one alone.
        Part.entries.forEach { assertEquals(setOf(it), DeviceSetup.decode(DeviceSetup.encode(setup.only(setOf(it))))!!.parts) }
    }

    @Test
    fun pickingSomethingNotSetUpAddsNothing() {
        val setup = Setup(tidal = TidalLogin("a", "b"))
        assertEquals(setOf(Part.TIDAL), setup.only(Part.entries.toSet()).parts)
        assertEquals(emptySet<Part>(), setup.only(setOf(Part.SHARE)).parts)
    }

    @Test
    fun anythingElseIsNotACode() {
        assertNull(DeviceSetup.decode("https://tidal.com/browse/track/1"))
        assertNull(DeviceSetup.decode(DeviceSetup.PREFIX + "not-base64!!"))
        // A code inside other text still reads.
        val code = DeviceSetup.encode(Setup(tidal = TidalLogin("a", "b")))
        assertEquals(TidalLogin("a", "b"), DeviceSetup.decode("Here: $code thanks")!!.tidal)
    }
}
