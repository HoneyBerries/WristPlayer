package com.wristplayer.wear

import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.wear.compose.material3.Text
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var controller by mutableStateOf<MediaController?>(null)
    private var connecting: ListenableFuture<MediaController>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Both apps share an application ID, so this one can be installed on a phone by mistake.
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_WATCH)) {
            setContent { WrongDevice() }
            return
        }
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

@Composable
private fun WrongDevice() = SunsetTheme {
    Box(Modifier.fillMaxSize().background(Color.Black).padding(32.dp), contentAlignment = Alignment.Center) {
        Text(
            "This is the watch version of Wrist Player. Install wrist-player-PHONE.apk on your phone instead.",
            textAlign = TextAlign.Center
        )
    }
}
