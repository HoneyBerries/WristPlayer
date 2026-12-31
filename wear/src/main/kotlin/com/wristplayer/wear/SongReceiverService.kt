package com.wristplayer.wear

import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import com.wristplayer.protocol.PART_SUFFIX
import com.wristplayer.protocol.Reply
import com.wristplayer.protocol.SongHeader
import com.wristplayer.protocol.receiveSong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.FilterInputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.timer

data class Incoming(val name: String, val progress: Float)

/** Started by Google Play services when the phone sends a song, even if the app is closed. */
class SongReceiverService : WearableListenerService() {
    companion object {
        /** The song arriving right now, if any. */
        val incoming = MutableStateFlow<Incoming?>(null)
        private const val STALL_MS = 60_000L
    }

    // Runs on a background thread, so it may block until the song is in.
    override fun onChannelOpened(channel: ChannelClient.Channel) {
        val client = Wearable.getChannelClient(this)
        val header = runCatching { SongHeader.parse(channel.path) }.getOrNull()
        if (header == null) {
            client.close(channel)
            return
        }
        val wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "wristplayer:receive")
        wakeLock.acquire(30 * 60 * 1000L)
        var answered = false
        try {
            val dir = Library.dir(this)
            // Songs arrive one at a time, so a part file found now is from a transfer that was cut off.
            dir.listFiles { f -> f.name.endsWith(PART_SUFFIX) }?.forEach { it.delete() }
            val reply = receive(client, channel, header, dir)
            // Answer before scanning: the song is saved, whatever happens next.
            Tasks.await(client.getOutputStream(channel), STALL_MS, TimeUnit.MILLISECONDS).use { it.write(reply.code) }
            answered = true
            if (reply == Reply.SAVED) runBlocking { Library.refresh(this@SongReceiverService) }
        } catch (e: Exception) {
            Log.w("WristPlayer", "Transfer of ${header.name} stopped", e)
        } finally {
            // Without an answer, closing tells the phone it failed. After one, the phone closes,
            // so that the channel isn't torn down before it has read the answer.
            if (!answered) client.close(channel)
            incoming.value = null
            wakeLock.release()
        }
    }

    /** Reads the song, giving up on a connection that has gone quiet: it would block all later songs. */
    private fun receive(client: ChannelClient, channel: ChannelClient.Channel, header: SongHeader, dir: File): Reply {
        val heard = AtomicLong(SystemClock.elapsedRealtime())
        val watchdog = timer(period = 5_000) {
            if (SystemClock.elapsedRealtime() - heard.get() > STALL_MS) {
                client.close(channel) // ends the blocked read
                cancel()
            }
        }
        try {
            val stream = Tasks.await(client.getInputStream(channel), STALL_MS, TimeUnit.MILLISECONDS)
            val input = object : FilterInputStream(stream) {
                override fun read(b: ByteArray, off: Int, len: Int) =
                    super.read(b, off, len).also { heard.set(SystemClock.elapsedRealtime()) }
            }
            return input.use {
                receiveSong(header, it, dir, dir.usableSpace) { sent ->
                    incoming.value = Incoming(header.name, sent.toFloat() / header.size)
                }
            }
        } finally {
            watchdog.cancel()
        }
    }
}
