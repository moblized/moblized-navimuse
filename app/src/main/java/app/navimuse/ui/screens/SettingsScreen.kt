package app.navimuse.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import app.navimuse.ui.components.rememberQrScanner
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.GroupAdd
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import app.navimuse.playback.Convert
import app.navimuse.ui.icons.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import app.navimuse.BuildConfig
import app.navimuse.data.DetailsStyle
import app.navimuse.data.Quality
import app.navimuse.data.ThemeMode
import app.navimuse.net.ServerUrl
import app.navimuse.mixes.SkipMemory
import app.navimuse.playback.Fade
import app.navimuse.playback.Loudness
import app.navimuse.ui.AppViewModel
import app.navimuse.ui.Route
import app.navimuse.ui.friendly
import app.navimuse.ui.theme.accent
import app.navimuse.ui.components.LocalUi
import app.navimuse.ui.components.rememberSoundEffects
import app.navimuse.update.Updater
import kotlinx.coroutines.launch
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** The tabs across the top of Settings. */
private enum class SettingsTab(val label: String) {
    GENERAL("General"),
    PLAYBACK("Playback"),
    DOWNLOADS("Downloads"),
    LOOK("Look"),
    LAYOUT("Layout"),
    PLAYER("Player"),
    FINE_TUNE("Fine-tune"),
}

@Composable
fun SettingsScreen(vm: AppViewModel, onBack: () -> Unit) {
    var confirmRemove by remember { mutableStateOf<app.navimuse.data.Store.Account?>(null) }
    val accounts by vm.accounts.collectAsState()
    var confirmRemoveDownloads by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }
    val tabs = SettingsTab.entries
    val pager = rememberPagerState { tabs.size }
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme
    val onLookTab = tabs[pager.currentPage] in setOf(SettingsTab.LOOK, SettingsTab.LAYOUT, SettingsTab.PLAYER, SettingsTab.FINE_TUNE)

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("Settings") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            actions = { if (onLookTab) TextButton(onClick = { confirmReset = true }) { Text("Reset look") } },
        )
        PrimaryScrollableTabRow(
            selectedTabIndex = pager.currentPage,
            edgePadding = 8.dp,
            containerColor = scheme.background,
            contentColor = scheme.onBackground,
        ) {
            tabs.forEachIndexed { i, t ->
                Tab(
                    selected = pager.currentPage == i,
                    onClick = { scope.launch { pager.animateScrollToPage(i) } },
                    text = { Text(t.label, style = MaterialTheme.typography.titleSmall) },
                    selectedContentColor = scheme.onBackground,
                    unselectedContentColor = scheme.onSurfaceVariant,
                )
            }
        }
        // Swipe sideways between tabs, or tap one.
        HorizontalPager(pager, Modifier.fillMaxSize(), key = { tabs[it].name }) { page ->
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 32.dp)) {
                when (tabs[page]) {
                    SettingsTab.GENERAL -> GeneralSettings(vm, onRemove = { confirmRemove = it })
                    SettingsTab.PLAYBACK -> PlaybackSettings(vm)
                    SettingsTab.DOWNLOADS -> DownloadSettings(vm, onRemoveAll = { confirmRemoveDownloads = true })
                    SettingsTab.LOOK -> LookSettings(vm)
                    SettingsTab.LAYOUT -> LayoutSettings(vm)
                    SettingsTab.PLAYER -> PlayerSettings(vm)
                    SettingsTab.FINE_TUNE -> FineTuneSettings(vm)
                }
            }
        }
    }

    if (confirmReset) ResetLookDialog(vm) { confirmReset = false }

    if (confirmRemoveDownloads) {
        AlertDialog(
            onDismissRequest = { confirmRemoveDownloads = false },
            title = { Text("Remove all downloads?") },
            text = { Text("The songs are deleted from this phone only. They stay on your server and you can download them again.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemoveDownloads = false
                    vm.removeAllDownloads()
                }) { Text("Remove all") }
            },
            dismissButton = { TextButton(onClick = { confirmRemoveDownloads = false }) { Text("Cancel") } },
        )
    }

    confirmRemove?.let { account ->
        val last = accounts.size <= 1
        val inUse = account.key == vm.accountKey()
        val next = accounts.firstOrNull { it.key != account.key }
        AlertDialog(
            onDismissRequest = { confirmRemove = null },
            title = { Text(if (last) "Log out?" else "Remove ${account.username} from this phone?") },
            text = {
                Text(
                    when {
                        last -> "Playback stops, and your login and downloads are removed from this phone. Nothing on the server changes."
                        inUse -> "Playback stops and NaviMuse switches to ${next?.username}. Nothing on the server changes."
                        else -> "You can add it again any time. Nothing on the server changes."
                    },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemove = null
                    vm.removeAccount(account)
                }) { Text(if (last) "Log out" else "Remove") }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = null }) { Text("Cancel") } },
        )
    }
}

