package com.wristplayer.phone

import android.content.Context
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.Wearable
import com.wristplayer.protocol.WATCH_CAPABILITY
import kotlinx.coroutines.tasks.await

sealed interface WatchStatus {
    data class Ready(val node: Node) : WatchStatus
    data object AppMissing : WatchStatus
    data object NotConnected : WatchStatus
}

suspend fun findWatch(context: Context): WatchStatus {
    val withApp = Wearable.getCapabilityClient(context)
        .getCapability(WATCH_CAPABILITY, CapabilityClient.FILTER_REACHABLE).await().nodes
    (withApp.firstOrNull { it.isNearby } ?: withApp.firstOrNull())?.let { return WatchStatus.Ready(it) }
    val connected = Wearable.getNodeClient(context).connectedNodes.await()
    return if (connected.isEmpty()) WatchStatus.NotConnected else WatchStatus.AppMissing
}
