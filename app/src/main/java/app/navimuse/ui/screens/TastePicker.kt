package app.navimuse.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.navimuse.net.Artist
import app.navimuse.ui.AppViewModel
import app.navimuse.ui.components.Cover
import app.navimuse.ui.friendly
import app.navimuse.ui.icons.Icon
import kotlinx.coroutines.launch

/**
 * "What do you listen to?": pick artists (they become your favourites on Navidrome, so every
 * phone knows them) and, if you like, genres. Daily Mixes start from them. Shown by itself right
 * after signing in on a phone ([firstTime]: Skip instead of back), and from Settings → Playback.
 */
@Composable
fun TastePicker(vm: AppViewModel, firstTime: Boolean, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var choices by remember { mutableStateOf<AppViewModel.TasteChoices?>(null) }
    var picked by remember { mutableStateOf(emptySet<String>()) }
    var genres by remember { mutableStateOf(emptySet<String>()) }
    var query by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }

    LaunchedEffect(attempt) {
        error = null
        runCatching { vm.tasteChoices() }
            .onSuccess {
                choices = it
                picked = it.picked
                genres = it.pickedGenres
            }
            .onFailure { error = friendly(it) }
    }
    val leave = {
        if (firstTime) vm.tastesDone()
        onClose()
    }
    BackHandler(enabled = !saving) { leave() }

    val shown = remember(choices, query) {
        val all = choices?.artists.orEmpty()
        val q = query.trim()
        if (q.isEmpty()) all else all.filter { it.name.contains(q, ignoreCase = true) }
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!firstTime) {
                    IconButton(onClick = leave, enabled = !saving) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                }
                Spacer(Modifier.weight(1f))
                if (firstTime) TextButton(onClick = leave, enabled = !saving) { Text("Skip") }
            }
            Text(
                "What do you listen to?",
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            Text(
                "Pick artists you like, and genres if you want. Your Daily Mixes start from them, and the artists " +
                    "become your favourites, so your other phones know them too.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 10.dp),
            )
            OutlinedTextField(
                query,
                { query = it },
                placeholder = { Text("Find an artist") },
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                trailingIcon = {
                    if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Close, "Clear") }
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
            val c = choices
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when {
                    c == null && error != null -> Column(
                        Modifier.align(Alignment.Center).padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(error.orEmpty(), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Button(onClick = { attempt++ }) { Text("Try again") }
                    }
                    c == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                    else -> LazyVerticalGrid(
                        columns = GridCells.Adaptive(104.dp),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        if (query.isBlank() && c.genres.isNotEmpty()) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                Column(Modifier.padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("Genres", style = MaterialTheme.typography.titleMedium)
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        c.genres.forEach { g ->
                                            val on = g.name in genres
                                            FilterChip(
                                                selected = on,
                                                onClick = { genres = if (on) genres - g.name else genres + g.name },
                                                label = { Text(g.name) },
                                                leadingIcon = if (on) { { Icon(Icons.Filled.Check, null, Modifier.size(18.dp)) } } else null,
                                                enabled = !saving,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Text(
                                if (query.isBlank()) "Artists" else "Artists matching \"${query.trim()}\"",
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.padding(horizontal = 4.dp),
                            )
                        }
                        if (shown.isEmpty()) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                Text(
                                    "No artists with that name in your library.",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 4.dp),
                                )
                            }
                        }
                        items(shown, key = { it.id }) { a ->
                            val on = a.id in picked
                            ArtistPick(a, on, enabled = !saving) { picked = if (on) picked - a.id else picked + a.id }
                        }
                    }
                }
            }
            val count = picked.size
            Button(
                enabled = c != null && !saving,
                onClick = {
                    val ready = c ?: return@Button
                    saving = true
                    scope.launch {
                        vm.saveTastes(ready, picked, genres)
                        saving = false
                        onClose()
                    }
                },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).height(52.dp),
            ) {
                Text(
                    when {
                        saving -> "Saving…"
                        count == 0 && genres.isEmpty() -> "Done"
                        count == 0 -> "Done (${genres.size} genre${if (genres.size == 1) "" else "s"})"
                        else -> "Done ($count artist${if (count == 1) "" else "s"})"
                    },
                )
            }
        }
    }
}

@Composable
private fun ArtistPick(artist: Artist, picked: Boolean, enabled: Boolean, onToggle: () -> Unit) {
    Column(
        Modifier.clickable(enabled = enabled, onClick = onToggle).padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Cover(artist.coverArt, size = 92.dp, shape = CircleShape, placeholder = Icons.Filled.Person, seed = artist.name)
            if (picked) {
                Box(
                    Modifier.size(92.dp).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.55f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.Check, "Picked", tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(40.dp))
                }
            }
        }
        Text(
            artist.name,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            color = if (picked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}
