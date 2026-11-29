package app.navimuse.wear

import org.junit.Assert.assertEquals
import org.junit.Test

class NowPlayingTest {
    private fun song(playing: Boolean, positionMs: Long = 30_000, durationMs: Long = 120_000) =
        NowPlaying("s1", "Song", "Artist", "Album", playing, false, true, durationMs, positionMs, at = 1_000_000)

    @Test
    fun progressMovesOnWhilePlaying() {
        assertEquals(0.25f, song(playing = true).progressAt(1_000_000), 0.001f)
        assertEquals(0.5f, song(playing = true).progressAt(1_030_000), 0.001f)
        // Never past the end, or before the start if the clocks disagree.
        assertEquals(1f, song(playing = true).progressAt(9_000_000), 0.001f)
        assertEquals(0.25f, song(playing = true).progressAt(0), 0.001f)
    }

    @Test
    fun progressStaysPutWhilePaused() {
        assertEquals(0.25f, song(playing = false).progressAt(1_030_000), 0.001f)
    }

    @Test
    fun noLengthMeansNoProgress() {
        assertEquals(0f, song(playing = true, durationMs = 0).progressAt(1_030_000), 0.001f)
    }
}
