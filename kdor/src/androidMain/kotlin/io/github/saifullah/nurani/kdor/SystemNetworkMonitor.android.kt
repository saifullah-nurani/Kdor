package io.github.saifullah.nurani.kdor

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.util.Log
import io.github.saifullah.nurani.kdor.core.NetworkMonitor
import io.github.saifullah.nurani.kdor.core.NetworkStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

public actual open class SystemNetworkMonitor actual constructor() : NetworkMonitor {

    private val manager = KdorInitializer.context.getSystemService(ConnectivityManager::class.java)
    private val current = MutableStateFlow(NetworkStatus.Metered)

    actual override val status: StateFlow<NetworkStatus> = current.asStateFlow()

    private val callback = object : ConnectivityManager.NetworkCallback() {
        private var capabilities: NetworkCapabilities? = null
        private var isBlocked = false

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            capabilities = networkCapabilities
            update()
        }

        /** Android can keep an app away from the network, for example to save the battery. */
        override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
            isBlocked = blocked
            update()
        }

        override fun onLost(network: Network) {
            capabilities = null
            update()
        }

        private fun update() {
            current.value = if (isBlocked) NetworkStatus.Offline else capabilities.toStatus()
        }
    }

    private val isRegistered = try {
        current.value = manager.getNetworkCapabilities(manager.activeNetwork).toStatus()
        manager.registerDefaultNetworkCallback(callback)
        true
    } catch (e: RuntimeException) {
        // A few devices have a bug here. Then Kdor does not wait for a network, it just tries.
        Log.w("Kdor", "Android does not say anything about the network", e)
        if (current.value == NetworkStatus.Offline) current.value = NetworkStatus.Metered
        false
    }

    actual override fun close() {
        if (isRegistered) manager.unregisterNetworkCallback(callback)
    }

    private fun NetworkCapabilities?.toStatus(): NetworkStatus = when {
        this == null || !hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> NetworkStatus.Offline
        hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) -> NetworkStatus.Unmetered
        Build.VERSION.SDK_INT >= 30 && hasCapability(NetworkCapabilities.NET_CAPABILITY_TEMPORARILY_NOT_METERED) ->
            NetworkStatus.Unmetered

        else -> NetworkStatus.Metered
    }
}
