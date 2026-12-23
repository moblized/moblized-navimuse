package app.navimuse.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.navimuse.net.TidalPlaylistInfo
import app.navimuse.ui.AppViewModel
import app.navimuse.ui.Route
import app.navimuse.ui.components.EmptyBox
import app.navimuse.ui.components.FloatingTopBar
import app.navimuse.ui.components.LoadBox
import app.navimuse.ui.components.LocalUi
import app.navimuse.ui.components.rememberLoad
import app.navimuse.ui.icons.Icon
import app.navimuse.ui.theme.ArtShape
import coil3.compose.AsyncImage

private val GENRES = listOf(
    "Country", "Rock", "Metal", "Pop", "Hip-Hop", "R&B", "Christian", "Indie", "Electronic", "Latin", "Folk", "Blues", "Jazz", "K-Pop",
)

/**
 * New releases by genre: TIDAL's playlists of new music, to make one of yours that follows it
 * (picking one opens its import, where "Keep updated from TIDAL" is on).
 */
@Composable
fun NewReleasesScreen(vm: AppViewModel, onBack: () -> Unit) {
    val ui = LocalUi.current
    var genre by rememberSaveable { mutableStateOf(GENRES.first()) }
    var typed by rememberSaveable { mutableStateOf("") }
    val loaded = rememberLoad(genre, cache = "newReleases") { vm.newMusicPlaylists(genre) }
    Column(Modifier.fillMaxSize()) {
        FloatingTopBar("New releases", solid = true, onBack = onBack)
        Text(
            "Pick a playlist of new music. Yours is made from it, and gets the new songs by itself as TIDAL adds them. " +
                "Songs you don't have download with Tidarr when you open it.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            GENRES.forEach { g ->
                FilterChip(
                    selected = genre == g,
                    onClick = {
                        genre = g
                        typed = ""
                    },
                    label = { Text(g) },
                )
            }
        }
        OutlinedTextField(
            value = typed,
            onValueChange = { typed = it },
            label = { Text("Another kind of music") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { if (typed.isNotBlank()) genre = typed.trim() }),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        )
        LoadBox(loaded) { found ->
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 8.dp, bottom = 32.dp)) {
                if (found.isEmpty()) item { EmptyBox("TIDAL has no playlists of new $genre. Try other words.") }
                items(found, key = { it.id }) { p ->
                    PlaylistInfoRow(p) { ui.navigate(Route.ImportPage(vm.stageImport(AppViewModel.ImportSource.Tidal(p.link)))) }
                }
            }
        }
    }
}

@Composable
private fun PlaylistInfoRow(p: TidalPlaylistInfo, onClick: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(64.dp).clip(ArtShape).background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.AutoMirrored.Filled.QueueMusic, null, tint = muted)
            if (p.cover != null) AsyncImage(p.cover, null, contentScale = ContentScale.Crop, modifier = Modifier.size(64.dp))
        }
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(p.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(if (p.byTidal) "By TIDAL" else "By a listener", p.updated?.let { "updated $it" }).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = muted,
            )
            p.description?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
