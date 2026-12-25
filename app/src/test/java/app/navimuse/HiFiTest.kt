package app.navimuse

import app.navimuse.data.Settings
import app.navimuse.playback.HiFi
import org.junit.Assert.assertEquals
import org.junit.Test

class HiFiTest {
    @Test
    fun withoutADacNothingChanges() {
        val on = Settings(hiFi = true)
        assertEquals(false, HiFi.active(on))
        assertEquals(on, HiFi.heard(on))
    }
}
