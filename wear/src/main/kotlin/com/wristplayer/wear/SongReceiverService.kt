package com.wristplayer.wear

import android.os.PowerManager
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import com.wristplayer.protocol.Reply
import com.wristplayer.protocol.SongHeader
import com.wristplayer.protocol.receiveSong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import java.io.IOException

data class Incoming(val name: String, val progress: Float)

/** Started by Google Play services when the phone sends a song, even if the app is closed. */
class SongReceiverService : WearableListenerService() {
    companion object {
        /** The song arriving right now, if any. */
        val incoming = MutableStateFlow<Incoming?>(null)
    }

    // Runs on a background thread, so it may block until the song is in.
    override fun onChannelOpened(channel: ChannelClient.Channel) {
        val header = SongHeader.parse(channel.path) ?: return
        val client = Wearable.getChannelClient(this)
        val wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "wristplayer:receive")
        wakeLock.acquire(30 * 60 * 1000L)
        try {
            val dir = Library.dir(this)
            val reply = Tasks.await(client.getInputStream(channel)).use { input ->
                receiveSong(header, input, dir, dir.usableSpace) {
                    incoming.value = Incoming(header.name, it.toFloat() / header.size)
                }
            }
            if (reply == Reply.SAVED) runBlocking { Library.refresh(this@SongReceiverService) }
            Tasks.await(client.getOutputStream(channel)).use { it.write(reply.code) }
        } catch (e: IOException) {
            Log.w("WristPlayer", "Transfer of ${header.name} stopped", e)
        } catch (e: java.util.concurrent.ExecutionException) {
            Log.w("WristPlayer", "Transfer of ${header.name} stopped", e)
        } finally {
            incoming.value = null
            wakeLock.release()
        }
    }
}
