package app.navimuse

import app.navimuse.data.Settings
import app.navimuse.playback.HiFi
import app.navimuse.playback.HiFi.Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HiFiTest {
    private val dac = listOf(Mode(48000, 16), Mode(48000, 24), Mode(44100, 16), Mode(44100, 32), Mode(96000, 24), Mode(192000, 24))

    @Test
    fun theDacRunsAtTheSongsOwnRateWithTheMostBits() {
        assertEquals(Mode(44100, 32), HiFi.pick(dac, 44100))
        assertEquals(Mode(96000, 24), HiFi.pick(dac, 96000))
        // Not one it has: the nearest even multiple; never one that needs an uneven conversion.
        assertEquals(Mode(96000, 24), HiFi.pick(dac.filter { it.rate != 48000 }, 48000))
        assertNull(HiFi.pick(dac, 88200))
        assertNull(HiFi.pick(emptyList(), 44100))
    }

    @Test
    fun withoutADacNothingChanges() {
        val on = Settings(hiFi = true)
        assertEquals(false, HiFi.active(on))
        assertEquals(on, HiFi.heard(on))
    }

    @Test
    fun itSaysHowTheDacRuns() {
        assertEquals("44.1 kHz, 24-bit", HiFi.describe(Mode(44100, 24)))
        assertEquals("96 kHz, 32-bit", HiFi.describe(Mode(96000, 32)))
    }
}
