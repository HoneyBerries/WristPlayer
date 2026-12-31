package com.wristplayer.wear

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.*
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController

/** The ways to browse; [open] narrows a kind down to one artist, album or playlist. */
private enum class Kind(val title: String, val icon: Int) {
    SONGS("Songs", R.drawable.ic_note),
    FAVOURITES("Favourites", R.drawable.ic_heart),
    PLAYLISTS("Playlists", R.drawable.ic_playlist),
    ARTISTS("Artists", R.drawable.ic_person),
    ALBUMS("Albums", R.drawable.ic_album)
}

@Composable
fun WristPlayerApp(player: Player?) = SunsetTheme {
    AppScaffold {
        val nav = rememberSwipeDismissableNavController()
        // The nav host holds on to the content it was first given, when the player had not
        // connected yet, so the screens must read the current one through a State.
        val current by rememberUpdatedState(player)
        val openPlayer = { nav.navigate("player") { launchSingleTop = true } }
        SwipeDismissableNavHost(nav, startDestination = "home") {
            composable("home") {
                HomeScreen(current, openPlayer) {
                    nav.navigate(
                        if (it == Kind.SONGS ||
                            it == Kind.FAVOURITES
                        ) {
                            "songs/$it/="
                        } else {
                            "groups/$it"
                        }
                    )
                }
            }
            composable("groups/{kind}") { entry ->
                val kind = Kind.valueOf(entry.arguments!!.getString("kind")!!)
                // The "=" keeps the last part of the path from being empty (unknown artist, no album).
                GroupsScreen(kind) { nav.navigate("songs/$kind/=${Uri.encode(it)}") }
            }
            composable("songs/{kind}/{group}") { entry ->
                val args = entry.arguments!!
                SongsScreen(
                    current,
                    Kind.valueOf(args.getString("kind")!!),
                    args.getString("group")!!.removePrefix("="),
                    openPlayer
                )
            }
            composable("player") { PlayerScreen(current) { nav.navigate("options") } }
            composable("options") { OptionsScreen(current) }
        }
    }
}

