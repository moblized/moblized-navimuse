package app.navimuse

import app.navimuse.data.Settings
import app.navimuse.playback.Earbuds
import app.navimuse.playback.EarbudProfile
import app.navimuse.playback.EqFilter
import app.navimuse.playback.Tuning
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin

class TuningTest {
    private val on = Settings(tuning = true)

    @Test
    fun theTurnDownMatchesAutoEqs() {
        // AutoEq's own preamps for these, which it rounds down a little.
        assertEquals(-2.6, Tuning.curve(EarbudProfile.ORATORY, emptyList()).preampDb(48000), 0.25)
        assertEquals(-4.4, Tuning.curve(EarbudProfile.SUPER_REVIEW, emptyList()).preampDb(48000), 0.25)
        assertEquals(-4.8, Tuning.curve(EarbudProfile.RTINGS, emptyList()).preampDb(48000), 0.25)
    }

    @Test
    fun aToneComesOutAsLoudAsTheCurveSaysAndNeverClips() {
        for (rate in listOf(44100, 48000, 96000)) {
            for (profile in EarbudProfile.entries) {
                val curve = Tuning.curve(profile, listOf(6f, 0f, -3f, 0f, 0f, 2f, 0f, 0f, 0f, 4f))
                for (hz in listOf(40.0, 100.0, 1000.0, 3300.0, 9000.0, 16000.0)) {
                    val filter = EqFilter(curve, rate, 2)
                    var peak = 0.0
                    var power = 0.0
                    for (i in 0 until rate) {
                        val x = sin(2 * PI * hz * i / rate)
                        val y = filter.process(x, 0)
                        filter.process(0.0, 1)
                        if (i >= rate / 2) {
                            peak = maxOf(peak, abs(y))
                            power += y * y
                        }
                    }
                    val expected = curve.responseDb(hz, rate) + curve.preampDb(rate)
                    assertEquals("$profile $hz at $rate", expected, 10 * log10(2 * power / (rate - rate / 2)), 0.05)
                    assertTrue(peak <= 1.01)
                }
            }
        }
    }

    @Test
    fun channelsDontMix() {
        val filter = EqFilter(Tuning.curve(EarbudProfile.ORATORY, emptyList()), 48000, 2)
        repeat(1000) {
            filter.process(sin(it / 5.0), 0)
            assertEquals(0.0, filter.process(0.0, 1), 0.0)
        }
    }

    @Test
    fun itOnlyTunesTheEarbuds() {
        assertNotNull(Tuning.wanted(on, "WF-1000XM5", hiFi = false))
        assertNotNull(Tuning.wanted(on, "LE_WF-1000XM5", hiFi = false))
        assertNull(Tuning.wanted(on, "Ram 3500", hiFi = false))
        assertNull(Tuning.wanted(on, "WH-1000XM5", hiFi = false))
        assertNull(Tuning.wanted(on, null, hiFi = false))
        assertNull(Tuning.wanted(on, "WF-1000XM5", hiFi = true))
        assertNull(Tuning.wanted(Settings(), "WF-1000XM5", hiFi = false))
        // Renamed: the one picked.
        assertNotNull(Tuning.wanted(on.copy(tuningDevice = "My buds"), "My buds", hiFi = false))
        assertNull(Tuning.wanted(on.copy(tuningDevice = "My buds"), "WF-1000XM5", hiFi = false))
        // Nothing to do: untouched.
        assertNull(Tuning.wanted(on.copy(tuningProfile = EarbudProfile.NONE), "WF-1000XM5", hiFi = false))
    }

    @Test
    fun gainsAreMadeSafe() {
        assertEquals(List(10) { 0f }, Tuning.gains(emptyList()))
        assertEquals(listOf(6f, -6f, 1.5f), Tuning.gains(listOf(20f, -9f, 1.4f)).take(3))
    }

    @Test
    fun itNamesTheCodec() {
        assertEquals("LDAC, 96 kHz, 24-bit", Earbuds.describe(4, 8, 2))
        assertEquals("AAC, 44.1 kHz, 16-bit", Earbuds.describe(1, 1, 1))
        assertEquals("Another codec", Earbuds.describe(99, 0, 0))
    }
}
