package app.navimuse.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.navimuse.net.TidalArtist
import app.navimuse.net.TidalMatch
import app.navimuse.net.TidarrStatus
import app.navimuse.ui.AppViewModel
import app.navimuse.ui.components.ActionPill
import app.navimuse.ui.components.FloatingTopBar
import app.navimuse.ui.components.Load
import app.navimuse.ui.components.SectionHeader
import app.navimuse.ui.components.rememberLoad
import app.navimuse.ui.icons.Icon
import coil3.compose.AsyncImage

/**
 * An artist on TIDAL: their albums, EPs and singles, newest first, each with a button that sends
 * it to Tidarr; and "Download everything" (after asking). Albums you have already say so.
 */
@Composable
fun TidalArtistScreen(vm: AppViewModel, artist: TidalArtist, onBack: () -> Unit) {
    val downloads by vm.tidarrDownloads.collectAsState()
    val tidarr by vm.tidarrLogin.collectAsState()
    var askAll by remember { mutableStateOf(false) }
    val albums = rememberLoad("tidal-artist", artist.id) { vm.tidalArtistAlbums(artist.id, artist.name) }
    // Your library's albums by them, to mark what you have.
    val mine = rememberLoad("tidal-artist-library", artist.name) {
        runCatching { vm.api().search(artist.name).albums }.getOrDefault(emptyList())
    }

    if (askAll) {
        DownloadArtistDialog(artist, onDismiss = { askAll = false }) {
            askAll = false
            vm.downloadWithTidarr(tidarrItem(artist))
        }
    }

    Column(Modifier.fillMaxSize()) {
        FloatingTopBar("On TIDAL", solid = true, onBack = onBack)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
            item(key = "head") {
                Column(
                    Modifier.fillMaxWidth().padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        Modifier.size(140.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Filled.Person, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (artist.picture != null) {
                            AsyncImage(artist.picture, null, contentScale = ContentScale.Crop, modifier = Modifier.size(140.dp))
                        }
                    }
                    Text(artist.name, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
                    when (downloads[artist.id]) {
                        null -> ActionPill("Download everything", Icons.Filled.Download, primary = true) { askAll = true }
                        TidarrStatus.FINISHED -> Text("Everything by ${artist.name} is downloaded.", color = MaterialTheme.colorScheme.primary)
                        TidarrStatus.FAILED -> Text("Tidarr couldn't download everything. Open Tidarr to see why.", color = MaterialTheme.colorScheme.error)
                        else -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Text("Tidarr is downloading everything by ${artist.name}", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    if (tidarr == null) TidalNote("To download from here, add your Tidarr in Settings → Tidarr.")
                }
            }
            val list = albums.value
            val error = (albums.state as? Load.Failed)?.message
            when {
                error != null -> item(key = "error") { TidalNote(error) }
                list == null -> item(key = "loading") { TidalNote("Asking TIDAL…") }
                list.isEmpty() -> item(key = "none") { TidalNote("TIDAL has no albums by ${artist.name}.") }
                else -> {
                    item(key = "albums") { SectionHeader("Albums, EPs and singles") }
                    val have = mine.value.orEmpty()
                    items(list, key = { it.id }) { a ->
                        TidalAlbumRow(a, TidalMatch.inLibrary(a, have), downloads[a.id]) { vm.downloadWithTidarr(tidarrItem(a)) }
                    }
                }
            }
        }
    }
}
