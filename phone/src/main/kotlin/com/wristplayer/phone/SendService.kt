package com.wristplayer.phone

import android.app.*
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.OpenableColumns
import com.google.android.gms.tasks.Task
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.Wearable
import com.wristplayer.protocol.Reply
import com.wristplayer.protocol.SPARE_BYTES
import com.wristplayer.protocol.SongHeader
import com.wristplayer.protocol.isOnWatch
import com.wristplayer.protocol.sendSong
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.tasks.await

enum class Stage { WAITING, SENDING, DONE, FAILED }

data class Transfer(
    val id: Long,
    val uri: Uri,
    val name: String = "Song",
    val stage: Stage = Stage.WAITING,
    val progress: Float = 0f,
    /** Why it failed, or what it's waiting for. */
    val problem: String = "",
    /** False while [name] is still a placeholder. */
    val named: Boolean = false
)

/** Sends queued songs one at a time; a foreground service so it survives leaving the app. */
class SendService : Service() {
    companion object {
        private val _transfers = MutableStateFlow<List<Transfer>>(emptyList())
        val transfers: StateFlow<List<Transfer>> = _transfers
        private var nextId = 0L
        private const val ACTION_STOP = "stop"
        private const val CHANNEL = "transfers"
        private const val TRIES = 3
        private const val PROGRESS_NOTE = 1
        private const val SUMMARY_NOTE = 2
        private const val STALL_MS = 45_000L
        private const val AWAY_MS = 10 * 60_000L
        private const val AWAY = "Waiting for the watch…"
        private const val GONE = "Watch isn't connected"

        fun send(context: Context, uris: List<Uri>) {
            // In batches, because a single intent can only carry so much.
            uris.chunked(100).forEach { batch ->
                // ClipData hands our permission to read the files on to the service.
                val clip = ClipData.newRawUri("songs", batch.first())
                batch.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
                val intent = Intent(context, SendService::class.java)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = clip }
                try {
                    context.startForegroundService(intent)
                } catch (_: SecurityException) {
                    // We may no longer read one of these files. Find out which, and send the rest.
                    if (batch.size > 1) {
                        batch.forEach { send(context, listOf(it)) }
                    } else {
                        _transfers.update {
                            it + Transfer(
                                nextId++,
                                batch.first(),
                                batch.first().lastPathSegment ?: "Song",
                                Stage.FAILED,
                                problem = "Can't open this file any more. Add it again.",
                                named = true
                            )
                        }
                    }
                }
            }
        }

        fun retry(context: Context, transfer: Transfer) {
            _transfers.update { l -> l.filter { it.id != transfer.id } }
            send(context, listOf(transfer.uri))
        }

        fun retryAll(context: Context) {
            val failed = transfers.value.filter { it.stage == Stage.FAILED }
            _transfers.update { l -> l.filter { it.stage != Stage.FAILED } }
            send(context, failed.map { it.uri })
        }

        fun stop(context: Context) {
            context.startService(Intent(context, SendService::class.java).setAction(ACTION_STOP))
        }

        /** Removes the sent songs. Failed ones stay, for Retry, until they are all that's left to clear. */
        fun clearFinished() = _transfers.update { l ->
            val clear = if (l.any { it.stage == Stage.DONE }) Stage.DONE else Stage.FAILED
            l.filter { it.stage != clear }
        }

        private val appScope = MainScope()