/** General: your Navidrome account, safety, AudioMuse-AI, updates and the app's version. */
@Composable
private fun GeneralSettings(vm: AppViewModel, onRemove: (app.navimuse.data.Store.Account) -> Unit) {
    val ui = LocalUi.current
    val settings by vm.settings.collectAsState()
    val login by vm.login.collectAsState()
    val info by vm.serverInfo.collectAsState()
    val accounts by vm.accounts.collectAsState()
    val scan = rememberQrScanner("Point at the setup code on your other NaviMuse") { vm.useScannedSetup(it) }
    // Someone who isn't a Navidrome admin sees only their own account here: nothing that changes
    // the server, AudioMuse-AI, TIDAL, Tidarr or the music folder (an admin can show it all).
    val shown by vm.serverSettingsShown.collectAsState()
    val isAdmin by vm.isAdmin.collectAsState()
    val unlocked by vm.adminUnlocked.collectAsState()
    var unlocking by remember { mutableStateOf(false) }
    LaunchedEffect(login) { vm.checkAdmin() }
    Group("Navidrome")
    // Every account signed in to here: the one in use first; tap another to switch to it.
    val inUse = "${login?.username}@${login?.baseUrl}"
    accounts.sortedByDescending { it.key == inUse }.filter { shown || it.key == inUse }.forEach { a ->
        val current = a.key == inUse
        ListItem(
            headlineContent = { Text(a.username) },
            supportingContent = {
                Text(
                    if (current) {
                        listOfNotNull(a.baseUrl, info?.serverVersion?.let { "${info?.serverType ?: "Server"} $it" }, "In use").joinToString("\n")
                    } else {
                        "${a.baseUrl}\nTap to switch"
                    },
                )
            },
            leadingContent = {
                Icon(
                    Icons.Filled.AccountCircle,
                    null,
                    tint = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            trailingContent = {
                if (shown) {
                    IconButton(onClick = { onRemove(a) }) {
                        Icon(Icons.AutoMirrored.Filled.Logout, if (accounts.size <= 1) "Log out" else "Remove ${a.username} from this phone")
                    }
                }
            },
            modifier = if (current || !shown) Modifier else Modifier.clickable { vm.switchAccount(a) },
        )
    }
    if (!shown) {
        ListItem(
            headlineContent = { Text("Admin settings") },
            supportingContent = {
                Text(
                    "${login?.username} isn't a Navidrome admin, so the server, AudioMuse-AI, TIDAL, Tidarr and music folder " +
                        "settings are hidden. An admin can show them with their password.",
                )
            },
            leadingContent = { Icon(Icons.Filled.Lock, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
            modifier = Modifier.clickable { unlocking = true },
        )
    } else if (unlocked && isAdmin == false) {
        ListItem(
            headlineContent = { Text("Hide admin settings again") },
            supportingContent = {
                Text("Showing for an admin. They hide again by themselves after ${AppViewModel.UNLOCK_MINUTES} minutes.")
            },
            leadingContent = { Icon(Icons.Filled.LockOpen, null, tint = MaterialTheme.colorScheme.primary) },
            modifier = Modifier.clickable { vm.lockAdmin() },
        )
    }
    if (unlocking) UnlockAdminDialog(vm) { unlocking = false }
    if (shown) {
        ListItem(
            headlineContent = { Text("Add another account") },
            supportingContent = { Text("Sign in as someone else; switch between accounts here") },
            leadingContent = { Icon(Icons.Filled.PersonAdd, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
            modifier = Modifier.clickable { vm.addAccount() },
        )
    }
    // Admins can make accounts for other people (as themselves, so only when signed in as one).
    var creating by remember { mutableStateOf(false) }
    if (isAdmin == true) {
        ListItem(
            headlineContent = { Text("Create an account") },
            supportingContent = { Text("Make a Navidrome account for someone else (you're an admin)") },
            leadingContent = { Icon(Icons.Filled.GroupAdd, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
            modifier = Modifier.clickable { creating = true },
        )
    }
    if (creating) CreateAccountDialog(vm) { creating = false }

    if (shown) {
        Group("Other devices")
        LinkRow(
            "Set up another device",
            "Install NaviMuse there and copy this setup to it: two QR codes, nothing to type",
            Icons.Filled.QrCode2,
            Route.DeviceSetupPage,
        )
        ListItem(
            headlineContent = { Text("Copy from another device") },
            supportingContent = { Text("Scan the setup code shown on your other NaviMuse") },
            leadingContent = { Icon(Icons.Filled.QrCodeScanner, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
            modifier = Modifier.clickable { scan() },
        )
    }
    ListItem(
        headlineContent = { Text("Safety") },
        supportingContent = { Text("What this app will never do, and how to keep AudioMuse-AI from touching your files") },
        leadingContent = { Icon(Icons.Filled.Shield, null, tint = MaterialTheme.colorScheme.secondary) },
        trailingContent = { Icon(Icons.Filled.ChevronRight, null) },
        modifier = Modifier.clickable { ui.navigate(Route.Safety) },
    )

    if (shown) {
        HorizontalDivider()
        Group("AudioMuse-AI (optional)")
        AudioMuseSettings(vm)

        HorizontalDivider()
        Group("TIDAL (optional)")
        TidalSettings(vm)

        HorizontalDivider()
        Group("Tidarr (optional)")
        TidarrSettings(vm)

        HorizontalDivider()
        Group("Music folder (SMB, optional)")
        MusicFolderSettings(vm)
    }

    HorizontalDivider()
    Group("Updates")
    SwitchRow(
        "Update automatically",
        "Checks GitHub twice a day and downloads new versions. You tap once to install.",
        settings.autoUpdate,
    ) { on ->
        vm.updateSettings { it.copy(autoUpdate = on) }
        if (on) ui.askNotifications()
    }
    UpdateRow(vm)
    Text(
        "NaviMuse ${BuildConfig.VERSION_NAME}",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(16.dp),
    )
}

/** Playback: streaming quality, mix and radio length, Dolby, sound effects, play reports. */
@Composable
private fun PlaybackSettings(vm: AppViewModel) {
    val settings by vm.settings.collectAsState()
    Spacer(Modifier.height(8.dp))
    QualityPicker("Streaming on Wi-Fi", settings.wifiQuality) { q -> vm.updateSettings { it.copy(wifiQuality = q) } }
    QualityPicker("Streaming on mobile data", settings.mobileQuality) { q -> vm.updateSettings { it.copy(mobileQuality = q) } }
    Text(
        "Original sends your files untouched. The others ask Navidrome to convert them to a smaller size. " +
            "If a song won't play on this phone that way, it switches by itself to one that does (the original, " +
            "MP3 or a lower bitrate) and remembers it.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp),
    )
    SwitchedSongsRow()
    // Duplicates and the Trash change the library everyone shares: admins only.
    val shown by vm.serverSettingsShown.collectAsState()
    if (shown) {
        LinkRow("Duplicates", "The same song more than once: find them, keep the best copy.", Icons.Filled.ContentCopy, Route.Duplicates)
        val waitingForHome by vm.trashQueue.collectAsState()
        LinkRow(
            "Trash",
            when (waitingForHome.size) {
                0 -> "Songs you deleted, on your NAS. Put them back from here."
                1 -> "1 song waiting to move there next time you're on home Wi-Fi."
                else -> "${waitingForHome.size} songs waiting to move there next time you're on home Wi-Fi."
            },
            Icons.Filled.Delete,
            Route.Trash,
        )
    }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text("Daily Mix and radio length: ${settings.mixSize} songs", style = MaterialTheme.typography.bodyLarge)
        Slider(
            value = settings.mixSize.toFloat(),
            onValueChange = { v -> vm.updateSettings { it.copy(mixSize = (v / 10).toInt() * 10) } },
            valueRange = 20f..100f,
            steps = 7,
        )
    }
    // Daily Mixes, made the way Spotify makes them.
    SwitchRow(
        "Group artists that sound alike",
        "Like Spotify: each Daily Mix is a few of your artists that sound alike or play the same kind of music, so you " +
            "get 1 to 6 mixes, depending on how much what you play varies. Off: one mix per artist, always 6.",
        settings.mixGroups,
    ) { on -> vm.updateSettings { it.copy(mixGroups = on) } }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(
            "Songs you know: ${settings.mixFamiliar}% · new to you: ${100 - settings.mixFamiliar}%",
            style = MaterialTheme.typography.bodyLarge,
        )
        Slider(
            value = settings.mixFamiliar.toFloat(),
            onValueChange = { v -> vm.updateSettings { it.copy(mixFamiliar = (v / 10).roundToInt() * 10) } },
            valueRange = 0f..100f,
            steps = 9,
        )
        Text(
            "Songs you know are the mix's artists' songs you play most, and your favourites. New ones sound like them, " +
                "and they're spread between.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        Text("How much each mix changes each day", style = MaterialTheme.typography.bodyLarge)
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(25 to "A little", 50 to "Half", 100 to "All of it").forEach { (change, name) ->
                FilterChip(
                    selected = settings.mixChange == change,
                    onClick = { vm.updateSettings { it.copy(mixChange = change) } },
                    label = { Text(name) },
                )
            }
        }
        Text(
            if (settings.mixChange >= 100) {
                "Each day's mixes are all new songs."
            } else {
                "About ${100 - settings.mixChange}% of each mix stays from the day before, in a new order, so it changes " +
                    "a bit each day, like Spotify's."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
    // Songs hidden from a mix ("Hide in this mix").
    var hiddenSongs by remember { mutableStateOf(vm.hiddenInMixesCount()) }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text("Hidden songs", style = MaterialTheme.typography.bodyLarge)
        Text(
            "Hide a song in a Daily Mix or a playlist's mix (its menu on the mix's page, or More while it plays) and that mix never plays it " +
                "again; your other mixes still can. " +
                when (hiddenSongs) {
                    0 -> "None hidden."
                    1 -> "1 song hidden."
                    else -> "$hiddenSongs songs hidden."
                },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (hiddenSongs > 0) {
        TextButton(
            onClick = {
                vm.bringBackHiddenSongs()
                hiddenSongs = 0
            },
            modifier = Modifier.padding(horizontal = 8.dp),
        ) {
            Text("Bring them all back")
        }
    }
    // Daily Mixes and playlist mixes learn from what you skip in them.
    SwitchRow(
        "Mixes learn from skips",
        "Skip a song in a Daily Mix or a playlist's mix and that mix is less likely to pick it again; the more you skip it, the less " +
            "likely. Letting it play takes one skip back. Each mix remembers its own.",
        settings.skipLearning,
    ) { on -> vm.updateSettings { it.copy(skipLearning = on) } }
    if (settings.skipLearning) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            Text("How much each skip counts", style = MaterialTheme.typography.bodyLarge)
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1 to "Gentle", 2 to "Normal", 3 to "Strong").forEach { (level, name) ->
                    FilterChip(
                        selected = settings.skipStrength == level,
                        onClick = { vm.updateSettings { it.copy(skipStrength = level) } },
                        label = { Text(name) },
                    )
                }
            }
            val less = SkipMemory.lessPercent(settings.skipStrength)
            Text(
                "Each skip makes a song about $less% less likely in that mix: skipped twice, " +
                    "${100 - (100 * SkipMemory.keepChance(2, SkipMemory.factor(settings.skipStrength))).toInt()}% less; " +
                    "three times, ${100 - (100 * SkipMemory.keepChance(3, SkipMemory.factor(settings.skipStrength))).toInt()}% less.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        var skipped by remember { mutableStateOf(vm.mixSkipCount()) }
        if (skipped > 0) {
            TextButton(
                onClick = {
                    vm.forgetMixSkips()
                    skipped = 0
                },
                modifier = Modifier.padding(horizontal = 8.dp),
            ) {
                Text("Forget skips ($skipped song${if (skipped == 1) "" else "s"})")
            }
        }
    }
    LinkRow(
        "Artists and genres you like",
        "Pick what you listen to. Daily Mixes start from it, and the artists become your favourites.",
        Icons.Filled.Favorite,
        Route.TastesPage,
    )
    TextButton(onClick = { vm.remakeDailyMixesNow() }, modifier = Modifier.padding(horizontal = 8.dp)) {
        Text("Make today's mixes again with these settings")
    }
    SwitchRow(
        "Autoplay radio",
        "When the queue runs out (its last song, a single, or a one-song album), songs like it are added so the music keeps going. " +
            "Off while repeat is on.",
        settings.autoRadio,
    ) { on -> vm.updateSettings { it.copy(autoRadio = on) } }
    // Fades: between songs, and on pause, play and skip.
    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(
            if (settings.crossfadeSeconds == 0) "Crossfade: off" else "Crossfade: ${settings.crossfadeSeconds} s",
            style = MaterialTheme.typography.bodyLarge,
        )
        Text(
            "The end of each song fades into the next. Dolby Atmos and surround songs change without one.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Slider(
            value = settings.crossfadeSeconds.toFloat(),
            onValueChange = { v -> vm.updateSettings { it.copy(crossfadeSeconds = v.roundToInt()) } },
            valueRange = 0f..Fade.MAX_CROSSFADE_SECONDS.toFloat(),
            steps = Fade.MAX_CROSSFADE_SECONDS - 1,
        )
    }
    if (settings.crossfadeSeconds > 0) {
        SwitchRow(
            "Crossfade within an album",
            "Off: songs from the same album follow each other without a gap or a fade, the way the album was made " +
                "(live albums and DJ mixes stay seamless).",
            settings.crossfadeAlbums,
        ) { on -> vm.updateSettings { it.copy(crossfadeAlbums = on) } }
    }
    LinkRow(
        "Earbud tuning",
        if (settings.tuning) "On while your earbuds play" else "A correction for the Sony WF-1000XM5, an equalizer, and the Bluetooth codec in use",
        Icons.Filled.Headphones,
        Route.TuningPage,
    )
    val dac by app.navimuse.playback.HiFi.dac.collectAsState()
    val dacOutput by app.navimuse.playback.HiFi.output.collectAsState()
    SwitchRow(
        "Hi-Fi mode with a USB DAC",
        "While a DAC is plugged in: original files even on mobile data (uses much more data), 24-bit songs kept in full, the DAC at " +
            "each song's own sample rate, and no crossfade or volume matching. Set the phone's volume to full and turn it down on the " +
            "DAC or amp, if it has a volume control. " +
            when {
                dac == null -> "No DAC plugged in now."
                !settings.hiFi -> "$dac is plugged in."
                dacOutput != null -> "$dac is playing at $dacOutput."
                else -> "$dac is plugged in. Its sample rate shows here once a song plays, if the phone can set it (Android 14 or newer)."
            },
        settings.hiFi,
    ) { on -> vm.updateSettings { it.copy(hiFi = on) } }
    SwitchRow(
        "Same volume for every song",
        "Louder songs are turned down to match the rest, measured from each song once it's on the phone. " +
            "An album played in order keeps its own quiet and loud songs. Quieter songs aren't turned up, except Dolby Atmos " +
            "and surround ones, which are often much quieter.",
        settings.sameVolume,
    ) { on -> vm.updateSettings { it.copy(sameVolume = on) } }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(
            if (settings.pauseFadeMs == 0) "Fade on pause and play: off" else "Fade on pause and play: ${"%.1f".format(settings.pauseFadeMs / 1000f)} s",
            style = MaterialTheme.typography.bodyLarge,
        )
        Text(
            "Pausing, playing and skipping fade out and in instead of cutting. Calls and unplugged headphones still pause at once.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Slider(
            value = settings.pauseFadeMs / 100f,
            onValueChange = { v -> vm.updateSettings { it.copy(pauseFadeMs = v.roundToInt() * 100) } },
            valueRange = 0f..(Fade.MAX_PAUSE_FADE_MS / 100).toFloat(),
            steps = Fade.MAX_PAUSE_FADE_MS / 100 - 1,
        )
    }
    SwitchRow(
        "Play Dolby Atmos on this device",
        "Atmos and surround songs play untouched, even on mobile data, through this device's own Dolby decoder. Off: they play " +
            "as stereo (MP3, 320 kbps), for devices that play Atmos badly. Downloaded ones are downloaded again. Only changes this device.",
        settings.dolbyOriginal,
    ) { on -> vm.setDolby(on) }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(
            if (settings.dolbyExtraDb == 0) "Dolby Atmos volume: automatic" else "Dolby Atmos volume: +${settings.dolbyExtraDb} dB",
            style = MaterialTheme.typography.bodyLarge,
        )
        Text(
            "If Atmos songs are still quieter than others on this device, turn them up here while one plays.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Slider(
            value = settings.dolbyExtraDb.toFloat(),
            onValueChange = { v -> vm.updateSettings { it.copy(dolbyExtraDb = v.roundToInt()) } },
            valueRange = 0f..Loudness.MAX_EXTRA_DB.toFloat(),
            steps = Loudness.MAX_EXTRA_DB - 1,
        )
    }
    rememberSoundEffects()?.let { open ->
        ListItem(
            headlineContent = { Text("Sound effects") },
            supportingContent = { Text("Your phone's equalizer and effects, such as Dolby Atmos on Samsung phones") },
            trailingContent = { Icon(Icons.Filled.ChevronRight, null) },
            modifier = Modifier.clickable { open() },
        )
    }
    SwitchRow(
        "Report plays to Navidrome",
        "Keeps play counts and \"recently played\" up to date. AudioMuse-AI uses these for taste-based mixes.",
        settings.scrobble,
    ) { on -> vm.updateSettings { it.copy(scrobble = on) } }
    BlockedRow(vm)
}

/** Songs that play another way because this phone couldn't play them as sent, with a way to forget. */
@Composable
private fun SwitchedSongsRow() {
    var count by remember { mutableIntStateOf(Convert.count()) }
    if (count == 0) return
    ListItem(
        headlineContent = { Text("Songs played another way") },
        supportingContent = {
            Text("$count song${if (count == 1) "" else "s"} wouldn't play as sent, so they play another way. Forget this after changing the server's conversion settings.")
        },
        trailingContent = {
            TextButton(onClick = {
                Convert.forgetAll()
                count = 0
            }) { Text("Forget") }
        },
    )
}

/** A row that opens another page. */
@Composable
private fun LinkRow(title: String, detail: String, icon: androidx.compose.ui.graphics.vector.ImageVector, route: Route) {
    val ui = LocalUi.current
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(detail) },
        leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
        trailingContent = { Icon(Icons.Filled.ChevronRight, null) },
        modifier = Modifier.clickable { ui.navigate(route) },
    )
}

/**
 * Your music folder on the NAS over SMB, so a song you delete can be moved to its Trash. Navidrome
 * itself can't delete files, so NaviMuse needs its own way in. Test checks that one of your
 * songs' files is where Navidrome says it is.
 */
@Composable
private fun MusicFolderSettings(vm: AppViewModel) {
    val current by vm.shareLogin.collectAsState()
    val login by vm.login.collectAsState()
    val defaultServer = remember(login) { login?.baseUrl?.let { runCatching { java.net.URI(it).host }.getOrNull() }.orEmpty() }
    var server by remember(current) { mutableStateOf(current?.server ?: defaultServer) }
    var share by remember(current) { mutableStateOf(current?.share ?: "") }
    var folder by remember(current) { mutableStateOf(current?.folder ?: "") }
    var user by remember(current) { mutableStateOf(current?.username ?: "") }
    var password by remember(current) { mutableStateOf(current?.password ?: "") }
    var showPassword by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var testing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val entered = app.navimuse.net.ShareLogin(server.trim(), share.trim(), folder.trim(), user.trim(), password)
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "To delete songs, NaviMuse moves them to a _Trash folder in your music share; put them back from Settings → Playback → Trash. " +
                "Use the share and folder that hold the music Navidrome reads, and a user that can write there.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(server, { server = it }, label = { Text("NAS address") }, placeholder = { Text("truenas.local") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(
            share,
            { share = it },
            label = { Text("Share") },
            placeholder = { Text("media") },
            supportingText = { Text("The share's name on your NAS (TrueNAS: Shares → Windows (SMB) Shares), not its address") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            folder,
            { folder = it },
            label = { Text("Folder in the share (optional)") },
            placeholder = { Text("Leave empty if the share is the music folder") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(user, { user = it }, label = { Text("SMB username") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(
            password,
            { password = it },
            label = { Text("SMB password") },
            singleLine = true,
            visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                IconButton(onClick = { showPassword = !showPassword }) {
                    Icon(if (showPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, if (showPassword) "Hide" else "Show")
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        val settings by vm.settings.collectAsState()
        SwitchRow(
            "Empty the Trash after ${app.navimuse.net.SafetyGuard.TRASH_DAYS} days",
            "Songs that have been in the Trash for ${app.navimuse.net.SafetyGuard.TRASH_DAYS} days are deleted from the NAS for good. Off: they stay until you empty _Trash yourself.",
            settings.trashAutoEmpty,
        ) { on -> vm.updateSettings { it.copy(trashAutoEmpty = on) } }
        result?.let { (ok, text) ->
            Text(text, style = MaterialTheme.typography.bodySmall, color = if (ok) MaterialTheme.colorScheme.accent else MaterialTheme.colorScheme.error)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            val ready = server.isNotBlank() && (share.isNotBlank() || folder.isNotBlank()) && user.isNotBlank()
            // Saved tidied (say, the NAS address typed again in Share); Test finds the right split.
            Button(onClick = { vm.saveShare(app.navimuse.net.ShareGuess.guesses(entered).firstOrNull() ?: entered) }, enabled = ready) { Text("Save") }
            OutlinedButton(
                enabled = ready && !testing,
                onClick = {
                    testing = true
                    result = null
                    scope.launch {
                        result = try {
                            // A working music folder is saved, so the fields show what it is.
                            true to vm.testShare(entered).message
                        } catch (e: Exception) {
                            false to friendly(e)
                        }
                        testing = false
                    }
                },
            ) { Text(if (testing) "Testing…" else "Test") }
            if (current != null) TextButton(onClick = { vm.saveShare(null) }) { Text("Remove") }
        }
        Spacer(Modifier.height(8.dp))
    }
}

/** Songs and artists blocked from the playing screen's menu, with a way to unblock them. */
@Composable
private fun BlockedRow(vm: AppViewModel) {
    val blocked by vm.blockedMusic.collectAsState()
    var open by remember { mutableStateOf(false) }
    val songs = blocked.songs.values.sortedBy { it.name.lowercase() }
    val artists = blocked.artists.values.sortedBy { it.name.lowercase() }
    ListItem(
        headlineContent = { Text("Blocked songs and artists") },
        supportingContent = {
            Text(
                if (songs.isEmpty() && artists.isEmpty()) {
                    "None. Block from the ⋯ menu on the playing screen; it's kept on this phone only."
                } else {
                    "${songs.size} song${if (songs.size == 1) "" else "s"}, ${artists.size} artist${if (artists.size == 1) "" else "s"}. " +
                        "Left out of mixes and radio, and skipped when they come up."
                },
            )
        },
        trailingContent = { if (songs.isNotEmpty() || artists.isNotEmpty()) Icon(Icons.Filled.ChevronRight, null) },
        modifier = Modifier.clickable(enabled = songs.isNotEmpty() || artists.isNotEmpty()) { open = true },
    )
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text("Blocked") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (songs.isEmpty() && artists.isEmpty()) Text("Nothing is blocked.")
                    songs.forEach { e ->
                        BlockedLine(e.name, e.detail) { vm.unblockSong(e.id) }
                    }
                    artists.forEach { e ->
                        BlockedLine(e.name, "Artist") { vm.unblockArtist(e.id) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { open = false }) { Text("Done") } },
        )
    }
}

@Composable
private fun BlockedLine(name: String, detail: String, onUnblock: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleSmall)
            if (detail.isNotBlank()) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton(onClick = onUnblock) { Text("Unblock") }
    }
}

/** Downloads: quality, Wi-Fi only, favourites, and what's on the phone. */
@Composable
private fun DownloadSettings(vm: AppViewModel, onRemoveAll: () -> Unit) {
    val settings by vm.settings.collectAsState()
    val downloads by vm.downloads.collectAsState()
    val bytes = remember(downloads.size) { vm.downloadBytes() }
    Spacer(Modifier.height(8.dp))
    QualityPicker("Download quality", settings.downloadQuality) { q -> vm.updateSettings { it.copy(downloadQuality = q) } }
    SwitchRow("Download on Wi-Fi only", "Downloads wait until you're on Wi-Fi.", settings.downloadWifiOnly) { on ->
        vm.updateSettings { it.copy(downloadWifiOnly = on) }
    }
    SwitchRow(
        "Download favourites automatically",
        "Every favourite song is saved on the phone, and new ones as you add them.",
        settings.autoDownloadFavourites,
    ) { on -> vm.setFavouritesAutoDownload(on) }
    ListItem(
        headlineContent = { Text("Downloaded songs") },
        supportingContent = { Text("${downloads.size} on this phone, ${"%.1f".format(bytes / 1_073_741_824.0)} GB") },
        trailingContent = { if (downloads.isNotEmpty()) TextButton(onClick = onRemoveAll) { Text("Remove all") } },
    )
    HorizontalDivider()
    AutoCacheSettings(vm)
}

private val cacheLimits = listOf(500, 1024, 2048, 5120, 10240, 20480, 51200)

private fun sizeLabel(mb: Int): String = if (mb < 1024) "$mb MB" else "${mb / 1024} GB"

private fun bytesLabel(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "%.1f GB".format(bytes / (1L shl 30).toDouble())
    bytes >= 1L shl 20 -> "%.0f MB".format(bytes / (1L shl 20).toDouble())
    else -> "${bytes / 1024} KB"
}

/**
 * Auto cache: songs you play and the next ones in the queue are kept on the phone, so they
 * start instantly and play without a connection. Unlike downloads, the oldest make room for
 * new ones once the cache is full.
 */
@Composable
private fun AutoCacheSettings(vm: AppViewModel) {
    val settings by vm.settings.collectAsState()
    var usage by remember { mutableStateOf(0L to 0) }
    LaunchedEffect(Unit) {
        while (true) {
            usage = withContext(Dispatchers.IO) { vm.cacheUsage() }
            delay(2000)
        }
    }
    var limitMenu by remember { mutableStateOf(false) }
    Group("Auto cache")
    SwitchRow(
        "Cache songs automatically",
        "Songs you play, and the next ones in the queue, stay on the phone so they start instantly and play without a connection. " +
            "When the cache is full, the songs you played longest ago make room.",
        settings.autoCache,
    ) { on -> vm.updateSettings { it.copy(autoCache = on) } }
    if (settings.autoCache) {
        SwitchRow("Cache whole songs", "Keep the full song even when you skip it partway.", settings.cacheWholeSong) { on ->
            vm.updateSettings { it.copy(cacheWholeSong = on) }
        }
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(
                if (settings.cacheAhead == 0) "Cache ahead: off" else "Cache ahead: the next ${settings.cacheAhead} song${if (settings.cacheAhead == 1) "" else "s"}",
                style = MaterialTheme.typography.bodyLarge,
            )
            Slider(
                value = settings.cacheAhead.toFloat(),
                onValueChange = { v -> vm.updateSettings { it.copy(cacheAhead = v.roundToInt()) } },
                valueRange = 0f..25f,
            )
        }
        SwitchRow(
            "Cache on mobile data too",
            "Otherwise whole songs and songs ahead are cached on Wi-Fi only; on mobile data just the start of the next song loads.",
            settings.cacheAheadMobile,
        ) { on -> vm.updateSettings { it.copy(cacheAheadMobile = on) } }
        SwitchRow(
            "Cache Daily Mixes",
            "Each day's Daily Mixes are cached as soon as they're made (on Wi-Fi, unless the switch above is on), " +
                "so they start instantly and play without a connection. They use up to half the cache.",
            settings.cacheDailyMixes,
        ) { on ->
            vm.updateSettings { it.copy(cacheDailyMixes = on) }
            if (on) vm.refreshDailyMixes()
        }
    }
    ListItem(
        headlineContent = { Text("Cache size limit") },
        supportingContent = { Text(sizeLabel(settings.cacheLimitMb)) },
        trailingContent = {
            DropdownMenu(expanded = limitMenu, onDismissRequest = { limitMenu = false }) {
                cacheLimits.forEach { mb ->
                    DropdownMenuItem(text = { Text(sizeLabel(mb)) }, onClick = {
                        limitMenu = false
                        vm.updateSettings { it.copy(cacheLimitMb = mb) }
                    })
                }
            }
        },
        modifier = Modifier.clickable { limitMenu = true },
    )
    ListItem(
        headlineContent = { Text("Cached now") },
        supportingContent = {
            Text("${usage.second} song${if (usage.second == 1) "" else "s"} cached · ${bytesLabel(usage.first)} of ${sizeLabel(settings.cacheLimitMb)}")
        },
        trailingContent = {
            if (usage.second > 0) TextButton(onClick = { vm.clearCache() }) { Text("Clear cache") }
        },
    )
}

@Composable
private fun UpdateRow(vm: AppViewModel) {
    val status by vm.updateStatus.collectAsState()
    val (line, button) = when (val s = status) {
        Updater.Status.Idle -> "You have ${BuildConfig.VERSION_NAME}" to "Check now"
        Updater.Status.Checking -> "Checking GitHub…" to null
        Updater.Status.UpToDate -> "${BuildConfig.VERSION_NAME} is the newest version" to "Check now"
        is Updater.Status.Downloading -> "Downloading ${s.release.versionName}… ${s.percent}%" to null
        is Updater.Status.Ready -> (s.note ?: "${s.release.versionName} is ready to install") to "Install"
        Updater.Status.Installing -> "Installing…" to null
        is Updater.Status.Failed -> s.message to "Try again"
    }
    ListItem(
        headlineContent = { Text("App version") },
        supportingContent = { Text(line) },
        trailingContent = {
            if (button != null) {
                TextButton(onClick = {
                    if (status is Updater.Status.Ready) vm.installUpdate() else vm.checkForUpdate(manual = true)
                }) { Text(button) }
            }
        },
    )
}

/** Follow phone / Light / Dark, and a note that the app icon follows it. */
@Composable
internal fun ThemeModePicker(value: ThemeMode, onPick: (ThemeMode) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        ThemeMode.entries.forEachIndexed { i, mode ->
            SegmentedButton(
                selected = value == mode,
                onClick = { onPick(mode) },
                shape = SegmentedButtonDefaults.itemShape(i, ThemeMode.entries.size),
            ) { Text(mode.label) }
        }
    }
    Text(
        "The home-screen icon switches to its dark version when the app is in dark mode.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
    )
}

@Composable
internal fun Group(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 28.dp, bottom = 6.dp),
    )
}

@Composable
internal fun SwitchRow(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = if (subtitle != null) {
            { Text(subtitle) }
        } else {
            null
        },
        trailingContent = { Switch(checked = checked, onCheckedChange = onChange) },
        modifier = Modifier.clickable { onChange(!checked) },
    )
}

/** How the audio details under the seek bar read (Tidal, Symfonium, or hidden). */
@Composable
internal fun DetailsStylePicker(value: DetailsStyle, onPick: (DetailsStyle) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    ListItem(
        headlineContent = { Text("Audio details on the playing screen") },
        supportingContent = { Text("${value.label}: ${value.example}") },
        trailingContent = {
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                DetailsStyle.entries.forEach { d ->
                    DropdownMenuItem(
                        text = { Text("${d.label}  ·  ${d.example}") },
                        onClick = {
                            expanded = false
                            onPick(d)
                        },
                    )
                }
            }
        },
        modifier = Modifier.clickable { expanded = true },
    )
}

@Composable
private fun QualityPicker(title: String, value: Quality, onPick: (Quality) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(value.label) },
        trailingContent = {
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                Quality.entries.forEach { q ->
                    DropdownMenuItem(text = { Text(q.label) }, onClick = {
                        expanded = false
                        onPick(q)
                    })
                }
            }
        },
        modifier = Modifier.clickable { expanded = true },
    )
}

