package com.wristplayer.phone

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wristplayer.protocol.Playlist
import com.wristplayer.protocol.WatchLibrary
import com.wristplayer.protocol.WatchSong
import kotlinx.coroutines.launch
import java.util.UUID

/** The songs on the watch, with search and delete. */
@Composable
fun SongsScreen(watch: WatchState) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var search by rememberSaveable { mutableStateOf("") }
    var picked by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var confirm by remember { mutableStateOf(false) }
    val library = watch.library ?: return Empty("The songs on your watch show up here once it's connected.")
    // Songs may have been deleted on the watch in the meantime.
    val selected = picked.filter { id -> library.songs.any { it.id == id } }
    val connected = watch.status is WatchStatus.Ready

    BackHandler(selected.isNotEmpty()) { picked = emptyList() }
    Column {
        Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (selected.isEmpty()) {
                SearchField(search, Modifier.weight(1f)) { search = it }
                IconButton(onClick = { scope.launch { WatchRepo.refresh(context) } }, enabled = connected && !watch.busy) {
                    if (watch.busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    else Icon(painterResource(R.drawable.ic_refresh), "Refresh")
                }
            } else {
                Text("${selected.size} selected", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = { picked = emptyList() }) { Text("Cancel") }
                IconButton(onClick = { confirm = true }, enabled = connected && !watch.busy) {
                    Icon(painterResource(R.drawable.ic_delete), "Delete from watch", tint = MaterialTheme.colorScheme.error)
                }
            }
        }
        val shown = library.songs.matching(search)
        if (shown.isEmpty()) Empty(if (library.songs.isEmpty()) "No songs on your watch yet. Add some from the Send tab." else "No songs match.")
        LazyColumn(Modifier.fillMaxSize()) {
            items(shown, key = { it.id }) { SongRow(it, it.id in selected) { picked = selected.toggle(it.id) } }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Delete ${songCount(selected.size)} from the watch?") },
        text = { Text("The files on your phone stay where they are.") },
        confirmButton = {
            TextButton(onClick = {
                confirm = false
                // Started outside the launch, so it happens even if this screen goes away.
                val deleted = WatchRepo.deleteSongs(context, selected)
                scope.launch { if (deleted.await()) picked = emptyList() }
            }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } }
    )
}

@Composable
fun PlaylistsScreen(watch: WatchState, edit: (String) -> Unit) {
    val library = watch.library ?: return Empty("Your playlists show up here once your watch is connected.")
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            FilledTonalButton(
                onClick = { edit("") }, enabled = watch.status is WatchStatus.Ready && library.songs.isNotEmpty(),
                modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(56.dp)
            ) {
                Icon(painterResource(R.drawable.ic_plus), null)
                Spacer(Modifier.width(8.dp))
                Text("New playlist")
            }
        }
        if (library.playlists.isEmpty()) item {
            Empty(if (library.songs.isEmpty()) "Send some songs to your watch first, then group them into playlists." else "Group the songs on your watch into playlists.")
        }
        items(library.playlists, key = { it.id }) {
            ListItem(
                leadingContent = { Cover(it.name) },
                headlineContent = { Text(it.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                supportingContent = { Text(songCount(it.songs.size)) },
                modifier = Modifier.clickable { edit(it.id) }
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistEditor(
    library: WatchLibrary?, id: String?, snackbar: SnackbarHostState, onUnsaved: (Boolean) -> Unit, close: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val watch by WatchRepo.state.collectAsState()
    val old = remember { library?.playlists?.find { it.id == id } }
    var name by rememberSaveable { mutableStateOf(old?.name.orEmpty()) }
    var chosen by rememberSaveable { mutableStateOf(old?.songs.orEmpty()) }
    var search by rememberSaveable { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    val newId = rememberSaveable { id ?: UUID.randomUUID().toString() }
    val canSave = name.isNotBlank() && chosen.isNotEmpty() && !watch.busy
    val unsaved = name != old?.name.orEmpty() || chosen != old?.songs.orEmpty()
    SideEffect { onUnsaved(unsaved) }

    BackHandler(onBack = close)
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(if (id == null) "New playlist" else "Edit playlist") },
                navigationIcon = { IconButton(onClick = close) { Icon(painterResource(R.drawable.ic_back), "Back") } },
                actions = {
                    if (id != null) IconButton(onClick = { confirm = true }, enabled = !watch.busy) { Icon(painterResource(R.drawable.ic_delete), "Delete playlist") }
                    Button(enabled = canSave, onClick = {
                        val saved = WatchRepo.savePlaylist(context, Playlist(newId, name.trim(), chosen))
                        scope.launch { if (saved.await()) close() }
                    }) { Text("Save") }
                    Spacer(Modifier.width(8.dp))
                }
            )
        }
    ) { inner ->
        Column(Modifier.padding(inner).imePadding()) {
            OutlinedTextField(name, { name = it.take(40) }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), label = { Text("Name") }, singleLine = true)
            Text("${songCount(chosen.size)} · plays in the order you tick them", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            SearchField(search, Modifier.padding(horizontal = 16.dp).fillMaxWidth()) { search = it }
            LazyColumn(Modifier.fillMaxSize()) {
                items(library?.songs.orEmpty().matching(search), key = { it.id }) {
                    SongRow(it, it.id in chosen) { chosen = chosen.toggle(it.id) }
                }
            }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Delete this playlist?") },
        text = { Text("The songs stay on your watch.") },
        confirmButton = {
            TextButton(onClick = {
                confirm = false
                val deleted = WatchRepo.deletePlaylist(context, newId)
                scope.launch { if (deleted.await()) close() }
            }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } }
    )
}

@Composable
private fun SongRow(song: WatchSong, ticked: Boolean, onClick: () -> Unit) = ListItem(
    leadingContent = { Cover(song.title) },
    headlineContent = { Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
    supportingContent = {
        val time = if (song.durationMs > 0) "%d:%02d".format(song.durationMs / 60_000, song.durationMs / 1000 % 60) else ""
        Text(listOf(song.artist, time).filter { it.isNotEmpty() }.joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis)
    },
    trailingContent = { Checkbox(ticked, onCheckedChange = { onClick() }) },
    modifier = Modifier.clickable(onClick = onClick)
)

@Composable
private fun SearchField(text: String, modifier: Modifier, onChange: (String) -> Unit) = OutlinedTextField(
    text, onChange, modifier, placeholder = { Text("Search songs") }, singleLine = true,
    leadingIcon = { Icon(painterResource(R.drawable.ic_search), null) }, shape = MaterialTheme.shapes.extraLarge
)

@Composable
private fun Empty(text: String) = Text(
    text, Modifier.fillMaxWidth().padding(32.dp), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant
)

private fun List<WatchSong>.matching(search: String) = search.trim().let { s ->
    if (s.isEmpty()) this else filter { it.title.contains(s, true) || it.artist.contains(s, true) || it.album.contains(s, true) }
}

private fun List<String>.toggle(id: String) = if (id in this) this - id else this + id
