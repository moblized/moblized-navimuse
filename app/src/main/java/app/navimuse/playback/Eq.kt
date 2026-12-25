package app.navimuse.playback

import app.navimuse.data.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** One equalizer filter: a bell, or a shelf below or above [hz]. */
data class EqBand(val type: Type, val hz: Double, val db: Double, val q: Double) {
    enum class Type { BELL, LOW_SHELF, HIGH_SHELF }

    /** Its coefficients at [rate] (b0, b1, b2, a1, a2), from the Audio EQ Cookbook, as AutoEq's are. */
    fun coefficients(rate: Int): DoubleArray {
        val a = 10.0.pow(db / 40)
        val w = 2 * PI * hz / rate
        val c = cos(w)
        val alpha = sin(w) / (2 * q)
        val s = 2 * sqrt(a) * alpha
        val (b, d) = when (type) {
            Type.BELL -> doubleArrayOf(1 + alpha * a, -2 * c, 1 - alpha * a) to doubleArrayOf(1 + alpha / a, -2 * c, 1 - alpha / a)
            Type.LOW_SHELF ->
                doubleArrayOf(a * ((a + 1) - (a - 1) * c + s), 2 * a * ((a - 1) - (a + 1) * c), a * ((a + 1) - (a - 1) * c - s)) to
                    doubleArrayOf((a + 1) + (a - 1) * c + s, -2 * ((a - 1) + (a + 1) * c), (a + 1) + (a - 1) * c - s)
            Type.HIGH_SHELF ->
                doubleArrayOf(a * ((a + 1) + (a - 1) * c + s), -2 * a * ((a - 1) + (a + 1) * c), a * ((a + 1) + (a - 1) * c - s)) to
                    doubleArrayOf((a + 1) - (a - 1) * c + s, 2 * ((a - 1) - (a + 1) * c), (a + 1) - (a - 1) * c - s)
        }
        return doubleArrayOf(b[0] / d[0], b[1] / d[0], b[2] / d[0], d[1] / d[0], d[2] / d[0])
    }
}

/** A set of filters, and how far the sound is turned down first so nothing they boost can clip. */
data class EqCurve(val bands: List<EqBand>) {
    /** The filters that can run at [rate] (one above what it can hold has nothing to do). */
    private fun usable(rate: Int) = bands.filter { it.db != 0.0 && it.hz < rate * 0.49 }

    /** How much it turns [hz] up or down (dB), without the preamp. */
    fun responseDb(hz: Double, rate: Int = 48000): Double = response(usable(rate).map { it.coefficients(rate) }, hz, rate)

    /** 0 or below: the reverse of its biggest boost. */
    fun preampDb(rate: Int): Double {
        val filters = usable(rate).map { it.coefficients(rate) }
        val top = minOf(20000.0, rate * 0.49)
        val peak = (0..STEPS).maxOf { response(filters, 20 * (top / 20).pow(it / STEPS.toDouble()), rate) }
        return -peak.coerceAtLeast(0.0)
    }

    fun coefficients(rate: Int): List<DoubleArray> = usable(rate).map { it.coefficients(rate) }

    private fun response(filters: List<DoubleArray>, hz: Double, rate: Int): Double {
        val w = 2 * PI * hz / rate
        return filters.sumOf { f ->
            fun power(x0: Double, x1: Double, x2: Double): Double {
                val re = x0 + x1 * cos(w) + x2 * cos(2 * w)
                val im = x1 * sin(w) + x2 * sin(2 * w)
                return re * re + im * im
            }
            10 * log10(power(f[0], f[1], f[2]) / power(1.0, f[3], f[4]))
        }
    }

    private companion object {
        const val STEPS = 400
    }
}

/**
 * Corrections for the Sony WF-1000XM5, each worked out by the AutoEq project from someone's
 * measurements of a pair (github.com/jaakkopasanen/AutoEq, MIT licence, (c) Jaakko Pasanen).
 * Measurements differ between rigs and pairs, so there's more than one to pick from.
 */