        private fun change(id: Long, edit: (Transfer) -> Transfer) =
            _transfers.update { l -> l.map { if (it.id == id) edit(it) else it } }
    }

    private class Problem(message: String, val retry: Boolean) : Exception(message)

    private val scope = MainScope()
    private var worker: Job? = null

    @Volatile private var openChannel: ChannelClient.Channel? = null
    private var lastStartId = 0

    /** The watch was reachable, so if it vanishes it is worth waiting for. */
    private var seenWatch = false
    private var sent = 0
    private var failed = 0
    private lateinit var wakeLock: PowerManager.WakeLock

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        seenWatch = WatchRepo.state.value.status is WatchStatus.Ready
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Sending songs", NotificationManager.IMPORTANCE_LOW)
        )
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "wristplayer:send").apply { setReferenceCounted(false) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(
                PROGRESS_NOTE,
                notification("Getting ready"),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
        } else {
            startForeground(PROGRESS_NOTE, notification("Getting ready"))
        }

        val clip = intent?.clipData
        if (clip != null) {
            val added = (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
                .map { Transfer(nextId++, it) }
            _transfers.update { it + added }
            // Asking for names can be slow (cloud files), so the rows appear first.
            val app = applicationContext
            appScope.launch { added.forEach { name(app, it) } }
        }
        if (worker?.isActive != true) worker = scope.launch { sendAll() }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        // Closing the channel unblocks a write that is in progress.
        openChannel?.let { Wearable.getChannelClient(this).close(it) }
        _transfers.update { l ->
            l.map {
                if (it.stage == Stage.WAITING ||
                    it.stage == Stage.SENDING
                ) {
                    it.copy(stage = Stage.FAILED, problem = "Stopped")
                } else {
                    it
                }
            }
        }
        if (wakeLock.isHeld) wakeLock.release()
        super.onDestroy()
    }

    private suspend fun sendAll() {
        val notifications = getSystemService(NotificationManager::class.java)
        notifications.cancel(SUMMARY_NOTE)
        while (true) {
            val next = transfers.value.firstOrNull { it.stage == Stage.WAITING } ?: break
            wakeLock.acquire(60 * 60 * 1000L)
            val problem = trySending(name(applicationContext, next))
            // After Stop the rows are already marked; don't overwrite them or announce a result.
            currentCoroutineContext().ensureActive()
            change(next.id) {
                if (problem == null) {
                    it.copy(stage = Stage.DONE, progress = 1f, problem = "")
                } else {
                    it.copy(stage = Stage.FAILED, problem = problem)
                }
            }
            if (problem == null) sent++ else failed++
        }
        // Nothing below may suspend: songs added from here on must reach a new run.
        if (sent + failed > 0) notifications.notify(SUMMARY_NOTE, summary())
        sent = 0
        failed = 0
        // Show the last song in the watch's library. Outlives this service.
        val app = applicationContext
        appScope.launch { WatchRepo.checkConnection(app, reload = true) }
        // Does nothing if more songs are already on their way to us.
        stopSelf(lastStartId)
    }

    /** Fills in the real file name, if that hasn't happened yet. */
    private suspend fun name(context: Context, transfer: Transfer): Transfer {
        transfers.value.firstOrNull { it.id == transfer.id && it.named }?.let { return it }
        val name = withContext(Dispatchers.IO) { displayName(context, transfer.uri) }
        change(transfer.id) { it.copy(name = name, named = true) }
        return transfer.copy(name = name, named = true)
    }

    private fun showProgress(text: String) =
        getSystemService(NotificationManager::class.java).notify(PROGRESS_NOTE, notification(text))

    /** Returns null on success, otherwise what went wrong. */
    private suspend fun trySending(transfer: Transfer): String? {
        var tries = 0
        while (true) {
            val problem = try {
                val watch = waitForWatch(transfer.id) ?: return giveUpOnWatch(transfer.id)
                val left = transfers.value.count { it.stage == Stage.WAITING && it.id != transfer.id } + 1
                showProgress("${transfer.name} ($left left)")
                change(transfer.id) { it.copy(stage = Stage.SENDING, progress = 0f, problem = "") }
                withContext(Dispatchers.IO) { sendOne(transfer, watch) }
                return null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Problem) {
                if (!e.retry) return e.message
                e.message!!
            } catch (e: SecurityException) {
                return "No permission to read this file"
            } catch (e: Exception) {
                android.util.Log.w("WristPlayer", "Sending ${transfer.name} failed", e)
                "Lost connection to the watch"
            }
            delay(3000)
            // If the watch has gone, that isn't the song's fault: wait for it without using up a try.
            if (lookForWatch() is WatchStatus.Ready && ++tries == TRIES) return problem
        }
    }

    private suspend fun lookForWatch(): WatchStatus = try {
        withTimeoutOrNull(STALL_MS) { findWatch(this@SendService) } ?: WatchStatus.NotConnected
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        WatchStatus.NotConnected
    }

    /** The watch, waiting a while if it has wandered off; null if it never came back. */
    private suspend fun waitForWatch(id: Long): WatchStatus.Ready? {
        var watch = lookForWatch()
        if (watch == WatchStatus.AppMissing &&
            !seenWatch
        ) {
            throw Problem("Wrist Player isn't on the watch", retry = false)
        }
        if (watch !is WatchStatus.Ready) {
            change(id) { it.copy(stage = Stage.WAITING, progress = 0f, problem = AWAY) }
            showProgress(AWAY)
            withTimeoutOrNull(AWAY_MS) {
                while (watch !is WatchStatus.Ready) {
                    delay(5000)
                    watch = lookForWatch()
                }
            }
        }
        return (watch as? WatchStatus.Ready)?.also { seenWatch = true }
    }

    /** Fails the rest of the queue too, rather than waiting all over again for every song. */
    private fun giveUpOnWatch(current: Long): String {
        transfers.value.filter { it.stage == Stage.WAITING && it.id != current }.forEach { other ->
            change(other.id) { it.copy(stage = Stage.FAILED, problem = GONE) }
            failed++
        }
        return GONE
    }

    private suspend fun sendOne(transfer: Transfer, watch: WatchStatus.Ready) {
        withSizedStream(transfer.uri) { song, size ->
            val header = SongHeader(SongHeader.safeName(transfer.name), size)
            // Only trust the library if the watch has just told us: songs get deleted over there.
            if (WatchRepo.refresh(this, watch)) {
                WatchRepo.state.value.library?.let { library ->
                    if (isOnWatch(header.name, size, library.songs.map { it.id to it.size })) return@withSizedStream
                    if (library.freeBytes < size + SPARE_BYTES) throw Problem("The watch is full", retry = false)
                }
            }
            sendOverChannel(watch.node.id, header, song) { p -> change(transfer.id) { it.copy(progress = p) } }
        }
    }

    private suspend fun sendOverChannel(
        node: String,
        header: SongHeader,
        song: InputStream,
        onProgress: (Float) -> Unit
    ) {
        val client = Wearable.getChannelClient(this)
        try {
            // Not cancellable, so a channel that opens just as Stop is pressed still gets closed.
            val channel = withContext(NonCancellable) {
                client.openChannel(node, header.toPath()).orStall { client.close(it) }.also { openChannel = it }
            }
            currentCoroutineContext().ensureActive()
            coroutineScope {
                val lastSign = AtomicLong(SystemClock.elapsedRealtime())
                // The streams can block for ever; closing the channel is what frees them.
                val watchdog = launch(Dispatchers.Default) {
                    while (SystemClock.elapsedRealtime() - lastSign.get() < STALL_MS) delay(1000)
                    client.close(channel)
                }
                try {
                    var shown = 0f
                    client.getOutputStream(channel).orStall { it.close() }.use { out ->
                        sendSong(song, out) { sent ->
                            lastSign.set(SystemClock.elapsedRealtime())
                            val p = sent / header.size.toFloat()
                            if (p - shown > 0.01f) {
                                shown = p
                                onProgress(p)
                            }
                        }
                    }
                    lastSign.set(SystemClock.elapsedRealtime())
                    // Only call it done once the watch says the whole song is stored.
                    val code = client.getInputStream(channel).orStall { it.close() }.use { it.read() }
                    if (code < 0) throw IOException("The channel closed without a reply")
                    when (Reply.of(code)) {
                        Reply.SAVED -> Unit

                        Reply.NO_SPACE -> throw Problem("The watch is full", retry = false)

                        Reply.INCOMPLETE, Reply.FAILED -> throw Problem(
                            "The watch didn't get the whole song",
                            retry = true
                        )
                    }
                } finally {
                    watchdog.cancel()
                }
            }
        } finally {
            openChannel?.let { client.close(it) }
            openChannel = null
        }
    }

    /** Like await, but gives up; [abandon] tidies away a result that turns up too late. */
    private suspend fun <T : Any> Task<T>.orStall(abandon: (T) -> Unit): T =
        withTimeoutOrNull(STALL_MS) { await() } ?: run {
            addOnSuccessListener { abandon(it) }
            throw IOException("The watch stopped answering")
        }

    private fun unreadable() = Problem("Can't read this file", retry = false)

    /** Keeps a failing source file from looking like a lost connection. */
    private inner class Source(input: InputStream) : FilterInputStream(input) {
        override fun read(b: ByteArray, off: Int, len: Int): Int = try {
            super.read(b, off, len)
        } catch (e: IOException) {
            throw unreadable()
        }
    }

    /** Opens the file with its size; some apps don't report one, so then copy it first to find out. */
    private suspend fun withSizedStream(uri: Uri, block: suspend (InputStream, Long) -> Unit) {
        var copy: File? = null
        try {
            var size: Long
            val input = try {
                size = contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: throw unreadable()
                fun open() = contentResolver.openInputStream(uri) ?: throw unreadable()
                if (size > 0) {
                    open()
                } else {
                    val file = File.createTempFile("song", null, cacheDir).also { copy = it }
                    open().use { from -> file.outputStream().use { from.copyTo(it) } }
                    size = file.length()
                    if (size == 0L) throw Problem("This file is empty", retry = false)
                    file.inputStream()
                }
            } catch (e: IOException) {
                throw unreadable()
            }
            Source(input).use { block(it, size) }
        } finally {
            copy?.delete()
        }
    }

    private fun displayName(context: Context, uri: Uri): String = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull() ?: uri.lastPathSegment ?: "song"

    private fun openApp() =
        PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)

    private fun notification(text: String): Notification = Notification.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_note).setContentTitle("Sending songs to watch").setContentText(text)
        .setContentIntent(openApp()).setOngoing(true).build()

    private fun summary(): Notification = Notification.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_note)
        .setContentTitle(
            when {
                failed == 0 -> "${songCount(sent)} sent"
                sent == 0 -> "${songCount(failed)} failed to send"
                else -> "$sent sent, $failed failed"
            }
        )
        .setContentIntent(openApp()).setAutoCancel(true).build()
}
