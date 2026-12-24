package io.github.saifullah.nurani.kdor

import io.github.saifullah.nurani.kdor.core.NetworkMonitor
import io.github.saifullah.nurani.kdor.core.NetworkStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import platform.Network.nw_path_get_status
import platform.Network.nw_path_is_constrained
import platform.Network.nw_path_is_expensive
import platform.Network.nw_path_monitor_cancel
import platform.Network.nw_path_monitor_create
import platform.Network.nw_path_monitor_set_queue
import platform.Network.nw_path_monitor_set_update_handler
import platform.Network.nw_path_monitor_start
import platform.Network.nw_path_status_satisfied
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.NSEC_PER_MSEC
import platform.darwin.dispatch_queue_create
import platform.darwin.dispatch_semaphore_create
import platform.darwin.dispatch_semaphore_signal
import platform.darwin.dispatch_semaphore_wait
import platform.darwin.dispatch_time

public actual open class SystemNetworkMonitor actual constructor() : NetworkMonitor {

    private val current = MutableStateFlow(NetworkStatus.Unmetered)
    private val monitor = nw_path_monitor_create()

    actual override val status: StateFlow<NetworkStatus> = current.asStateFlow()

    init {
        val isKnown = dispatch_semaphore_create(0)
        nw_path_monitor_set_update_handler(monitor) { path ->
            current.value = when {
                nw_path_get_status(path) != nw_path_status_satisfied -> NetworkStatus.Offline
                // Mobile data and hotspots are expensive. The user has asked to save data where it is constrained.
                nw_path_is_expensive(path) || nw_path_is_constrained(path) -> NetworkStatus.Metered
                else -> NetworkStatus.Unmetered
            }
            dispatch_semaphore_signal(isKnown)
        }
        nw_path_monitor_set_queue(monitor, dispatch_queue_create("kdor.network", null))
        nw_path_monitor_start(monitor)
        // The first answer takes a few milliseconds. Without it, a download for Wi-Fi could start with mobile data.
        dispatch_semaphore_wait(isKnown, dispatch_time(DISPATCH_TIME_NOW, (MAX_WAIT_MILLIS * NSEC_PER_MSEC.toLong())))
    }

    actual override fun close() {
        nw_path_monitor_cancel(monitor)
    }

    private companion object {
        const val MAX_WAIT_MILLIS = 200L
    }
}
