package app.navimuse.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GroupAdd
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import app.navimuse.data.DeviceSetup
import app.navimuse.net.NavidromeApi
import app.navimuse.net.NavidromeLibrary
import app.navimuse.net.NewAccount
import app.navimuse.ui.AppViewModel
import app.navimuse.ui.components.QrCode
import app.navimuse.ui.icons.Icon
import kotlinx.coroutines.launch

/**
 * Creates a Navidrome account for someone else (you're an admin): username, password, admin or
 * not, and which libraries they see. Then, if you like, a code their phone scans to sign in as them.
 * The dialog can't be screenshotted: it has a password in it.
 */
@Composable
fun CreateAccountDialog(vm: AppViewModel, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val login by vm.login.collectAsState()
    var userName by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var admin by rememberSaveable { mutableStateOf(false) }
    var keepHere by rememberSaveable { mutableStateOf(false) }
    var libraries by remember { mutableStateOf<List<NavidromeLibrary>?>(null) }
    var chosen by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var made by remember { mutableStateOf<String?>(null) }
    var showCode by remember { mutableStateOf(false) }
    // Your settings as before; your other logins only if you tick them.
    var parts by remember { mutableStateOf(setOf(DeviceSetup.Part.SETTINGS)) }

    LaunchedEffect(Unit) {
        val libs = vm.navidromeLibraries()
        libraries = libs
        chosen = libs.map { it.id }.toSet()
    }
    SecretCodeShowing(showCode)

    val several = (libraries?.size ?: 0) > 1
    val ready = !working && userName.isNotBlank() && password.isNotEmpty() && (admin || !several || chosen.isNotEmpty())

    AlertDialog(
        onDismissRequest = { if (!working) onDismiss() },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        icon = { Icon(Icons.Filled.GroupAdd, null) },
        title = { Text(made?.let { "$it is ready" } ?: "Create an account") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val who = made
                if (who == null) {
                    Text(
                        "On ${login?.baseUrl.orEmpty()}. It gets its own favourites, playlists, plays and Daily Mixes.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        userName,
                        { userName = it.replace(" ", "") },
                        label = { Text("Username") },
                        singleLine = true,
                        enabled = !working,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        name,
                        { name = it },
                        label = { Text("Name (optional)") },
                        placeholder = { Text(userName.ifBlank { "Shown instead of the username" }) },
                        singleLine = true,
                        enabled = !working,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        password,
                        { password = it },
                        label = { Text("Password") },
                        singleLine = true,
                        enabled = !working,
                        visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
                        trailingIcon = {
                            IconButton(onClick = { showPassword = !showPassword }) {
                                Icon(if (showPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, if (showPassword) "Hide" else "Show")
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TextButton(
                        onClick = {
                            password = NavidromeApi.makePassword()
                            showPassword = true
                        },
                        enabled = !working,
                    ) { Text("Make one up") }
                    Toggle(
                        "Admin",
                        if (admin) "Can change the server and every account, and sees every library." else "Leave off for family and friends.",
                        admin,
                        !working,
                    ) { admin = it }
                    if (!admin && several) {
                        Text("Music they can see", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp))
                        libraries.orEmpty().forEach { lib ->
                            val on = lib.id in chosen
                            Row(
                                Modifier.fillMaxWidth().clickable(enabled = !working) { chosen = if (on) chosen - lib.id else chosen + lib.id },
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(on, { chosen = if (it) chosen + lib.id else chosen - lib.id }, enabled = !working)
                                Text(lib.name, style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                    }
                    Toggle(
                        "Also keep it on this phone",
                        "Then switch to it in Settings → Navidrome.",
                        keepHere,
                        !working,
                    ) { keepHere = it }
                    if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                } else {
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                    Text(
                        "They sign in at ${login?.baseUrl.orEmpty()} as $who, with the password you gave it" +
                            (if (keepHere) ". It's on this phone too: tap it in Settings → Navidrome to switch." else "."),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (!showCode) {
                        Text("Copy to their phone too", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp))
                        SetupParts(vm, parts) { parts = it }
                        OutlinedButton(onClick = { showCode = true }, modifier = Modifier.fillMaxWidth()) { Text("Show a sign-in code for their phone") }
                    } else {
                        val code = remember(who, password, parts) { vm.newAccountCode(who, password, parts) }
                        QrCode(code, 264.dp, Modifier.align(Alignment.CenterHorizontally))
                        Text(
                            "On their phone: install NaviMuse (Settings → Set up another device has the download code), open it, " +
                                "tap Copy from another device and scan this (the phone's own camera app won't do it). They're signed in as $who, with what you ticked.",
                            style = MaterialTheme.typography.bodySmall,
                            textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (made == null) {
                Button(
                    enabled = ready,
                    onClick = {
                        working = true
                        error = null
                        scope.launch {
                            val r = vm.createAccount(NewAccount(userName, password, name, admin), if (admin) emptyList() else chosen.toList(), keepHere)
                            working = false
                            error = r.error
                            if (r.made) made = userName.trim()
                        }
                    },
                ) { Text("Create") }
            } else {
                Button(onClick = onDismiss) { Text("Done") }
            }
        },
        dismissButton = {
            if (made == null) TextButton(onClick = onDismiss, enabled = !working) { Text("Cancel") }
        },
    )
}

@Composable
private fun Toggle(title: String, detail: String, on: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(on, onChange, enabled = enabled)
    }
}
