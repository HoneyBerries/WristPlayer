package com.wristplayer.wear

import android.content.ComponentName
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var controller by mutableStateOf<MediaController?>(null)
    private var connecting: ListenableFuture<MediaController>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch { Library.refresh(applicationContext) }
        connect()
        setContent { WristPlayerApp(controller) }
    }

    // Held until onDestroy, not onStop: this connection keeps the player alive while the
    // Bluetooth screen is on top, so the chosen song can start once earbuds connect.
    private fun connect() {
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        connecting = future
        future.addListener({ if (!future.isCancelled) controller = future.get() }, mainExecutor)
    }

    override fun onDestroy() {
        controller = null
        connecting?.let(MediaController::releaseFuture)
        super.onDestroy()
    }
}
