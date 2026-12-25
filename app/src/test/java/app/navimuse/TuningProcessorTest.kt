package app.navimuse

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import app.navimuse.playback.EarbudProfile
import app.navimuse.playback.Tuning
import app.navimuse.playback.TuningProcessor
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class TuningProcessorTest {
    @After
    fun off() {
        Tuning.applied.value = null
    }

    private fun processor() = TuningProcessor().apply {
        configure(AudioFormat(48000, 2, C.ENCODING_PCM_16BIT))
        flush()
    }

    private fun tone(from: Int, frames: Int, level: Int) = ShortArray(frames * 2) { (level * sin(2 * PI * 200 * (from + it / 2) / 48000)).toInt().toShort() }

    private fun TuningProcessor.run(samples: ShortArray): ShortArray {
        val input = ByteBuffer.allocateDirect(samples.size * 2).order(ByteOrder.nativeOrder())
        input.asShortBuffer().put(samples)
        queueInput(input)
        assertEquals(0, input.remaining())
        val out = output.asShortBuffer()
        return ShortArray(out.remaining()).also { out.get(it) }
    }

    @Test
    fun withNothingAppliedSamplesAreUntouched() {
        val samples = tone(0, 1000, 32767)
        assertArrayEquals(samples, processor().run(samples))
    }

    @Test
    fun turningItOnAndOffWhileASongPlaysDoesntClick() {
        val p = processor()
        val level = 16000
        val out = ArrayList<Short>()
        for (block in 0 until 60) {
            if (block == 20) Tuning.applied.value = Tuning.curve(EarbudProfile.ORATORY, listOf(6f, 6f))
            if (block == 40) Tuning.applied.value = null
            p.run(tone(block * 480, 480, level)).forEachIndexed { i, s -> if (i % 2 == 0) out += s }
        }
        // The biggest step a 200 Hz tone this loud makes from one sample to the next, and a little more.
        val step = level * 2 * PI * 200 / 48000 * 1.3
        assertTrue(out.zipWithNext().all { (a, b) -> abs(a - b) <= step })
        // Off again: untouched again.
        assertArrayEquals(tone(59 * 480, 480, level), p.run(tone(59 * 480, 480, level)))
    }

    @Test
    fun songsThatArentSixteenBitAreLeftAlone() {
        val p = TuningProcessor()
        p.configure(AudioFormat(96000, 2, C.ENCODING_PCM_FLOAT))
        assertEquals(false, p.isActive)
    }
}
