package app.navimuse.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.TextButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.navimuse.net.Album
import app.navimuse.net.Song
import app.navimuse.net.TidalAlbum
import app.navimuse.net.TidalArtist
import app.navimuse.net.TidalMatch
import app.navimuse.net.TidalSearch
import app.navimuse.net.TidalTrack
import app.navimuse.net.TidarrItem
import app.navimuse.net.TidarrStatus
import app.navimuse.ui.components.QualityBadge
import app.navimuse.ui.components.SectionHeader
import app.navimuse.ui.icons.Icon
import app.navimuse.ui.theme.ArtShape
import coil3.compose.AsyncImage

/** Where a TIDAL search is: not asked (no TIDAL app), on its way, failed, or found. */
sealed interface TidalLookup {
    data object Off : TidalLookup
    data object Searching : TidalLookup
    data class Failed(val message: String) : TidalLookup
    data class Found(val result: TidalSearch) : TidalLookup
}

/**
 * Search's "On TIDAL" part: songs and albums from TIDAL, each with a button that sends it to
 * Tidarr (and then shows how far it is). Things already in your library say so instead.
 */
fun LazyListScope.tidalResults(
    lookup: TidalLookup,
    librarySongs: List<Song>,
    libraryAlbums: List<Album>,
    libraryArtists: List<String>,
    downloads: Map<String, TidarrStatus>,
    tidarrReady: Boolean,
    onDownload: (TidarrItem) -> Unit,
    onOpenArtist: (TidalArtist) -> Unit,
) {
    if (lookup == TidalLookup.Off) return
    item(key = "tidal-header") { SectionHeader("On TIDAL") }
    if (!tidarrReady) {
        item(key = "tidal-setup") { TidalNote("To download from here, add your Tidarr in Settings → Tidarr.") }
    }
    when (lookup) {
        TidalLookup.Off -> Unit
        TidalLookup.Searching -> item(key = "tidal-wait") { TidalNote("Searching TIDAL…") }
        is TidalLookup.Failed -> item(key = "tidal-failed") { TidalNote(lookup.message) }
        is TidalLookup.Found -> {
            val r = lookup.result
            if (r.isEmpty) item(key = "tidal-none") { TidalNote("Nothing on TIDAL either.") }
            items(r.artists, key = { "tidal-ar-${it.id}" }) { a ->
                ArtistRow(
                    artist = a,
                    inLibrary = libraryArtists.any { TidalMatch.plain(it) == TidalMatch.plain(a.name) },
                    onOpen = { onOpenArtist(a) },
                )
            }
            items(r.tracks, key = { "tidal-t-${it.id}" }) { t ->
                TidalRow(
                    title = t.title + (t.version?.let { " ($it)" } ?: ""),
                    detail = listOfNotNull(t.artists.joinToString(", ").ifBlank { null }, t.album).joinToString(" · "),
                    tags = t.tags,
                    cover = null,
                    placeholder = Icons.Filled.MusicNote,
                    inLibrary = TidalMatch.inLibrary(t, librarySongs),
                    status = downloads[t.id],
                ) { onDownload(tidarrItem(t)) }
            }
            items(r.albums, key = { "tidal-a-${it.id}" }) { a ->
                TidalAlbumRow(a, TidalMatch.inLibrary(a, libraryAlbums), downloads[a.id]) { onDownload(tidarrItem(a)) }
            }
        }
    }
}

private fun tidarrItem(t: TidalTrack) =
    TidarrItem(t.id, TidarrItem.Kind.TRACK, t.title, t.artists.joinToString(", "))

fun tidarrItem(a: TidalAlbum) =
    TidarrItem(a.id, TidarrItem.Kind.ALBUM, a.title, a.artists.joinToString(", "))

