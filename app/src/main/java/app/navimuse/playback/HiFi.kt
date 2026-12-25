package app.navimuse.playback

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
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
 * Hi-Fi mode, while a USB DAC is plugged in: songs keep their full bit depth, and the DAC runs at
 * each song's own sample rate (Android 14 and newer) instead of Android converting it.
 *
 * It doesn't use Android's bit-perfect mode: that takes the volume away from the phone, so a DAC
 * without its own volume control would play at full blast.
 */
object HiFi {
    /** The USB DAC plugged in, by name; null without one. */
    private val _dac = MutableStateFlow<String?>(null)
    val dac: StateFlow<String?> = _dac.asStateFlow()

    /** What the DAC was set to for the song playing ("96 kHz, 32-bit"); null when it wasn't. */
    private val _output = MutableStateFlow<String?>(null)
    val output: StateFlow<String?> = _output.asStateFlow()

    private var device: AudioDeviceInfo? = null
    private var set: Mode? = null

    private val music: AudioAttributes by lazy {
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
    }

    /** A way the DAC can run. */
    data class Mode(val rate: Int, val bits: Int, val float: Boolean = false)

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
        if (usb?.id != device?.id) {
            set = null
            _output.value = null
        }
        device = usb
        _dac.value = usb?.let { it.productName?.toString()?.ifBlank { null } ?: "USB DAC" }
    }

    /** Turned on, and there's a DAC to play through. */
    fun active(settings: Settings): Boolean = settings.hiFi && _dac.value != null

    /** [settings] as they apply now: nothing that changes the sound while Hi-Fi mode is active. */
    fun heard(settings: Settings): Settings =
        if (active(settings)) settings.copy(sameVolume = false, crossfadeSeconds = 0) else settings

    /** The best of a DAC's [modes] for a song at [rate]: its own rate, else an even multiple, then the most bits. */
    fun pick(modes: List<Mode>, rate: Int): Mode? {
        val fits = modes.filter { it.rate == rate }
            .ifEmpty { modes.filter { it.rate % rate == 0 }.let { m -> m.filter { it.rate == m.minOf { x -> x.rate } } } }
        return fits.maxWithOrNull(compareBy({ it.bits }, { !it.float }))
    }

    /** A song at [rate] started playing: runs the DAC at that rate, if it can. */
    fun playing(context: Context, rate: Int) {
        val usb = device ?: return
        if (Build.VERSION.SDK_INT < 34 || rate <= 0) return
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        runCatching { setMode(audio, usb, rate) }
    }

    @RequiresApi(34)
    private fun setMode(audio: AudioManager, usb: AudioDeviceInfo, rate: Int) {
        val modes = audio.getSupportedMixerAttributes(usb)
            .filter { it.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_DEFAULT && it.format.channelCount == 2 }
            .mapNotNull { a -> modeOf(a.format)?.let { it to a } }
        val best = pick(modes.map { it.first }, rate)
        if (best == null) {
            // Not a rate the DAC has: Android's usual conversion.
            clear(audio, usb)
            return
        }
        if (best == set) return
        if (audio.setPreferredMixerAttributes(music, usb, modes.first { it.first == best }.second)) {
            set = best
            _output.value = describe(best)
        } else {
            _output.value = null
        }
    }

    /** Hi-Fi mode was turned off: the DAC goes back to how Android runs it. */
    fun stop(context: Context) {
        val usb = device ?: return
        if (Build.VERSION.SDK_INT < 34) return
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        runCatching { clear(audio, usb) }
    }

    @RequiresApi(34)
    private fun clear(audio: AudioManager, usb: AudioDeviceInfo) {
        if (set != null) audio.clearPreferredMixerAttributes(music, usb)
        set = null
        _output.value = null
    }

    private fun modeOf(f: AudioFormat): Mode? = when (f.encoding) {
        AudioFormat.ENCODING_PCM_16BIT -> Mode(f.sampleRate, 16)
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> Mode(f.sampleRate, 24)
        AudioFormat.ENCODING_PCM_32BIT -> Mode(f.sampleRate, 32)
        AudioFormat.ENCODING_PCM_FLOAT -> Mode(f.sampleRate, 32, float = true)
        else -> null
    }

    /** "44.1 kHz, 24-bit". */
    fun describe(m: Mode): String {
        val khz = if (m.rate % 1000 == 0) "${m.rate / 1000}" else "${m.rate / 1000.0}"
        return "$khz kHz, ${m.bits}-bit"
    }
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
