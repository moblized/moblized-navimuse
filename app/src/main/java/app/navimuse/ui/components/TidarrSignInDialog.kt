package app.navimuse.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Key
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.navimuse.ui.AppViewModel
import app.navimuse.ui.AppViewModel.TidarrSignIn
import app.navimuse.ui.icons.Icon

/**
 * Signing Tidarr in to TIDAL again, from the phone: why it's needed, then TIDAL's link to approve
 * Tidarr (like signing in a TV), then the downloads that waited go.
 */
@Composable
fun TidarrSignInDialog(vm: AppViewModel) {
    val state by vm.tidarrSignIn.collectAsStateWithLifecycle()
    val now = state ?: return
    val uri = LocalUriHandler.current
    var opened by remember(now) { mutableStateOf(false) }
    val waiting = now is TidarrSignIn.Starting || now is TidarrSignIn.Approve

    // The link opens by itself the first time, so it's one tap from the download to approving.
    LaunchedEffect(now) {
        if (now is TidarrSignIn.Approve && !opened) {
            opened = true
            runCatching { uri.openUri(now.link) }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!waiting) vm.closeTidarrSignIn() },
        properties = DialogProperties(dismissOnClickOutside = !waiting),
        icon = { Icon(if (now is TidarrSignIn.Done) Icons.Filled.CheckCircle else Icons.Filled.Key, null) },
        title = {
            Text(
                when (now) {
                    is TidarrSignIn.Needed, is TidarrSignIn.Starting -> "Sign Tidarr in to TIDAL"
                    is TidarrSignIn.Approve -> "Approve Tidarr on TIDAL"
                    is TidarrSignIn.Done -> "Tidarr is signed in to TIDAL"
                    is TidarrSignIn.Failed -> "Tidarr isn't signed in yet"
                },
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (now) {
                    is TidarrSignIn.Needed -> {
                        Text(now.reason)
                        Text(
                            "Tidarr can't check or download anything from TIDAL until it signs in again. NaviMuse can do " +
                                "that from here: TIDAL shows a page where you approve Tidarr, like signing in a TV.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    is TidarrSignIn.Starting -> Waiting("Asking TIDAL for a sign-in link…")
                    is TidarrSignIn.Approve -> {
                        Text("On TIDAL's page, sign in if it asks, then approve the device. Be quick: the link only waits about a minute.")
                        SelectionContainer { Text(now.link, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium) }
                        Waiting("Waiting for you to approve it…")
                    }
                    is TidarrSignIn.Done -> Text(
                        when (now.sending) {
                            0 -> "Downloads work again."
                            1 -> "Downloads work again. Sending the one that waited…"
                            else -> "Downloads work again. Sending the ${now.sending} that waited…"
                        },
                    )
                    is TidarrSignIn.Failed -> Text(now.reason)
                }
            }
        },
        confirmButton = {
            when (now) {
                is TidarrSignIn.Needed -> Button(onClick = vm::signTidarrInToTidal) { Text("Sign in") }
                is TidarrSignIn.Approve -> Button(onClick = { runCatching { uri.openUri(now.link) } }) {
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, null, Modifier.size(18.dp))
                    Text("  Open TIDAL")
                }
                is TidarrSignIn.Failed -> Button(onClick = vm::signTidarrInToTidal) { Text("Try again") }
                is TidarrSignIn.Done -> Button(onClick = vm::closeTidarrSignIn) { Text("OK") }
                is TidarrSignIn.Starting -> {}
            }
        },
        dismissButton = {
            if (now !is TidarrSignIn.Done) {
                TextButton(onClick = vm::closeTidarrSignIn) { Text(if (waiting) "Cancel" else "Not now") }
            }
        },
    )
}

@Composable
private fun Waiting(text: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
