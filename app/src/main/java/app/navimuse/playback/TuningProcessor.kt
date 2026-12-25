package app.navimuse.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer

/**
 * Puts [Tuning.applied] on the player's sound. Follows changes while a song plays, blending from
 * the old sound to the new one so there's no click. With nothing applied, samples pass unchanged.
 */
@UnstableApi
class TuningProcessor : BaseAudioProcessor() {
    private var curve: EqCurve? = null
    private var filter: EqFilter? = null
    private var before: EqFilter? = null
    private var blendAt = 0
    private var blendFrames = 0
    private var seed = 0x2545F491

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat =
        if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) inputAudioFormat else AudioFormat.NOT_SET

    override fun onFlush() {
        before = null
        blendFrames = 0
        curve = Tuning.applied.value
        filter = make(curve)
    }

    override fun onReset() {
        curve = null
        filter = null
        before = null
        blendFrames = 0
    }

    private fun make(c: EqCurve?): EqFilter? =
        if (c == null || inputAudioFormat.sampleRate <= 0) null else EqFilter(c, inputAudioFormat.sampleRate, inputAudioFormat.channelCount)

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        if (size == 0) return
        val out = replaceOutputBuffer(size)
        val next = Tuning.applied.value
        // One change at a time: a newer one waits for this blend to end.
        if (next != curve && blendFrames == 0) {
            before = filter
            curve = next
            filter = make(next)
            blendAt = 0
            blendFrames = (inputAudioFormat.sampleRate / 25).coerceAtLeast(1)
        }
        if (filter == null && blendFrames == 0) {
            out.put(inputBuffer)
            out.flip()
            return
        }
        val channels = inputAudioFormat.channelCount
        repeat(size / (2 * channels)) {
            for (c in 0 until channels) {
                val x = inputBuffer.short.toDouble()
                var y = filter?.process(x, c) ?: x
                if (blendFrames > 0) {
                    val old = before?.process(x, c) ?: x
                    val p = blendAt / blendFrames.toDouble()
                    y = old + (y - old) * p
                }
                // Dither: rounding back to 16 bits becomes a faint even hiss, not distortion.
                val rounded = Math.floor(y + 0.5 + random() - random()).toInt()
                out.putShort(rounded.coerceIn(-32768, 32767).toShort())
            }
            if (blendFrames > 0 && ++blendAt >= blendFrames) {
                blendFrames = 0
                before = null
            }
        }
        filter?.settle()
        out.flip()
    }

    /** 0 to 1. */
    private fun random(): Double {
        seed = seed xor (seed shl 13)
        seed = seed xor (seed ushr 17)
        seed = seed xor (seed shl 5)
        return (seed ushr 1) / 2147483648.0
    }
}