/**
 * Your own TIDAL developer app, so links to public TIDAL playlists can be imported. TIDAL's API
 * needs an app of your own: free, made in a minute at developer.tidal.com.
 */
@Composable
private fun TidalSettings(vm: AppViewModel) {
    val current by vm.tidalLogin.collectAsState()
    var clientId by remember(current) { mutableStateOf(current?.clientId ?: "") }
    var secret by remember(current) { mutableStateOf(current?.clientSecret ?: "") }
    var showSecret by remember { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "To import TIDAL playlists from a link, and to search TIDAL in Search: sign in at developer.tidal.com, open the Dashboard, " +
                "create an app (any name), and copy its Client ID and Client Secret here. It reads TIDAL's catalogue and public playlists only " +
                "and never touches your TIDAL account. " +
                "Without it you can still import by pasting the songs or picking a CSV file.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = clientId,
            onValueChange = { clientId = it },
            label = { Text("Client ID") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = secret,
            onValueChange = { secret = it },
            label = { Text("Client Secret") },
            singleLine = true,
            visualTransformation = if (showSecret) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                IconButton(onClick = { showSecret = !showSecret }) {
                    Icon(if (showSecret) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, if (showSecret) "Hide" else "Show")
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = { vm.saveTidal(app.navimuse.net.TidalLogin(clientId.trim(), secret.trim())) },
                enabled = clientId.isNotBlank() && secret.isNotBlank(),
            ) { Text("Save") }
            if (current != null) OutlinedButton(onClick = { vm.saveTidal(null) }) { Text("Remove") }
        }
        Spacer(Modifier.height(8.dp))
    }
}

