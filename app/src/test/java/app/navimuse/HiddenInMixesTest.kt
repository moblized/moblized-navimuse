package app.navimuse

import app.navimuse.mixes.HiddenInMixes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class HiddenInMixesTest {
    @Test
    fun aHiddenSongStaysOutOfThatMixOnly() {
        val dir = Files.createTempDirectory("hidden").toFile()
        HiddenInMixes.initIn(dir)
        val me = "me@nas"
        HiddenInMixes.hide(me, "dm:ar-hardy", "s1")
        HiddenInMixes.hide(me, "dm:ar-hardy", "s2")
        HiddenInMixes.hide(me, "dm:ar-hardy", "s2")
        assertTrue(HiddenInMixes.isHidden(me, "dm:ar-hardy", "s1"))
        assertFalse("another mix still plays it", HiddenInMixes.isHidden(me, "dm:ar-skillet", "s1"))
        assertFalse("another account still plays it", HiddenInMixes.isHidden("them@nas", "dm:ar-hardy", "s1"))
        assertEquals(setOf("s1", "s2"), HiddenInMixes.hiddenIn(me, "dm:ar-hardy"))
        assertEquals(2, HiddenInMixes.count(me))
        // Kept on the phone.
        assertTrue(File(dir, "daily-mix-hidden.json").readText().contains("s2"))

        // Undo.
        HiddenInMixes.unhide(me, "dm:ar-hardy", "s1")
        assertFalse(HiddenInMixes.isHidden(me, "dm:ar-hardy", "s1"))
        assertEquals(1, HiddenInMixes.count(me))

        // Bring them all back.
        HiddenInMixes.forget(me)
        assertEquals(0, HiddenInMixes.count(me))
        assertEquals(emptySet<String>(), HiddenInMixes.hiddenIn(me, "dm:ar-hardy"))
    }
}
