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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material3.Button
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.navimuse.ui.AppViewModel
import app.navimuse.ui.components.CardTone
import app.navimuse.ui.components.FloatingTopBar
import app.navimuse.ui.components.InfoCard
import app.navimuse.ui.components.QrCode
import app.navimuse.ui.icons.Icon
import app.navimuse.update.Updater

/**
 * Set up another device in two scans: one installs NaviMuse (its download page), the other copies
 * this phone's setup into it (logins, AudioMuse-AI, TIDAL, Tidarr, NAS Trash, settings), with or
 * without your own Navidrome login.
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
    val code = remember(withLogin, showing, login, audioMuse, tidal, tidarr, share) { if (showing) vm.setupCode(withLogin) else null }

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
            Included(if (withLogin) "Navidrome login (${login?.username})" else "Navidrome address", true)
            Included("AudioMuse-AI", audioMuse != null)
            Included("TIDAL app", tidal != null)
            Included("Tidarr", tidarr != null)
            Included("Music folder for the Trash (NAS)", share != null)
            Included("Settings and the look you've set", true)
            Text(
                "Not copied: a custom theme or icon pack (they're per device), and downloads.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (code == null) {
                InfoCard(
                    title = "It holds your passwords",
                    body = "The code has the passwords for what's listed above. Show it only to your own devices; it can't be screenshotted.",
                    icon = Icons.Filled.Lock,
                    tone = CardTone.WARNING,
                )
                Button(onClick = { showing = true }, modifier = Modifier.fillMaxWidth()) { Text("Show setup code") }
            } else {
                QrCode(code, 300.dp, Modifier.align(Alignment.CenterHorizontally))
                Text(
                    "Scan it from the other device. Leave this page and it's gone.",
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

@Composable
private fun Included(label: String, yes: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(
            if (yes) Icons.Filled.CheckCircle else Icons.Filled.RemoveCircleOutline,
            null,
            tint = if (yes) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            if (yes) label else "$label (not set up here)",
            style = MaterialTheme.typography.bodyMedium,
            color = if (yes) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        )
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