@Composable
private fun HomeScreen(player: Player?, openPlayer: () -> Unit, open: (Kind) -> Unit) {
    val songs by Library.songs.collectAsState()
    val incoming by SongReceiverService.incoming.collectAsState()
    val now = rememberPlayback(player)
    val all = songs
    ListScreen {
        item { ListHeader { Text("Wrist Player", color = Sunset.Amber) } }
        incoming?.let {
            item {
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    Text(
                        "Receiving ${it.name}",
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(4.dp))
                    LinearProgressIndicator(progress = { it.progress }, modifier = Modifier.fillMaxWidth())
                }
            }
        }
        if (all == null) {
            item { CircularProgressIndicator() }
        } else if (all.isEmpty()) {
            item { Hint("No songs yet. Open Wrist Player on your phone to send some.") }
        } else {
            if (now.title.isNotEmpty()) {
                item {
                    val song = all.find { it.id == now.id }
                    FilledTonalButton(
                        onClick = openPlayer,
                        modifier = Modifier.fillMaxWidth(),
                        icon = { Cover(now.title, song?.art, 32.dp) },
                        secondaryLabel = { Text(if (now.playing) "Playing now" else "Continue", color = Sunset.Amber) }
                    ) { Text(now.title, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
            item {
                Button(
                    onClick = {
                        player?.run {
                            playSongs(all)
                            openPlayer()
                        }
                    },
                    modifier = Modifier.fillMaxWidth().background(Sunset.glow, ButtonDefaults.shape),
                    colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent),
                    icon = { Icon(painterResource(R.drawable.ic_shuffle), null) }
                ) { Text("Shuffle all") }
            }
            items(Kind.entries) { kind ->
                FilledTonalButton(
                    onClick = { open(kind) },
                    modifier = Modifier.fillMaxWidth(),
                    icon = {
                        Icon(
                            painterResource(kind.icon),
                            null,
                            tint = listOf(Sunset.Amber, Sunset.Pink, Sunset.Violet, Sunset.Coral)[
                                kind.ordinal %
                                    4
                            ]
                        )
                    }
                ) { Text(kind.title) }
            }
        }
    }
}

private data class Group(val id: String, val name: String, val detail: String)

/** The order songs have on the record; files without a disc number count as disc 1. */
private val albumOrder = compareBy<Song>({ maxOf(it.disc, 1) }, { it.track })
    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }

/** Artists, albums or playlists. */
@Composable
private fun GroupsScreen(kind: Kind, open: (String) -> Unit) {
    val songs by Library.songs.collectAsState()
    val saved by Saved.data(LocalContext.current).collectAsState()
    val groups = remember(songs, saved) {
        val all = songs.orEmpty()
        when (kind) {
            Kind.PLAYLISTS -> saved.playlists.map { Group(it.id, it.name, songCount(it.songs.size)) }

            Kind.ALBUMS -> all.groupBy { it.albumKey }.map { (key, list) ->
                val by = list[0].albumArtist.ifEmpty { list[0].artist }
                val count = songCount(list.size)
                if (key.isEmpty()) {
                    Group(key, "No album", count)
                } else {
                    // The count goes first: it must not be cut off.
                    Group(key, list[0].album, if (by.isEmpty()) count else "$count · $by")
                }
            }

            else -> all.groupBy { it.artist }.map { (name, list) ->
                Group(name, name.ifEmpty { "Unknown artist" }, songCount(list.size))
            }
        }.sortedWith(compareBy<Group, String>(String.CASE_INSENSITIVE_ORDER) { it.name }.thenBy { it.detail })
    }
    ListScreen {
        item { ListHeader { Text(kind.title, color = Sunset.Amber) } }
        if (groups.isEmpty()) {
            item {
                Hint(
                    if (kind ==
                        Kind.PLAYLISTS
                    ) {
                        "Make playlists in the phone app and they'll show up here."
                    } else {
                        "No songs yet"
                    }
                )
            }
        }
        items(groups, key = { it.id }) { (id, name, detail) ->
            FilledTonalButton(
                onClick = { open(id) },
                modifier = Modifier.fillMaxWidth(),
                icon = { Cover(name, null, 32.dp) },
                secondaryLabel = { Text(detail, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            ) { Text(name, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
    }
}

@Composable
private fun SongsScreen(player: Player?, kind: Kind, group: String, openPlayer: () -> Unit) {
    val context = LocalContext.current
    val library by Library.songs.collectAsState()
    val saved by Saved.data(context).collectAsState()
    val now = rememberPlayback(player)
    var toDelete by remember { mutableStateOf<Song?>(null) }

    val playlist = saved.playlists.find { it.id == group }
    val songs = remember(library, saved) {
        val all = library.orEmpty()
        when (kind) {
            Kind.SONGS -> all

            Kind.FAVOURITES -> all.filter { it.id in saved.favourites }

            Kind.ARTISTS -> all.filter { it.artist == group }

            Kind.ALBUMS -> all.filter { it.albumKey == group }
                .let { if (group.isEmpty()) it else it.sortedWith(albumOrder) }

            Kind.PLAYLISTS -> all.associateBy { it.id }.let { byId -> playlist?.songs.orEmpty().mapNotNull(byId::get) }
        }
    }
    val title = when (kind) {
        Kind.SONGS, Kind.FAVOURITES -> kind.title
        Kind.PLAYLISTS -> playlist?.name.orEmpty()
        Kind.ARTISTS -> group.ifEmpty { "Unknown artist" }
        Kind.ALBUMS -> group.substringAfter('\n').ifEmpty { "No album" }
    }
    fun play(start: Int?) {
        player?.run {
            playSongs(songs, start)
            openPlayer()
        }
    }

    ListScreen {
        item { ListHeader { Text(title, color = Sunset.Amber, maxLines = 1, overflow = TextOverflow.Ellipsis) } }
        if (songs.isEmpty()) {
            item {
                Hint(
                    if (kind ==
                        Kind.FAVOURITES
                    ) {
                        "Tap the heart while a song plays to keep it here."
                    } else {
                        "Nothing here."
                    }
                )
            }
        } else {
            item {
                Button(
                    onClick = { play(null) },
                    modifier = Modifier.fillMaxWidth(),
                    icon = { Icon(painterResource(R.drawable.ic_shuffle), null) }
                ) { Text("Shuffle") }
            }
        }
        items(songs, key = { it.id }) { song ->
            FilledTonalButton(
                onClick = { play(songs.indexOf(song)) },
                onLongClick = { toDelete = song },
                onLongClickLabel = "Delete",
                modifier = Modifier.fillMaxWidth(),
                icon = { Cover(song.title, song.art, 32.dp) },
                secondaryLabel = if (song.artist.isEmpty()) {
                    null
                } else {
                    (
                        {
                            Text(song.artist, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        )
                }
            ) {
                Text(
                    song.title,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    color = if (song.id == now.id) Sunset.Coral else MaterialTheme.colorScheme.onSurface
                )
            }
        }
        if (songs.isNotEmpty()) {
            item {
                Text(
                    "Hold a song to delete it",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    // Keep the last song around so its name does not vanish while the dialog animates away.
    var shown by remember { mutableStateOf<Song?>(null) }
    toDelete?.let { shown = it }
    AlertDialog(
        visible = toDelete != null,
        onDismissRequest = { toDelete = null },
        title = { Text("Delete from watch?") },
        text = { Text(shown?.title.orEmpty(), textAlign = TextAlign.Center) },
        confirmButton = {
            AlertDialogDefaults.ConfirmButton(onClick = {
                toDelete?.let { Library.deleteInBackground(context.applicationContext, setOf(it.id)) }
                toDelete = null
            })
        },
        dismissButton = { AlertDialogDefaults.DismissButton(onClick = { toDelete = null }) }
    )
}

@Composable
fun ListScreen(content: ScalingLazyListScope.() -> Unit) {
    val list = rememberScalingLazyListState()
    ScreenScaffold(scrollState = list) { padding ->
        ScalingLazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = padding, content = content)
    }
}

@Composable
private fun Hint(text: String) =
    Text(text, Modifier.fillMaxWidth().padding(horizontal = 8.dp), textAlign = TextAlign.Center)

private fun songCount(n: Int) = if (n == 1) "1 song" else "$n songs"
