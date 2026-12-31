package com.wristplayer.phone

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    /** How many shared songs the screen hasn't reacted to yet. */
    private var shared by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) sendShared(intent)
        setContent { SunsetTheme { PhoneApp(shared) { shared = 0 } } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        sendShared(intent)
    }

    /** Songs shared from another app, such as Files. */
    @Suppress("DEPRECATION")
    private fun sendShared(intent: Intent) {
        // Reopening from Recents replays the old intent; don't send the songs again.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val uris = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
            else -> emptyList()
        }
        SendService.send(this, uris)
        shared += uris.size
    }
}

private enum class Tab(val title: String, val icon: Int) {
    SEND("Send", R.drawable.ic_send),
    WATCH("On watch", R.drawable.ic_watch),
    PLAYLISTS("Playlists", R.drawable.ic_playlist)
}

@Composable
private fun PhoneApp(shared: Int, sharedSeen: () -> Unit) {
    val context = LocalContext.current
    val watch by WatchRepo.state.collectAsState()
    var tab by rememberSaveable { mutableStateOf(Tab.SEND) }
    // The playlist being edited, "" for a new one, null when not editing.
    var editing by rememberSaveable { mutableStateOf<String?>(null) }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // Songs may have changed on the watch while we were away.
            var reload = true
            while (true) {
                WatchRepo.checkConnection(context.applicationContext, reload)
                reload = false
                delay(5000)
            }
        }
    }
    LaunchedEffect(tab) {
        if (tab != Tab.SEND) WatchRepo.checkConnection(context.applicationContext, reload = true)
    }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var unsaved by remember { mutableStateOf(false) }
    // Keeps each tab's search, ticks and scroll position while another tab or the editor is showing.
    val tabs = rememberSaveableStateHolder()
    LaunchedEffect(shared) {
        if (shared == 0) return@LaunchedEffect
        tab = Tab.SEND
        if (editing != null && unsaved) {
            val message = "Added ${songCount(shared)}"
            scope.launch { snackbar.showSnackbar(message) }
        } else {
            editing = null
        }
        sharedSeen()
    }
    LaunchedEffect(watch.problem) {
        watch.problem?.let {
            snackbar.showSnackbar(it)
            WatchRepo.clearProblem()
        }
    }

    editing?.let { id ->
        PlaylistEditor(watch.library, id.ifEmpty { null }, snackbar, { unsaved = it }) { editing = null }
        return
    }
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach {
                    NavigationBarItem(
                        selected = tab == it,
                        onClick = { tab = it },
                        icon = { Icon(painterResource(it.icon), null) },
                        label = { Text(it.title) }
                    )
                }
            }
        }
    ) { inner ->
        Column(Modifier.padding(inner).fillMaxSize()) {
            WatchBanner(watch)
            tabs.SaveableStateProvider(tab) {
                when (tab) {
                    Tab.SEND -> SendScreen(watch)
                    Tab.WATCH -> SongsScreen(watch)
                    Tab.PLAYLISTS -> PlaylistsScreen(watch) { editing = it }
                }
            }
        }
    }
}
