package app.navimuse

import app.navimuse.net.Song
import app.navimuse.playback.Loudness
import app.navimuse.playback.LoudnessMeter
import app.navimuse.playback.VolumeBoost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

class LoudnessTest {
    /** A 1 kHz sine at [dbfs] in both channels, [seconds] long, fed to [meter]. */
    private fun sine(meter: LoudnessMeter, rate: Int, dbfs: Double, seconds: Double) {
        val amplitude = 10.0.pow(dbfs / 20)
        val frames = (rate * seconds).toInt()
        val chunk = 4096
        val buffer = FloatArray(chunk * 2)
        var done = 0
        while (done < frames) {
            val n = minOf(chunk, frames - done)
            for (i in 0 until n) {
                val v = (amplitude * sin(2 * PI * 1000.0 * (done + i) / rate)).toFloat()
                buffer[2 * i] = v
                buffer[2 * i + 1] = v
            }
            meter.add(buffer, n)
            done += n
        }
    }

    @Test
    fun aSineReadsAsEbuSays() {
        // EBU Tech 3341: a stereo 1 kHz sine at -23 dBFS is -23 LUFS.
        for (rate in listOf(44_100, 48_000)) {
            val meter = LoudnessMeter(rate, 2)
            sine(meter, rate, -23.0, 20.0)
            assertEquals("at $rate Hz", -23.0, meter.integrated()!!, 0.2)
            assertEquals(10.0.pow(-23.0 / 20).toFloat(), meter.peak, 0.001f)
        }
    }

    @Test
    fun quietPartsAndSilenceDontCount() {
        // EBU Tech 3341 case 3, shortened: -36, -23, -36 dBFS is still -23 LUFS.
        val meter = LoudnessMeter(48_000, 2)
        sine(meter, 48_000, -36.0, 5.0)
        sine(meter, 48_000, -23.0, 20.0)
        sine(meter, 48_000, -36.0, 5.0)
        sine(meter, 48_000, -200.0, 5.0)
        assertEquals(-23.0, meter.integrated()!!, 0.3)
    }

    @Test
    fun silenceHasNoLoudness() {
        val meter = LoudnessMeter(48_000, 2)
        meter.add(FloatArray(48_000 * 2), 48_000)
        assertNull(meter.integrated())
    }

    @Test
    fun loudSongsAreTurnedDownAndQuietOnesLeft() {
        assertEquals(10.0.pow(-6.0 / 20).toFloat(), Loudness.level(-10.0), 0.001f)
        assertEquals(1f, Loudness.level(-16.0), 0.001f)
        assertEquals("never turned up", 1f, Loudness.level(-30.0), 0.001f)
        assertEquals("never more than 18 dB down", 10.0.pow(-18.0 / 20).toFloat(), Loudness.level(10.0), 0.001f)
    }

    @Test
    fun quietAtmosIsTurnedUpToMatch() {
        fun db(level: Float) = 20 * kotlin.math.log10(level.toDouble())
        // Not measured yet: Atmos is mastered to -18, so 2 dB up. A device that plays it at -24: 8 dB.
        assertEquals(2.0, db(Loudness.dolbyLevel(null, match = true, extraDb = 0)), 0.01)
        assertEquals(8.0, db(Loudness.dolbyLevel(-24.0, match = true, extraDb = 0)), 0.01)
        assertEquals("a loud one is turned down", -6.0, db(Loudness.dolbyLevel(-10.0, match = true, extraDb = 0)), 0.01)
        assertEquals("never more than 10 dB by itself", 10.0, db(Loudness.dolbyLevel(-40.0, match = true, extraDb = 0)), 0.01)
        // Your own setting counts on top, and with Same volume off.
        assertEquals(12.0, db(Loudness.dolbyLevel(-24.0, match = true, extraDb = 4)), 0.01)
        assertEquals(4.0, db(Loudness.dolbyLevel(-24.0, match = false, extraDb = 4)), 0.01)
        assertEquals(1f, Loudness.dolbyLevel(-24.0, match = false, extraDb = 0), 0f)
        assertEquals(0, VolumeBoost.millibels(1f))
        assertEquals(0, VolumeBoost.millibels(0.5f))
        assertEquals(602, VolumeBoost.millibels(2f))
    }

    @Test
    fun anAtmosSongAndItsStereoCopyAreMeasuredApart() {
        Loudness.put("atmos", Loudness.Entry(-22.0, 0.5f, "album-a"))
        assertEquals(-22.0, Loudness.dolbyEntry("atmos", stereo = false)!!.lufs, 0.0)
        assertNull(Loudness.dolbyEntry("atmos", stereo = true))
    }

    private fun song(id: String, album: String?, track: Int, disc: Int = 1) =
        Song(id, "Song $id", "Artist", "ar", "Album", album, null, 200, track, disc, 2020, "flac", 900, false)

    @Test
    fun anAlbumInOrderIsKnown() {
        assertTrue(Loudness.follows(song("1", "al", 3), song("2", "al", 4)))
        assertTrue("the next disc", Loudness.follows(song("1", "al", 12, 1), song("2", "al", 1, 2)))
        assertFalse(Loudness.follows(song("1", "al", 3), song("2", "al", 5)))
        assertFalse(Loudness.follows(song("1", "al", 3), song("2", "other", 4)))
        assertFalse(Loudness.follows(song("1", null, 3), song("2", null, 4)))
    }

    @Test
    fun anAlbumKeepsItsOwnBalance() {
        Loudness.put("quiet", Loudness.Entry(-20.0, 0.5f, "album-x"))
        Loudness.put("loud", Loudness.Entry(-8.0, 1f, "album-x"))
        val album = Loudness.albumLufs("album-x")!!
        // Energy-averaged: nearer the loud song.
        assertTrue(album > -12 && album < -8)
        // In order, both play at the album's level; on their own, at their own.
        val quiet = song("quiet", "album-x", 1)
        assertEquals(Loudness.levelFor(quiet, inAlbumRun = true), Loudness.levelFor(song("loud", "album-x", 2), inAlbumRun = true), 0.0001f)
        assertEquals(1f, Loudness.levelFor(quiet, inAlbumRun = false), 0.0001f)
    }
}
