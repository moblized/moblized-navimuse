package app.navimuse.playback

import android.bluetooth.BluetoothCodecStatus
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The Bluetooth earbuds, headphones or speaker music plays on, and the codec it's sent with. */
object Earbuds {
    /** By name; null when music plays on something else. */
    private val _name = MutableStateFlow<String?>(null)
    val name: StateFlow<String?> = _name.asStateFlow()

    /**
     * "LDAC, 96 kHz, 24-bit"; null until Android says. It only says when the codec is set, so
     * after NaviMuse starts it's unknown until the earbuds connect again.
     */
    private val _codec = MutableStateFlow<String?>(null)
    val codec: StateFlow<String?> = _codec.asStateFlow()

    private val main = Handler(Looper.getMainLooper())
    private var audio: AudioManager? = null

    /** Whether this Android can tell apps the codec at all. */
    val canTellCodec: Boolean get() = Build.VERSION.SDK_INT >= 33

    fun init(context: Context) {
        val manager = context.getSystemService(AudioManager::class.java) ?: return
        audio = manager
        manager.registerAudioDeviceCallback(
            object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = changed()
                override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = changed()
            },
            main,
        )
        look()
        if (Build.VERSION.SDK_INT >= 33) listenForCodec(context)
    }

    /** Android moves the music a moment after a device comes or goes, so look again then. */
    private fun changed() {
        look()
        main.postDelayed(::look, 1500)
    }

    /** Sees what music plays on now. */
    fun look() {
        val manager = audio ?: return
        val found = runCatching {
            val devices = if (Build.VERSION.SDK_INT >= 33) {
                manager.getAudioDevicesForAttributes(
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build(),
                )
            } else {
                manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
            }
            devices.firstOrNull { isBluetooth(it.type) }?.productName?.toString()?.ifBlank { null }
        }.getOrNull()
        if (found != _name.value) {
            if (found == null) _codec.value = null
            _name.value = found
        }
    }

    private fun isBluetooth(type: Int) = type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
        type == AudioDeviceInfo.TYPE_BLE_HEADSET || type == AudioDeviceInfo.TYPE_BLE_SPEAKER

    @RequiresApi(33)
    private fun listenForCodec(context: Context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val config = runCatching {
                    intent.getParcelableExtra(BluetoothCodecStatus.EXTRA_CODEC_STATUS, BluetoothCodecStatus::class.java)?.codecConfig
                }.getOrNull() ?: return
                _codec.value = describe(config.codecType, config.sampleRate, config.bitsPerSample)
            }
        }
        // Only Android itself can send this one. It reaches NaviMuse once Nearby devices is allowed.
        ContextCompat.registerReceiver(context, receiver, IntentFilter(CODEC_CHANGED), ContextCompat.RECEIVER_EXPORTED)
    }

    /** From Android's numbers for a codec, its sample rate and its bits. */
    fun describe(type: Int, rate: Int, bits: Int): String = listOfNotNull(
        when (type) {
            0 -> "SBC"
            1 -> "AAC"
            2 -> "aptX"
            3 -> "aptX HD"
            4 -> "LDAC"
            5 -> "LC3"
            6 -> "Opus"
            else -> "Another codec"
        },
        when (rate) {
            1 -> "44.1 kHz"
            2 -> "48 kHz"
            4 -> "88.2 kHz"
            8 -> "96 kHz"
            16 -> "176.4 kHz"
            32 -> "192 kHz"
            else -> null
        },
        when (bits) {
            1 -> "16-bit"
            2 -> "24-bit"
            4 -> "32-bit"
            else -> null
        },
    ).joinToString(", ")

    private const val CODEC_CHANGED = "android.bluetooth.a2dp.profile.action.CODEC_CONFIG_CHANGED"
}
