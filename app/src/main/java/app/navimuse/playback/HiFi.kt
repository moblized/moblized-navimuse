package app.navimuse.playback

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import app.navimuse.data.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Hi-Fi mode, while a USB DAC is plugged in: original files at their full bit depth, with nothing
 * that changes the sound.
 *
 * It leaves the DAC's own format to Android. An earlier version set the DAC to each song's sample
 * rate (AudioManager.setPreferredMixerAttributes), which gave bad sound, and none at all once
 * turned off, on a Galaxy S24 Ultra with a Fosi DS2. Don't bring that back without testing on a DAC.
 */
object HiFi {
    /** The USB DAC plugged in, by name; null without one. */
    private val _dac = MutableStateFlow<String?>(null)
    val dac: StateFlow<String?> = _dac.asStateFlow()

    private val music: AudioAttributes by lazy {
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
    }

    fun init(context: Context) {
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        audio.registerAudioDeviceCallback(
            object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = look(audio)
                override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = look(audio)
            },
            Handler(Looper.getMainLooper()),
        )
        look(audio)
    }

    private fun look(audio: AudioManager) {
        val usb = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET }
        if (usb != null && Build.VERSION.SDK_INT >= 34) runCatching { handBack(audio, usb) }
        _dac.value = usb?.let { it.productName?.toString()?.ifBlank { null } ?: "USB DAC" }
    }

    /** Drops a format an earlier version may have left the DAC set to. Nothing to do otherwise. */
    @RequiresApi(34)
    private fun handBack(audio: AudioManager, usb: AudioDeviceInfo) {
        if (audio.getPreferredMixerAttributes(music, usb) != null) audio.clearPreferredMixerAttributes(music, usb)
    }

    /** Turned on, and there's a DAC to play through. */
    fun active(settings: Settings): Boolean = settings.hiFi && _dac.value != null

    /** [settings] as they apply now: nothing that changes the sound while Hi-Fi mode is active. */
    fun heard(settings: Settings): Settings =
        if (active(settings)) settings.copy(sameVolume = false, crossfadeSeconds = 0) else settings
}

/**
 * The player's audio output: with Hi-Fi mode active ([full]), decoders give their full precision
 * instead of 16 bits. Asked for each song, so plugging in a DAC counts from the next one.
 */
@UnstableApi
class HiFiRenderers(context: Context, private val full: () -> Boolean) : DefaultRenderersFactory(context) {
    init {
        setEnableAudioFloatOutput(true)
    }

    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink {
        // As Media3 builds it, plus the earbud tuning. Full-precision sound skips it (Hi-Fi mode).
        val sink = DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
            .setAudioProcessors(arrayOf(TuningProcessor()))
            .build()
        return object : ForwardingAudioSink(sink) {
            override fun getFormatSupport(format: Format): Int =
                if (format.sampleMimeType == MimeTypes.AUDIO_RAW && format.pcmEncoding == C.ENCODING_PCM_FLOAT && !full()) {
                    AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING
                } else {
                    super.getFormatSupport(format)
                }
        }
    }
}
