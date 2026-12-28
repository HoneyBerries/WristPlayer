package com.wristplayer.phone

import android.app.*
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.OpenableColumns
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.Wearable
import com.wristplayer.protocol.Reply
import com.wristplayer.protocol.SongHeader
import com.wristplayer.protocol.sendSong
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.tasks.await
import java.io.File
import java.io.InputStream

enum class Stage { WAITING, SENDING, DONE, FAILED }

data class Transfer(
    val id: Long, val uri: Uri, val name: String,
    val stage: Stage = Stage.WAITING, val progress: Float = 0f, val problem: String = "",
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

        fun send(context: Context, uris: List<Uri>) {
            // In batches, because a single intent can only carry so much.
            uris.chunked(100).forEach { batch ->
                // ClipData hands our permission to read the files on to the service.
                val clip = ClipData.newRawUri("songs", batch.first())
                batch.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
                context.startForegroundService(
                    Intent(context, SendService::class.java)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = clip }
                )
            }
        }

        fun retry(context: Context, transfer: Transfer) {
            _transfers.update { l -> l.filter { it.id != transfer.id } }
            send(context, listOf(transfer.uri))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, SendService::class.java).setAction(ACTION_STOP))
        }

        fun clearFinished() = _transfers.update { l -> l.filter { it.stage == Stage.WAITING || it.stage == Stage.SENDING } }

        private val appScope = MainScope()

        private fun change(id: Long, edit: (Transfer) -> Transfer) =
            _transfers.update { l -> l.map { if (it.id == id) edit(it) else it } }
    }

    private class Problem(message: String, val retry: Boolean) : Exception(message)

    private val scope = MainScope()
    private var worker: Job? = null
    @Volatile private var openChannel: ChannelClient.Channel? = null
    private lateinit var wakeLock: PowerManager.WakeLock

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Sending songs", NotificationManager.IMPORTANCE_LOW)
        )
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "wristplayer:send").apply { setReferenceCounted(false) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (Build.VERSION.SDK_INT >= 29)
            startForeground(1, notification("Getting ready"), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        else startForeground(1, notification("Getting ready"))

        val clip = intent?.clipData
        if (clip != null) {
            val added = (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
                .map { Transfer(nextId++, it, displayName(it)) }
            _transfers.update { it + added }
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
                if (it.stage == Stage.WAITING || it.stage == Stage.SENDING) it.copy(stage = Stage.FAILED, problem = "Stopped") else it
            }
        }
        if (wakeLock.isHeld) wakeLock.release()
        super.onDestroy()
    }

    private suspend fun sendAll() {
        while (true) {
            val next = transfers.value.firstOrNull { it.stage == Stage.WAITING } ?: break
            wakeLock.acquire(60 * 60 * 1000L)
            val left = transfers.value.count { it.stage == Stage.WAITING }
            getSystemService(NotificationManager::class.java)
                .notify(1, notification("${next.name} ($left left)"))
            val problem = trySending(next)
            // Show the new song in the watch's library without holding up the queue.
            if (problem == null) refreshLibrary()
            change(next.id) {
                if (problem == null) it.copy(stage = Stage.DONE, progress = 1f)
                else it.copy(stage = Stage.FAILED, problem = problem)
            }
        }
        stopSelf()
    }

    private var refreshing: Job? = null

    private fun refreshLibrary() {
        refreshing?.cancel()
        // Outlives this service, which stops after the last song.
        refreshing = appScope.launch { delay(1500); WatchRepo.refresh(applicationContext) }
    }

    /** Returns null on success, otherwise what went wrong. */
    private suspend fun trySending(transfer: Transfer): String? {
        var problem = ""
        repeat(TRIES) { attempt ->
            if (attempt > 0) delay(3000)
            change(transfer.id) { it.copy(stage = Stage.SENDING, progress = 0f) }
            try {
                withContext(Dispatchers.IO) { sendOne(transfer) }
                return null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Problem) {
                problem = e.message!!
                if (!e.retry) return problem
            } catch (e: SecurityException) {
                return "No permission to read this file"
            } catch (e: Exception) {
                android.util.Log.w("WristPlayer", "Sending ${transfer.name} failed", e)
                problem = "Lost connection to the watch"
            }
        }
        return problem
    }

    private suspend fun sendOne(transfer: Transfer) {
        val node = when (val watch = findWatch(this)) {
            is WatchStatus.Ready -> watch.node
            WatchStatus.AppMissing -> throw Problem("Wrist Player isn't on the watch", retry = false)
            WatchStatus.NotConnected -> throw Problem("Watch isn't connected", retry = true)
        }
        withSizedStream(transfer.uri) { song, size ->
            val client = Wearable.getChannelClient(this)
            val header = SongHeader(SongHeader.safeName(transfer.name), size)
            val onWatch = WatchRepo.state.value.library?.songs.orEmpty()
            if (onWatch.any { it.id == header.name && it.size == size }) return@withSizedStream
            val channel = client.openChannel(node.id, header.toPath()).await()
            openChannel = channel
            try {
                var shown = 0f
                client.getOutputStream(channel).await().use { out ->
                    sendSong(song, out) { sent ->
                        val p = sent / size.toFloat()
                        if (p - shown > 0.01f) { shown = p; change(transfer.id) { it.copy(progress = p) } }
                    }
                }
                // Only call it done once the watch says the whole song is stored.
                val reply = client.getInputStream(channel).await().use { Reply.of(it.read()) }
                when (reply) {
                    Reply.SAVED -> Unit
                    Reply.NO_SPACE -> throw Problem("The watch is full", retry = false)
                    Reply.INCOMPLETE, Reply.FAILED -> throw Problem("The watch didn't get the whole song", retry = true)
                }
            } finally {
                openChannel = null
                client.close(channel)
            }
        }
    }

    /** Opens the file with its size; some apps don't report one, so then copy it first to find out. */
    private suspend fun withSizedStream(uri: Uri, block: suspend (InputStream, Long) -> Unit) {
        val unreadable = Problem("Can't read this file", retry = false)
        val size = try {
            contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: throw unreadable
        } catch (e: java.io.FileNotFoundException) { throw unreadable }
        fun open() = contentResolver.openInputStream(uri) ?: throw unreadable
        if (size > 0) return open().use { block(it, size) }
        val copy = File.createTempFile("song", null, cacheDir)
        try {
            open().use { input -> copy.outputStream().use { input.copyTo(it) } }
            if (copy.length() == 0L) throw Problem("This file is empty", retry = false)
            copy.inputStream().use { block(it, copy.length()) }
        } finally {
            copy.delete()
        }
    }

    private fun displayName(uri: Uri): String = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull() ?: uri.lastPathSegment ?: "song"

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_note).setContentTitle("Sending songs to watch").setContentText(text)
            .setContentIntent(open).setOngoing(true).build()
    }
}
