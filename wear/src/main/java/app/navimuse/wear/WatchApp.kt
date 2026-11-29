package app.navimuse.wear

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.NewReleases
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.FilledIconButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.IconButton
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import app.navimuse.watchlink.WatchProtocol
import app.navimuse.watchlink.WatchProtocol.Command
import app.navimuse.watchlink.WatchProtocol.Lists
import kotlinx.coroutines.delay

/** NaviMuse's red, from its icon. */
private val Accent = Color(0xFFE53935)

private object Routes {
    const val NOW = "now"
    const val LIBRARY = "library"
    const val PLAYLISTS = "playlists"
    const val RECENT = "albums/recent"
    const val NEWEST = "albums/newest"
    const val PLAYLIST = "playlist/{id}"

    fun playlist(id: String) = "playlist/$id"
}

@Composable
fun WatchApp(link: PhoneLink) {
    MaterialTheme {
        AppScaffold {
            val nav = rememberSwipeDismissableNavController()
            SwipeDismissableNavHost(navController = nav, startDestination = Routes.NOW) {
                composable(Routes.NOW) { NowPlayingScreen(link, onLibrary = { nav.navigate(Routes.LIBRARY) }) }
                composable(Routes.LIBRARY) { LibraryScreen(link, nav) }
                composable(Routes.PLAYLISTS) { ListScreen(link, nav, Lists.PLAYLISTS, "Playlists", Icons.AutoMirrored.Filled.QueueMusic) }
                composable(Routes.RECENT) { ListScreen(link, nav, Lists.RECENT, "Played lately", Icons.Filled.Album) }
                composable(Routes.NEWEST) { ListScreen(link, nav, Lists.NEWEST, "Added lately", Icons.Filled.Album) }
                composable(Routes.PLAYLIST) { entry ->
                    PlaylistScreen(link, nav, entry.arguments?.getString("id").orEmpty())
                }
            }
        }
    }
}

/** Back to what's playing, once something new is playing. */
private fun NavHostController.backToNowPlaying() {
    popBackStack(Routes.NOW, inclusive = false)
}

// --- now playing -----------------------------------------------------------------------------

@Composable
private fun NowPlayingScreen(link: PhoneLink, onLibrary: () -> Unit) {
    val now by link.now.collectAsStateWithLifecycle()
    val phone by link.phone.collectAsStateWithLifecycle()
    // The crown turns the phone's volume.
    val focus = remember { FocusRequester() }
    var turned by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) { focus.requestFocus() }
    ScreenScaffold {
        Box(
            Modifier
                .fillMaxSize()
                .onRotaryScrollEvent { e ->
                    turned += e.verticalScrollPixels
                    while (turned >= CROWN_STEP) {
                        turned -= CROWN_STEP
                        link.tap(Command.VOLUME_UP)
                    }
                    while (turned <= -CROWN_STEP) {
                        turned += CROWN_STEP
                        link.tap(Command.VOLUME_DOWN)
                    }
                    true
                }
                .focusRequester(focus)
                .focusable(),
            contentAlignment = Alignment.Center,
        ) {
            val song = now
            when {
                song != null -> Playing(link, song, onLibrary)
                phone == Phone.MISSING -> Message(
                    title = "Phone not found",
                    body = "Keep your phone nearby with Bluetooth on, and NaviMuse installed on it.",
                    action = "Try again",
                    icon = Icons.Filled.Refresh,
                ) { link.tap(Command.HELLO) }
                phone == Phone.LOOKING -> Message(title = "NaviMuse", body = "Looking for your phone…")
                else -> Message(
                    title = "Nothing playing",
                    body = "Pick something from your library, or start music on your phone.",
                    action = "Library",
                    icon = Icons.Filled.LibraryMusic,
                    onAction = onLibrary,
                )
            }
        }
    }
}

@Composable
private fun Playing(link: PhoneLink, song: NowPlaying, onLibrary: () -> Unit) {
    // The progress ring moves on by itself while playing.
    val clock by produceState(System.currentTimeMillis(), song) {
        while (true) {
            value = System.currentTimeMillis()
            if (!song.playing) break
            delay(1000)
        }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        song.art?.let { art ->
            Image(art, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().alpha(0.45f))
        }
        // Darker toward the edges, so the text and buttons read on any cover.
        Box(
            Modifier.fillMaxSize().background(
                Brush.radialGradient(listOf(Color.Black.copy(alpha = 0.35f), Color.Black.copy(alpha = 0.85f))),
            ),
        )
        ProgressRing(song.progressAt(clock))
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                song.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                textAlign = TextAlign.Center,
                modifier = Modifier.basicMarquee(),
            )
            Text(
                song.artist,
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.75f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                IconButton(onClick = { link.tap(Command.PREVIOUS) }) {
                    Icon(Icons.Filled.SkipPrevious, contentDescription = "Previous")
                }
                FilledIconButton(onClick = { link.tap(Command.TOGGLE) }, modifier = Modifier.size(56.dp)) {
                    Icon(
                        if (song.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = if (song.playing) "Pause" else "Play",
                        modifier = Modifier.size(30.dp),
                    )
                }
                IconButton(onClick = { link.tap(Command.NEXT) }) {
                    Icon(Icons.Filled.SkipNext, contentDescription = "Next")
                }
            }
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                IconButton(onClick = { link.tap(Command.FAVOURITE) }) {
                    Icon(
                        if (song.starred) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                        contentDescription = if (song.starred) "Remove from favourites" else "Add to favourites",
                        tint = if (song.starred) Accent else Color.White,
                    )
                }
                IconButton(onClick = { link.tap(Command.RADIO) }) {
                    Icon(Icons.Filled.Radio, contentDescription = "Radio from this song")
                }
                IconButton(onClick = onLibrary) {
                    Icon(Icons.Filled.LibraryMusic, contentDescription = "Library")
                }
            }
        }
    }
}