/**
 * Your Tidarr, so songs and albums found on TIDAL in Search can be downloaded into your library.
 * The app only adds downloads to its queue and reads the queue.
 */
@Composable
private fun TidarrSettings(vm: AppViewModel) {
    val current by vm.tidarrLogin.collectAsState()
    val tidal by vm.tidalLogin.collectAsState()
    val scope = rememberCoroutineScope()
    var address by remember(current) { mutableStateOf(current?.baseUrl ?: "") }
    var key by remember(current) { mutableStateOf(current?.apiKey ?: "") }
    var showKey by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var statusIsError by remember { mutableStateOf(false) }

    fun login(): app.navimuse.net.TidarrLogin? =
        ServerUrl.normalize(address)?.let { app.navimuse.net.TidarrLogin(it, key.trim()) }

    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "Download from TIDAL right from Search: songs and albums go to Tidarr's queue, and Tidarr saves them into your music " +
                "folder, where Navidrome finds them. If Tidarr asks for a password, enter that password here, or its API key " +
                "(Tidarr's Settings → Authentication). If it doesn't, leave it empty. The app only adds downloads and reads the queue; " +
                "it never removes anything or changes Tidarr's settings." +
                if (tidal == null) " Searching TIDAL also needs your TIDAL app (above)." else "",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = address,
            onValueChange = { address = it; status = null },
            label = { Text("Tidarr address") },
            placeholder = { Text("http://192.168.0.26:8484") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = key,
            onValueChange = { key = it; status = null },
            label = { Text("Password or API key (if Tidarr has one)") },
            singleLine = true,
            visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                IconButton(onClick = { showKey = !showKey }) {
                    Icon(if (showKey) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, if (showKey) "Hide" else "Show")
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        status?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = if (statusIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(
                onClick = {
                    val l = login() ?: run {
                        status = "That address doesn't look right."
                        statusIsError = true
                        return@OutlinedButton
                    }
                    busy = true
                    status = null
                    scope.launch {
                        val problem = vm.testTidarr(l)
                        busy = false
                        statusIsError = problem != null
                        status = problem ?: "Connected to Tidarr."
                    }
                },
                enabled = !busy && address.isNotBlank(),
            ) { Text(if (busy) "Testing…" else "Test") }
            Button(
                onClick = { login()?.let(vm::saveTidarr) ?: run { status = "That address doesn't look right."; statusIsError = true } },
                enabled = address.isNotBlank(),
            ) { Text("Save") }
            if (current != null) OutlinedButton(onClick = { vm.saveTidarr(null) }) { Text("Remove") }
        }
        if (current != null) {
            TextButton(onClick = { vm.askTidarrSignIn() }) { Text("Sign Tidarr in to TIDAL again") }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun AudioMuseSettings(vm: AppViewModel) {
    val current by vm.audioMuseLogin.collectAsState()
    val scope = rememberCoroutineScope()
    var address by remember(current) { mutableStateOf(current?.baseUrl ?: "") }
    var token by remember(current) { mutableStateOf(current?.token ?: "") }
    var serverName by remember(current) { mutableStateOf(current?.serverName ?: "") }
    var showToken by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var statusIsError by remember { mutableStateOf(false) }

    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "Daily Mixes, song radio, similar songs and song paths already work through Navidrome's AudioMuse-AI plugin. " +
                "Add AudioMuse-AI here only for mood search. The app sends it searches and nothing else; its clean-up, clustering and delete functions are blocked.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = address,
            onValueChange = { address = it },
            label = { Text("AudioMuse-AI address") },
            placeholder = { Text("http://192.168.1.10:8000") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = token,
            onValueChange = { token = it },
            label = { Text("API token (if login is on)") },
            singleLine = true,
            visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                IconButton(onClick = { showToken = !showToken }) {
                    Icon(if (showToken) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, if (showToken) "Hide" else "Show")
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = serverName,
            onValueChange = { serverName = it },
            label = { Text("Server name in AudioMuse-AI (only with several servers)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        status?.let {
            Text(it, color = if (statusIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.bodySmall)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = {
                    busy = true
                    status = null
                    scope.launch {
                        val err = vm.saveAudioMuse(address, token, serverName)
                        statusIsError = err != null
                        status = err ?: "Connected. Mood search is ready on the Mixes tab."
                        busy = false
                    }
                },
                enabled = !busy && address.isNotBlank(),
            ) {
                if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text("Test and save")
            }
            if (current != null) {
                OutlinedButton(onClick = {
                    vm.removeAudioMuse()
                    status = "Removed."
                    statusIsError = false
                }) { Text("Remove") }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

/** An admin types their Navidrome username and password to show the hidden settings for a while. */
@Composable
private fun UnlockAdminDialog(vm: AppViewModel, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var username by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { if (!working) onDismiss() },
        properties = androidx.compose.ui.window.DialogProperties(securePolicy = androidx.compose.ui.window.SecureFlagPolicy.SecureOn),
        icon = { Icon(Icons.Filled.Lock, null) },
        title = { Text("Show admin settings") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "An admin's Navidrome username and password. Nothing is saved, and the settings hide again after " +
                        "${AppViewModel.UNLOCK_MINUTES} minutes.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    username,
                    { username = it },
                    label = { Text("Admin username") },
                    singleLine = true,
                    enabled = !working,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    password,
                    { password = it },
                    label = { Text("Password") },
                    singleLine = true,
                    enabled = !working,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !working && username.isNotBlank() && password.isNotEmpty(),
                onClick = {
                    working = true
                    error = null
                    scope.launch {
                        val problem = vm.unlockAsAdmin(username, password)
                        working = false
                        if (problem == null) onDismiss() else error = problem
                    }
                },
            ) { Text("Show") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !working) { Text("Cancel") } },
    )
}
