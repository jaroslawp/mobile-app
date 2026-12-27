@file:Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")

package io.music_assistant.client.utils

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import io.music_assistant.client.player.PlatformContext
import io.music_assistant.sendspin.android.connectivityOnline
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

actual class NetworkMonitor actual constructor(platformContext: PlatformContext) {
    /** A Koin single: the callbacks stay registered for the life of the process. */
    actual val isAvailable: StateFlow<Boolean> =
        connectivityOnline(platformContext.applicationContext, CoroutineScope(Dispatchers.Unconfined))

    actual val defaultNetwork: StateFlow<Long?> = watchDefaultNetwork(platformContext.applicationContext)
}

private fun watchDefaultNetwork(context: Context): StateFlow<Long?> {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    val handle = MutableStateFlow(manager.activeNetwork?.networkHandle)
    manager.registerDefaultNetworkCallback(
        object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                handle.value = network.networkHandle
            }

            // The loss of the old network can be told after the new one is there.
            override fun onLost(network: Network) {
                handle.compareAndSet(network.networkHandle, null)
            }
        },
    )
    return handle
}