/** How far into the song, as a ring around the edge of the screen. */
@Composable
private fun ProgressRing(progress: Float) {
    Canvas(Modifier.fillMaxSize().padding(3.dp)) {
        val stroke = 4.dp.toPx()
        val inset = stroke / 2
        val arc = Size(size.width - stroke, size.height - stroke)
        drawArc(Color.White.copy(alpha = 0.15f), -90f, 360f, false, Offset(inset, inset), arc, style = Stroke(stroke))
        if (progress > 0f) {
            drawArc(Accent, -90f, 360f * progress, false, Offset(inset, inset), arc, style = Stroke(stroke, cap = StrokeCap.Round))
        }
    }
}

@Composable
private fun Message(title: String, body: String, action: String? = null, icon: ImageVector? = null, onAction: () -> Unit = {}) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Text(body, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, color = Color.White.copy(alpha = 0.75f))
        if (action != null) {
            Button(
                onClick = onAction,
                icon = { if (icon != null) Icon(icon, contentDescription = null) },
                label = { Text(action) },
            )
        }
    }
}

// --- library ---------------------------------------------------------------------------------

@Composable
private fun LibraryScreen(link: PhoneLink, nav: NavHostController) {
    val list = rememberTransformingLazyColumnState()
    ScreenScaffold(scrollState = list) { padding ->
        TransformingLazyColumn(state = list, contentPadding = padding) {
            item { ListHeader { Text("Library") } }
            item {
                Wide("Shuffle favourites", Icons.Filled.Shuffle) {
                    link.tap(Command.SHUFFLE_FAVOURITES)
                    nav.backToNowPlaying()
                }
            }
            item { Wide("Playlists", Icons.AutoMirrored.Filled.QueueMusic) { nav.navigate(Routes.PLAYLISTS) } }
            item { Wide("Played lately", Icons.Filled.History) { nav.navigate(Routes.RECENT) } }
            item { Wide("Added lately", Icons.Filled.NewReleases) { nav.navigate(Routes.NEWEST) } }
        }
    }
}

/** Playlists or albums, from the phone. A playlist opens (play or shuffle); an album plays. */
@Composable
private fun ListScreen(link: PhoneLink, nav: NavHostController, what: String, title: String, icon: ImageVector) {
    var attempt by remember { mutableIntStateOf(0) }
    val answer by produceState<WatchProtocol.ListAnswer?>(null, what, attempt) {
        value = null
        value = link.list(what)
    }
    val list = rememberTransformingLazyColumnState()
    ScreenScaffold(scrollState = list) { padding ->
        TransformingLazyColumn(state = list, contentPadding = padding) {
            item { ListHeader { Text(title) } }
            val a = answer
            val error = a?.error
            when {
                a == null -> item { Note("Asking your phone…") }
                error != null -> {
                    item { Note(error) }
                    item { Wide("Try again", Icons.Filled.Refresh) { attempt++ } }
                }
                a.entries.isEmpty() -> item { Note("Nothing here yet.") }
                else -> items(a.entries.size) { i ->
                    val e = a.entries[i]
                    Wide(e.name, icon, detail = e.detail) {
                        if (what == Lists.PLAYLISTS) {
                            nav.navigate(Routes.playlist(e.id))
                        } else {
                            link.tap(Command.playAlbum(e.id))
                            nav.backToNowPlaying()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaylistScreen(link: PhoneLink, nav: NavHostController, id: String) {
    val list = rememberTransformingLazyColumnState()
    ScreenScaffold(scrollState = list) { padding ->
        TransformingLazyColumn(state = list, contentPadding = padding) {
            item { ListHeader { Text("Playlist") } }
            item {
                Wide("Play", Icons.Filled.PlayArrow) {
                    link.tap(Command.playPlaylist(id, shuffle = false))
                    nav.backToNowPlaying()
                }
            }
            item {
                Wide("Shuffle", Icons.Filled.Shuffle) {
                    link.tap(Command.playPlaylist(id, shuffle = true))
                    nav.backToNowPlaying()
                }
            }
        }
    }
}

@Composable
private fun Wide(label: String, icon: ImageVector, detail: String? = null, onClick: () -> Unit) {
    val second: (@Composable RowScope.() -> Unit)? = if (detail.isNullOrBlank()) {
        null
    } else {
        { Text(detail, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        icon = { Icon(icon, contentDescription = null) },
        secondaryLabel = second,
        label = { Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis) },
    )
}

@Composable
private fun Note(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        textAlign = TextAlign.Center,
        color = Color.White.copy(alpha = 0.75f),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
    )
}

/** How far the crown turns for one step of volume. */
private const val CROWN_STEP = 60f
