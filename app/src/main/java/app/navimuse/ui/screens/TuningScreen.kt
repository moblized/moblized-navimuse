package app.navimuse.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings.ACTION_BLUETOOTH_SETTINGS
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import app.navimuse.playback.EarbudProfile
import app.navimuse.playback.Earbuds
import app.navimuse.playback.EqCurve
import app.navimuse.playback.HiFi
import app.navimuse.playback.Tuning
import app.navimuse.ui.AppViewModel
import app.navimuse.ui.icons.Icon
import java.util.Locale
import kotlin.math.pow

/** Earbud tuning: a correction for the earbuds, your own equalizer, and the Bluetooth codec. */
@Composable
fun TuningScreen(vm: AppViewModel, onBack: () -> Unit) {
    val settings by vm.settings.collectAsState()
    val name by Earbuds.name.collectAsState()
    val applied by Tuning.applied.collectAsState()
    val gains = Tuning.gains(settings.tuningGains)
    val curve = remember(settings.tuningProfile, gains) { Tuning.curve(settings.tuningProfile, gains) }
    val wanted = settings.tuningDevice.ifBlank { "WF-1000XM5" }
    LaunchedEffect(Unit) { Earbuds.look() }
    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("Earbud tuning") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
        )
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 32.dp)) {
            SwitchRow(
                "Tune my earbuds",
                when {
                    applied != null -> "On now, on $name."
                    settings.tuning && HiFi.active(settings) -> "Waiting: Hi-Fi mode leaves songs untouched."
                    settings.tuning && Tuning.fits(settings, name) -> "Nothing to change: pick a correction or move a slider."
                    settings.tuning -> "Waiting for $wanted. Other headphones and speakers aren't changed."
                    else -> "Off. When on, it's used only while music plays on $wanted."
                },
                settings.tuning,
            ) { on -> vm.updateSettings { it.copy(tuning = on) } }
            Note(
                "Songs play a little quieter with this on, so what it boosts can't distort. Set Sony's own equalizer to Off. " +
                    "Wavelet leaves NaviMuse alone while this is on, unless its Legacy mode is on: then use only one of them.",
            )
            if (name != null && !Tuning.fits(settings, name)) {
                TextButton(
                    onClick = { vm.updateSettings { it.copy(tuningDevice = name.orEmpty()) } },
                    modifier = Modifier.padding(horizontal = 8.dp),
                ) { Text("My WF-1000XM5 are called \"$name\"") }
            } else if (settings.tuningDevice.isNotBlank()) {
                TextButton(
                    onClick = { vm.updateSettings { it.copy(tuningDevice = "") } },
                    modifier = Modifier.padding(horizontal = 8.dp),
                ) { Text("Go back to any WF-1000XM5") }
            }

            Group("Correction")
            FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                EarbudProfile.entries.forEach { p ->
                    FilterChip(
                        selected = settings.tuningProfile == p,
                        onClick = { vm.updateSettings { it.copy(tuningProfile = p) } },
                        label = { Text(p.label) },
                    )
                }
            }
            Note("Whose measurements of the WF-1000XM5 it's based on (worked out by AutoEq). They differ, so keep the one that sounds best to you.")
            CurveGraph(curve)

            Group("Equalizer")
            Tuning.HZ.forEachIndexed { i, hz ->
                val label = if (hz >= 1000) "${hz / 1000} kHz" else "$hz Hz"
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.width(56.dp))
                    Slider(
                        value = gains[i],
                        onValueChange = { v ->
                            vm.updateSettings { s -> s.copy(tuningGains = Tuning.gains(Tuning.gains(s.tuningGains).toMutableList().also { it[i] = v })) }
                        },
                        valueRange = -Tuning.MAX_DB..Tuning.MAX_DB,
                        modifier = Modifier.weight(1f).semantics { contentDescription = label },
                    )
                    Text(
                        String.format(Locale.US, if (gains[i] == 0f) "%.1f" else "%+.1f", gains[i]),
                        style = MaterialTheme.typography.labelLarge,
                        textAlign = TextAlign.End,
                        modifier = Modifier.width(44.dp),
                    )
                }
            }
            if (gains.any { it != 0f }) {
                TextButton(
                    onClick = { vm.updateSettings { it.copy(tuningGains = emptyList()) } },
                    modifier = Modifier.padding(horizontal = 8.dp),
                ) { Text("Set all to 0") }
            }

            Group("Bluetooth codec")
            CodecSection(name)
        }
    }
}

@Composable
private fun Note(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

/** What the correction and equalizer do together, from bass to treble. */
@Composable
private fun CurveGraph(curve: EqCurve) {
    val points = remember(curve) { (0..120).map { curve.responseDb(20 * 1000.0.pow(it / 120.0)).toFloat() } }
    val line = MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.outlineVariant
    Canvas(
        Modifier.fillMaxWidth().height(120.dp).padding(horizontal = 16.dp, vertical = 8.dp)
            .semantics { contentDescription = "Graph of the change in sound from bass to treble" },
    ) {
        val range = maxOf(6f, points.maxOf { kotlin.math.abs(it) })
        fun y(db: Float) = size.height / 2 * (1 - db / range)
        drawLine(grid, Offset(0f, y(0f)), Offset(size.width, y(0f)), 1.dp.toPx())
        val path = Path()
        points.forEachIndexed { i, db ->
            val x = size.width * i / points.lastIndex
            if (i == 0) path.moveTo(x, y(db)) else path.lineTo(x, y(db))
        }
        drawPath(path, line, style = Stroke(2.dp.toPx()))
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        listOf("Bass", "Voices", "Treble").forEach {
            Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun CodecSection(name: String?) {
    val context = LocalContext.current
    val codec by Earbuds.codec.collectAsState()
    var allowed by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < 31 ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED,
        )
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it }
    Text(
        when {
            !Earbuds.canTellCodec -> "Needs Android 13 or newer"
            name == null -> "No Bluetooth headphones playing"
            codec != null -> codec.orEmpty()
            !allowed -> "Not allowed to see it yet"
            else -> "Not known yet: reconnect $name to see it"
        },
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.padding(horizontal = 16.dp),
    )
    Note(
        "LDAC carries the most detail. For it: in Sony's app, set Bluetooth Connection Quality to Prioritize Sound Quality, " +
            "then turn on LDAC for the earbuds in the phone's Bluetooth settings.",
    )
    Row(Modifier.padding(horizontal = 8.dp)) {
        if (Earbuds.canTellCodec && !allowed) {
            TextButton(onClick = { ask.launch(Manifest.permission.BLUETOOTH_CONNECT) }) { Text("Allow") }
        }
        TextButton(onClick = { runCatching { context.startActivity(Intent(ACTION_BLUETOOTH_SETTINGS)) } }) { Text("Bluetooth settings") }
    }
}
