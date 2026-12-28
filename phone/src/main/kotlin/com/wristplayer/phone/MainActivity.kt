package com.wristplayer.phone

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) sendShared(intent)
        setContent {
            val dark = isSystemInDarkTheme()
            val colors = when {
                Build.VERSION.SDK_INT >= 31 && dark -> dynamicDarkColorScheme(this)
                Build.VERSION.SDK_INT >= 31 -> dynamicLightColorScheme(this)
                dark -> darkColorScheme()
                else -> lightColorScheme()
            }
            MaterialTheme(colors) { HomeScreen() }
        }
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
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeScreen() {
    val context = LocalContext.current
    val transfers by SendService.transfers.collectAsState()
    var watch by remember { mutableStateOf<WatchStatus?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                watch = try { findWatch(context) } catch (e: CancellationException) { throw e } catch (_: Exception) { WatchStatus.NotConnected }
                delay(5000)
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        SendService.send(context, it)
    }
    // Only used to show progress in the notification shade; sending works without it.
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    Scaffold(topBar = { TopAppBar(title = { Text("Wrist Player") }) }) { inner ->
        LazyColumn(
            Modifier.fillMaxSize(), contentPadding = inner,
        ) {
            item {
                Column(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(12.dp)) {
                    Text(
                        when (val w = watch) {
                            null -> "Looking for your watch…"
                            is WatchStatus.Ready -> "Connected to ${w.node.displayName}"
                            WatchStatus.AppMissing -> "Your watch is connected, but Wrist Player isn't installed on it."
                            WatchStatus.NotConnected -> "Watch not connected. Check Bluetooth and the Pixel Watch app."
                        },
                        style = MaterialTheme.typography.bodyLarge
                    )
                    Button(
                        onClick = { picker.launch(arrayOf("audio/*", "application/ogg")) },
                        enabled = watch is WatchStatus.Ready, modifier = Modifier.fillMaxWidth()
                    ) { Text("Add songs") }
                    val busy = transfers.any { it.stage == Stage.WAITING || it.stage == Stage.SENDING }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (busy) OutlinedButton(onClick = { SendService.stop(context) }) { Text("Stop") }
                        if (transfers.any { it.stage == Stage.DONE || it.stage == Stage.FAILED })
                            TextButton(onClick = SendService::clearFinished) { Text("Clear finished") }
                    }
                }
            }
            items(transfers, key = { it.id }) { TransferRow(it) }
        }
    }
}

@Composable
private fun TransferRow(t: Transfer) {
    val context = LocalContext.current
    ListItem(
        headlineContent = { Text(t.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            when (t.stage) {
                Stage.WAITING -> Text("Waiting")
                Stage.SENDING -> LinearProgressIndicator(progress = { t.progress }, Modifier.fillMaxWidth().padding(top = 8.dp))
                Stage.DONE -> Text("On your watch")
                Stage.FAILED -> Text(t.problem, color = MaterialTheme.colorScheme.error)
            }
        },
        trailingContent = if (t.stage == Stage.FAILED) ({
            TextButton(onClick = { SendService.send(context, listOf(t.uri)) }) { Text("Retry") }
        }) else null
    )
}
