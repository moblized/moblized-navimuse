package app.navimuse

import app.navimuse.net.SubsonicClient
import org.junit.Assert.assertEquals
import org.junit.Test

class CoverSizeTest {
    @Test
    fun coversAreAskedForInAFewSizes() {
        // A row's 48 dp cover, a grid's 56 dp cover and the colour behind a page share one picture.
        assertEquals(300, SubsonicClient.coverSize(96))
        assertEquals(300, SubsonicClient.coverSize(147))
        assertEquals(300, SubsonicClient.coverSize(168))
        assertEquals(300, SubsonicClient.coverSize(300))
        assertEquals(600, SubsonicClient.coverSize(490))
        assertEquals(900, SubsonicClient.coverSize(900))
        // Never bigger than the biggest.
        assertEquals(900, SubsonicClient.coverSize(1440))
    }
}