/** An album on TIDAL: cover, artist, year, kind (EP, single), songs; and its download button. */
@Composable
fun TidalAlbumRow(a: TidalAlbum, inLibrary: Boolean, status: TidarrStatus?, onDownload: () -> Unit) {
    TidalRow(
        title = a.title,
        detail = listOfNotNull(
            a.artists.joinToString(", ").ifBlank { null },
            a.year.takeIf { it > 0 }?.toString(),
            when (a.kind) {
                "EP" -> "EP"
                "SINGLE" -> "Single"
                else -> null
            },
            a.trackCount.takeIf { it > 0 }?.let { if (it == 1) "1 song" else "$it songs" },
        ).joinToString(" · "),
        tags = a.tags,
        cover = a.cover,
        placeholder = Icons.Filled.Album,
        inLibrary = inLibrary,
        status = status,
        onDownload = onDownload,
    )
}

/**
 * An artist on TIDAL: tap for their albums. Downloading is from there, where what you have
 * already is left out (a whole artist at once would bring duplicates).
 */
@Composable
private fun ArtistRow(artist: TidalArtist, inLibrary: Boolean, onOpen: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(48.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.Person, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            if (artist.picture != null) AsyncImage(artist.picture, null, contentScale = ContentScale.Crop, modifier = Modifier.size(48.dp))
        }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(artist.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                if (inLibrary) "Artist · in your library" else "Artist",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Their albums", Modifier.padding(end = 12.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Asks before sending an artist's albums you don't have to Tidarr. */
@Composable
fun DownloadMissingDialog(artist: TidalArtist, missing: Int, have: Int, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Download $missing by ${artist.name}?") },
        text = {
            Text(
                (if (missing == 1) "The 1 album, EP or single" else "The $missing albums, EPs and singles") +
                    " of theirs on TIDAL that aren't in your library go to Tidarr." +
                    if (have > 0) " The $have you have already are left out, so nothing doubles up." else "",
            )
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Download $missing") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun TidalRow(
    title: String,
    detail: String,
    tags: List<String>,
    cover: String?,
    placeholder: ImageVector,
    inLibrary: Boolean,
    status: TidarrStatus?,
    onDownload: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(48.dp).clip(ArtShape).background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            Icon(placeholder, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            if (cover != null) AsyncImage(cover, null, contentScale = ContentScale.Crop, modifier = Modifier.size(48.dp))
        }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                qualityOf(tags)?.let { (label, strong) -> QualityBadge(label, strong = strong) }
                Text(
                    detail,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        DownloadState(inLibrary, status, onDownload)
    }
}

/** The best quality TIDAL has it in, as a badge: Atmos, Hi-Res or nothing (CD quality). */
private fun qualityOf(tags: List<String>): Pair<String, Boolean>? = when {
    "DOLBY_ATMOS" in tags -> "Atmos" to true
    "HIRES_LOSSLESS" in tags -> "Hi-Res" to false
    else -> null
}

@Composable
private fun DownloadState(inLibrary: Boolean, status: TidarrStatus?, onDownload: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Box(Modifier.width(72.dp), contentAlignment = Alignment.Center) {
        when (status) {
            null -> if (inLibrary) {
                Text("In library", style = MaterialTheme.typography.labelMedium, color = muted)
            } else {
                IconButton(onClick = onDownload) { Icon(Icons.Filled.Download, "Download with Tidarr") }
            }
            TidarrStatus.QUEUED -> Icon(Icons.Filled.Schedule, "Waiting in Tidarr", tint = muted)
            TidarrStatus.DOWNLOADING, TidarrStatus.PROCESSING -> CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
            TidarrStatus.FINISHED -> Icon(Icons.Filled.CheckCircle, "Downloaded", tint = MaterialTheme.colorScheme.primary)
            // Tidarr keeps failed downloads in its queue, with the reason and a retry button.
            TidarrStatus.FAILED -> Icon(Icons.Filled.ErrorOutline, "Download failed. Open Tidarr to see why", tint = MaterialTheme.colorScheme.error)
            // TIDAL marks it as AI-made: never downloaded.
            TidarrStatus.AI_MADE -> Text("AI-made", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
fun TidalNote(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}
