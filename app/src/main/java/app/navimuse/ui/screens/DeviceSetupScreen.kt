package app.navimuse.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.navimuse.data.DeviceSetup
import app.navimuse.data.Store
import app.navimuse.ui.AppViewModel
import app.navimuse.ui.components.CardTone
import app.navimuse.ui.components.FloatingTopBar
import app.navimuse.ui.components.InfoCard
import app.navimuse.ui.components.QrCode
import app.navimuse.ui.components.pageQrSize
import app.navimuse.update.Updater

/**
 * Set up another device in two scans: one installs NaviMuse (its download page), the other copies
 * what you tick of this phone's setup into it (AudioMuse-AI, TIDAL, Tidarr, NAS Trash, settings),
 * with or without your own Navidrome login.
 */
@Composable
fun DeviceSetupScreen(vm: AppViewModel, onBack: () -> Unit) {
    val login by vm.login.collectAsState()
    val audioMuse by vm.audioMuseLogin.collectAsState()
    val tidal by vm.tidalLogin.collectAsState()
    val tidarr by vm.tidarrLogin.collectAsState()
    val share by vm.shareLogin.collectAsState()
    var withLogin by remember { mutableStateOf(true) }
    var showing by remember { mutableStateOf(false) }
    var parts by remember { mutableStateOf(DeviceSetup.Part.entries.toSet()) }
    val code = remember(withLogin, parts, showing, login, audioMuse, tidal, tidarr, share) {
        if (!showing) return@remember null
        val me = login?.takeIf { withLogin }?.let { Store.Account(it.baseUrl, it.username, it.password) }
        vm.setupCode(me, parts)
    }

    // While the code (passwords and all) is up: no screenshots, and bright enough to scan.
    SecretCodeShowing(showing)

    Column(Modifier.fillMaxSize()) {
        FloatingTopBar("Set up another device", solid = true, onBack = onBack)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("1. Install NaviMuse", style = MaterialTheme.typography.titleLarge)
            Text(
                "On the other device, point the camera at this and open the link. Download the newest navimuse-1.0.….apk " +
                    "(not the watch one) and open it; if Android asks, allow installing from your browser. From then on it updates itself.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val page = "https://github.com/${Updater.REPO}/releases/latest"
            QrCode(page, 200.dp, Modifier.align(Alignment.CenterHorizontally))
            Text(page, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.align(Alignment.CenterHorizontally))

            Text("2. Copy this setup", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 12.dp))
            Text(
                "Open NaviMuse there and tap Copy from another device (on its sign-in screen, or in Settings), then point it at the code below.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Include my Navidrome login", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        if (withLogin) "The other device signs in as ${login?.username ?: "you"}."
                        else "The other device gets the server's address and signs in with its own account.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(withLogin, onCheckedChange = { withLogin = it })
            }
            Text("Copy these too", style = MaterialTheme.typography.titleSmall)
            SetupParts(vm, parts) { parts = it }
            Text(
                "Not copied: a custom theme or icon pack (they're per device), and downloads.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (code == null) {
                InfoCard(
                    title = "It holds your passwords",
                    body = "The code has the passwords for what's ticked above. Show it only to your own devices; it can't be screenshotted.",
                    icon = Icons.Filled.Lock,
                    tone = CardTone.WARNING,
                )
                Button(onClick = { showing = true }, modifier = Modifier.fillMaxWidth()) { Text("Show setup code") }
            } else {
                QrCode(code, pageQrSize(), Modifier.align(Alignment.CenterHorizontally))
                Text(
                    "Scan it with Copy from another device in NaviMuse there; the camera app won't do it. Leave this page and it's gone.",
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedButton(onClick = { showing = false }, modifier = Modifier.fillMaxWidth()) { Text("Hide") }
            }
        }
    }
}

/**
 * Tick boxes for what goes in a code besides the Navidrome login. What isn't set up on this phone
 * can't be ticked (and never goes in, whatever [chosen] says).
 */
@Composable
internal fun SetupParts(vm: AppViewModel, chosen: Set<DeviceSetup.Part>, onChange: (Set<DeviceSetup.Part>) -> Unit) {
    val here = setUpHere(vm)
    Column {
        DeviceSetup.Part.entries.forEach { part ->
            val able = part in here
            TickRow(
                title = part.label,
                detail = if (able) part.detail else "Not set up on this phone",
                on = able && part in chosen,
                enabled = able,
            ) { onChange(if (it) chosen + part else chosen - part) }
        }
    }
}

/** What this phone has to copy. */
@Composable
internal fun setUpHere(vm: AppViewModel): Set<DeviceSetup.Part> {
    val audioMuse by vm.audioMuseLogin.collectAsState()
    val tidal by vm.tidalLogin.collectAsState()
    val tidarr by vm.tidarrLogin.collectAsState()
    val share by vm.shareLogin.collectAsState()
    return buildSet {
        if (audioMuse != null) add(DeviceSetup.Part.AUDIOMUSE)
        if (tidal != null) add(DeviceSetup.Part.TIDAL)
        if (tidarr != null) add(DeviceSetup.Part.TIDARR)
        if (share != null) add(DeviceSetup.Part.SHARE)
        add(DeviceSetup.Part.SETTINGS)
    }
}

/** A tick box with a title and a line about it; the whole row can be tapped. */
@Composable
internal fun TickRow(title: String, detail: String?, on: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(on, enabled = enabled, role = Role.Checkbox, onValueChange = onChange).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Checkbox(on, onCheckedChange = null, enabled = enabled)
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

/** While [showing] a code with passwords in it: no screenshots, and the screen bright enough to scan. */
@Composable
internal fun SecretCodeShowing(showing: Boolean) {
    val activity = LocalContext.current.findActivity()
    DisposableEffect(showing) {
        val window = activity?.window
        val before = window?.attributes?.screenBrightness
        if (showing && window != null) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            window.attributes = window.attributes.apply { screenBrightness = 1f }
        }
        onDispose {
            if (showing && window != null) {
                window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                window.attributes = window.attributes.apply { screenBrightness = before ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