enum class EarbudProfile(val label: String, val bands: List<EqBand>) {
    ORATORY(
        "oratory1990",
        listOf(
            low(105, 5.4), bell(68, -4.8, 0.27), bell(1377, 2.6, 0.31), bell(1806, -3.5, 1.16), bell(6875, 1.8, 3.49),
            high(10000, 2.3), bell(3757, 0.3, 2.56), bell(5057, -0.7, 5.70), bell(449, 0.3, 4.15), bell(677, -0.2, 2.75),
        ),
    ),
    SUPER_REVIEW(
        "Super Review",
        listOf(
            low(105, -0.5), bell(177, -3.1, 0.66), bell(3325, 3.1, 1.04), bell(1125, 1.2, 1.73), bell(9771, -3.2, 5.41),
            high(10000, 4.4), bell(9484, -2.4, 5.08), bell(63, 0.2, 1.90), bell(516, -0.5, 2.20), bell(330, 0.2, 1.34),
        ),
    ),
    RTINGS(
        "Rtings",
        listOf(
            low(105, -1.0), bell(135, -3.3, 0.48), bell(540, 4.5, 1.53), bell(399, -0.9, 1.11), bell(927, 1.4, 1.60),
            high(10000, 4.8), bell(9764, -3.2, 3.87), bell(1975, -0.8, 3.15), bell(10000, 0.3, 3.43), bell(4313, -1.5, 6.00),
        ),
    ),
    NONE("None", emptyList()),
}

private fun low(hz: Int, db: Double) = EqBand(EqBand.Type.LOW_SHELF, hz.toDouble(), db, 0.70)
private fun high(hz: Int, db: Double) = EqBand(EqBand.Type.HIGH_SHELF, hz.toDouble(), db, 0.70)
private fun bell(hz: Int, db: Double, q: Double) = EqBand(EqBand.Type.BELL, hz.toDouble(), db, q)

/** Earbud tuning: a correction for the earbuds plus your own equalizer, only while they're playing. */
object Tuning {
    /** Your own equalizer's bands, an octave apart. */
    val HZ = listOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)

    /** The most a band goes up or down (dB). */
    const val MAX_DB = 6f

    /** What's applied to the sound now; null: nothing, and songs pass through untouched. */
    val applied = MutableStateFlow<EqCurve?>(null)

    /** [gains] made safe: one for each of [HZ], in half dB steps. */
    fun gains(gains: List<Float>): List<Float> =
        HZ.indices.map { i -> (Math.round((gains.getOrNull(i) ?: 0f).coerceIn(-MAX_DB, MAX_DB) * 2) / 2f) }

    fun curve(profile: EarbudProfile, gains: List<Float>): EqCurve = EqCurve(
        profile.bands + gains(gains).mapIndexedNotNull { i, db -> if (db == 0f) null else bell(HZ[i], db.toDouble(), 1.41) },
    )

    /** Whether [name] (what's playing) is the pair to tune: the one picked, else a WF-1000XM5. */
    fun fits(settings: Settings, name: String?): Boolean = when {
        name == null -> false
        settings.tuningDevice.isNotBlank() -> name == settings.tuningDevice
        else -> name.filter { it.isLetterOrDigit() }.contains("WF1000XM5", ignoreCase = true)
    }

    /** What should be applied with music playing on [output]; never in Hi-Fi mode, which leaves songs as they are. */
    fun wanted(settings: Settings, output: String?, hiFi: Boolean): EqCurve? =
        if (!settings.tuning || hiFi || !fits(settings, output)) null else curve(settings.tuningProfile, settings.tuningGains).takeIf { it.bands.isNotEmpty() }
}

/** Runs an [EqCurve] over interleaved samples. */
class EqFilter(curve: EqCurve, rate: Int, private val channels: Int) {
    private val filters = curve.coefficients(rate)
    private val gain = 10.0.pow(curve.preampDb(rate) / 20)
    private val z1 = DoubleArray(filters.size * channels)
    private val z2 = DoubleArray(filters.size * channels)

    /** One sample of [channel]. */
    fun process(sample: Double, channel: Int): Double {
        var x = sample * gain
        var i = channel
        for (f in filters.indices) {
            val c = filters[f]
            val y = c[0] * x + z1[i]
            z1[i] = c[1] * x - c[3] * y + z2[i]
            z2[i] = c[2] * x - c[4] * y
            x = y
            i += channels
        }
        return x
    }

    /** Lets a tail that has faded to nothing end, instead of being worked on forever. */
    fun settle() {
        for (i in z1.indices) {
            if (abs(z1[i]) < 1e-20) z1[i] = 0.0
            if (abs(z2[i]) < 1e-20) z2[i] = 0.0
        }
    }
}
