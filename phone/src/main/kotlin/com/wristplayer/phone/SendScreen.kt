package com.wristplayer.phone

import android.Manifest
import android.os.Build
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** The watch's name, connection and storage. */
@Composable
fun WatchBanner(watch: WatchState) {
    val context = LocalContext.current
    // In landscape there is little height to spare, so everything goes on one line.
    val short = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } < 480.dp
    val title = when (val s = watch.status) {
        null -> "Looking for your watch…"
        is WatchStatus.Ready -> s.node.displayName
        WatchStatus.AppMissing -> "Install the watch app"
        WatchStatus.NotConnected -> "Watch not connected"
    }
    val library = watch.library.takeIf {
        watch.status != WatchStatus.AppMissing &&
            watch.status != WatchStatus.NotConnected
    }
    val detail = when {
        watch.status == WatchStatus.AppMissing -> "Your watch is connected, but Wrist Player isn't on it yet."

        watch.status == WatchStatus.NotConnected ->
            "Turn on Bluetooth and check that your watch is paired with this phone."

        library != null -> "${songCount(
            library.songs.size
        )} · ${Formatter.formatShortFileSize(context, library.freeBytes)} free"

        watch.status is WatchStatus.Ready -> if (watch.busy) "Reading songs…" else "Connected"

        else -> null
    }
    val heading: @Composable (Modifier) -> Unit = { modifier ->
        Row(modifier, verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.ic_watch), null, tint = Color.White)
            Spacer(Modifier.width(10.dp))
            Text(
                title,
                color = Color.White,
                fontWeight = FontWeight.Bold,
                style = if (short) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
    if (short) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth()
                .background(Sunset.banner, RoundedCornerShape(20.dp)).padding(horizontal = 20.dp, vertical = 8.dp),
            Arrangement.spacedBy(16.dp),
            Alignment.CenterVertically
        ) {
            heading(Modifier.widthIn(max = 280.dp))
            if (detail != null) {
                Text(
                    detail,
                    Modifier.weight(1f),
                    color = Color.White,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    } else {
        Column(
            Modifier.padding(16.dp).fillMaxWidth().background(Sunset.banner, RoundedCornerShape(28.dp)).padding(20.dp),
            Arrangement.spacedBy(6.dp)
        ) {
            heading(Modifier)
            if (detail != null) Text(detail, color = Color.White)
            if (library != null) {
                LinearProgressIndicator(
                    progress = {
                        if (library.totalBytes >
                            0
                        ) {
                            1f - library.freeBytes.toFloat() / library.totalBytes
                        } else {
                            0f
                        }
                    },
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    color = Color.White,
                    trackColor = Color.White.copy(alpha = 0.3f)
                )
            }
        }
    }
}

@Composable
fun SendScreen(watch: WatchState) {
    val context = LocalContext.current
    val transfers by SendService.transfers.collectAsState()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        SendService.send(context, it)
    }
    // Only used to show progress in the notification shade; sending works without it.
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        picker.launch(arrayOf("audio/*", "application/ogg"))
    }
    val active = transfers.count { it.stage == Stage.WAITING || it.stage == Stage.SENDING }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            Column(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        if (Build.VERSION.SDK_INT >= 33) {
                            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            picker.launch(arrayOf("audio/*", "application/ogg"))
                        }
                    },
                    enabled = watch.status is WatchStatus.Ready,
                    modifier = Modifier.fillMaxWidth().height(56.dp)
                ) {
                    Icon(painterResource(R.drawable.ic_plus), null)
                    Spacer(Modifier.width(8.dp))
                    Text("Add songs", style = MaterialTheme.typography.titleMedium)
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (active > 0) {
                        Text("${songCount(active)} to go", Modifier.weight(1f), fontWeight = FontWeight.Medium)
                        OutlinedButton(onClick = { SendService.stop(context) }) { Text("Stop") }
                    }
                }
                if (transfers.size > active) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (transfers.any { it.stage == Stage.FAILED }) {
                            TextButton(onClick = { SendService.retryAll(context) }) { Text("Retry all failed") }
                        }
                        TextButton(onClick = SendService::clearFinished) {
                            Text(
                                when {
                                    transfers.any { it.stage == Stage.DONE } -> "Clear finished"
                                    active == 0 -> "Clear list"
                                    else -> "Clear failed"
                                }
                            )
                        }
                    }
                }
                if (transfers.isEmpty()) {
                    Text(
                        "Pick music files on this phone and they'll be copied to your watch. " +
                            "You can also share songs to Wrist Player from your file manager.\n\n" +
                            "Bluetooth is slow, so keep the watch close. You can leave the app while songs are sending.",
                        Modifier.padding(top = 8.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        items(transfers, key = { it.id }) { TransferRow(it) }
    }
}

@Composable
private fun TransferRow(t: Transfer) {
    val context = LocalContext.current
    ListItem(
        leadingContent = { Cover(t.name) },
        headlineContent = { Text(t.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            when (t.stage) {
                Stage.WAITING -> Text(t.problem.ifEmpty { "Waiting" })

                Stage.SENDING -> LinearProgressIndicator(
                    progress = {
                        t.progress
                    },
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    color = MaterialTheme.colorScheme.secondary
                )

                Stage.DONE -> Text("On your watch")

                Stage.FAILED -> Text(t.problem, color = MaterialTheme.colorScheme.error)
            }
        },
        trailingContent = when (t.stage) {
            Stage.FAILED -> ({ TextButton(onClick = { SendService.retry(context, t) }) { Text("Retry") } })

            Stage.DONE -> (
                {
                    Icon(painterResource(R.drawable.ic_check), "Done", tint = MaterialTheme.colorScheme.tertiary)
                }
                )

            Stage.SENDING -> ({ Text("${(t.progress * 100).toInt()}%") })

            Stage.WAITING -> null
        }
    )
}

fun songCount(n: Int) = if (n == 1) "1 song" else "$n songs"
