package app.navimuse.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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

/**
 * Who one code is for: an [account] kept on this phone (the code signs their phone in too), or
 * everyone else picked ([account] null): this phone doesn't have their passwords, so that code only
 * adds the logins, and the same one does for all of them.
 */
private data class Receiver(val names: List<String>, val account: Store.Account?)

/**
 * Copies logins from the admin's phone to other accounts' phones: tick the logins, tick the
 * accounts (every one on your Navidrome is listed), then show each its code to scan. A code only ever holds that one account's
 * Navidrome login, never yours or another account's.
 */
@Composable
fun CopyLoginsScreen(vm: AppViewModel, onBack: () -> Unit) {
    val login by vm.login.collectAsState()
    val accounts by vm.accounts.collectAsState()
    val isAdmin by vm.isAdmin.collectAsState()
    val here = setUpHere(vm)
    val others = accounts.filterNot { it.username == login?.username && it.baseUrl == login?.baseUrl }

    var parts by remember { mutableStateOf(emptySet<DeviceSetup.Part>()) }
    var keys by remember { mutableStateOf(emptySet<String>()) }
    var names by remember { mutableStateOf(emptySet<String>()) }
    var users by remember { mutableStateOf<List<String>?>(null) }
    var loading by remember { mutableStateOf(true) }
    var tries by remember { mutableIntStateOf(0) }
    // Which code is up (-1: none, still picking).
    var at by remember { mutableIntStateOf(-1) }

    // Only for an admin: gone if the account in use changes to one that isn't.
    LaunchedEffect(isAdmin) { if (isAdmin == false) onBack() }

    LaunchedEffect(login, tries) {
        loading = true
        users = vm.navidromeUserNames()
        loading = false
    }

    // Accounts on the server that aren't kept on this phone.
    val elsewhere = users.orEmpty().filter { u ->
        !u.equals(login?.username, ignoreCase = true) && others.none { it.baseUrl == login?.baseUrl && it.username.equals(u, ignoreCase = true) }
    }
    val picked = parts intersect here
    val receivers = others.filter { it.key in keys }.map { Receiver(listOf(it.username), it) } +
        listOfNotNull(elsewhere.filter { it in names }.takeIf { it.isNotEmpty() }?.let { Receiver(it, null) })
    val now = receivers.getOrNull(at)
    SecretCodeShowing(now != null)
    BackHandler(enabled = now != null) { at = -1 }

    Column(Modifier.fillMaxSize()) {
        FloatingTopBar("Copy logins to accounts", solid = true, onBack = { if (now != null) at = -1 else onBack() })
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (now == null) {
                Text(
                    "Puts your logins on other people's phones. Every account on this phone uses them already.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text("1. What to copy", style = MaterialTheme.typography.titleLarge)
                SetupParts(vm, parts) { parts = it }

                Text("2. Who gets it", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 8.dp))
                Column {
                    others.forEach { a ->
                        TickRow(
                            a.username,
                            if (a.baseUrl == login?.baseUrl) "Signs their phone in as ${a.username} too" else "${a.baseUrl}\nSigns their phone in as ${a.username} too",
                            a.key in keys,
                        ) { keys = if (it) keys + a.key else keys - a.key }
                    }
                    elsewhere.forEach { u ->
                        TickRow(u, "Adds the logins; they sign in to Navidrome themselves", u in names) { names = if (it) names + u else names - u }
                    }
                }
                when {
                    loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    users == null -> {
                        Text(
                            "Navidrome didn't give its list of accounts, so only those on this phone are shown.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                        TextButton(onClick = { tries++ }) { Text("Try again") }
                    }
                    others.isEmpty() && elsewhere.isEmpty() -> Text(
                        "There are no other accounts yet. Make one with Create an account in Settings.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                InfoCard(
                    title = "They'll have your passwords",
                    body = "Each code has the passwords for what you ticked, and their phone keeps them. To take one back, change it at the source " +
                        "(such as Tidarr's password).",
                    icon = Icons.Filled.Lock,
                    tone = CardTone.WARNING,
                )
                Button(
                    onClick = { at = 0 },
                    enabled = picked.isNotEmpty() && receivers.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (receivers.size > 1) "Show the ${receivers.size} codes" else "Show the code") }
            } else {
                val who = now.names.joinToString(", ")
                if (receivers.size > 1) {
                    Text("Code ${at + 1} of ${receivers.size}", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text("For $who", style = MaterialTheme.typography.titleLarge)
                Text(
                    "Copies: " + DeviceSetup.Part.entries.filter { it in picked }.joinToString(", ") { it.label },
                    style = MaterialTheme.typography.bodyMedium,
                )
                val code = remember(now, picked) { vm.setupCode(now.account, picked) }
                QrCode(code, pageQrSize(), Modifier.align(Alignment.CenterHorizontally))
                Text(
                    if (now.account != null) {
                        "On $who's phone, open NaviMuse, tap Copy from another device on the sign-in screen and scan this. " +
                            "Already signed in there? Use Settings → Admin settings with your admin password first, then Copy from another device."
                    } else {
                        "On their phone: Settings → Admin settings, enter your admin password, then tap Copy from another device and scan this. " +
                            "They stay signed in as themselves. Not signed in yet? Tap Copy from another device on the sign-in screen, then sign in." +
                            if (now.names.size > 1) " It's the same code for all of them." else ""
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "Use NaviMuse's own scanner: the phone's camera app won't do it.",
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(onClick = { at -= 1 }, modifier = Modifier.weight(1f)) { Text(if (at == 0) "Change picks" else "Previous") }
                    Button(
                        onClick = { if (at < receivers.lastIndex) at += 1 else onBack() },
                        modifier = Modifier.weight(1f),
                    ) { Text(if (at < receivers.lastIndex) "Next code" else "Done") }
                }
            }
        }
    }
}
