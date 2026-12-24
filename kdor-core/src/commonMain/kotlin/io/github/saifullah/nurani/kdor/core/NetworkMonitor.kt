package io.github.saifullah.nurani.kdor.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Knows what network the device has. Downloads wait while there is none that fits. */
public interface NetworkMonitor {
    public val status: StateFlow<NetworkStatus>

    public fun close() {}

    public companion object {
        /** Always says that there is a good network. The downloads find out by themselves when that is not true. */
        public val AlwaysOnline: NetworkMonitor = object : NetworkMonitor {
            override val status = MutableStateFlow(NetworkStatus.Unmetered)
        }
    }
}

public enum class NetworkStatus {
    Offline,

    /** A network with a data limit, usually the mobile one. */
    Metered,
    Unmetered;

    public fun satisfies(requirement: NetworkRequirement): Boolean = when (requirement) {
        NetworkRequirement.Any -> this != Offline
        NetworkRequirement.Unmetered -> this == Unmetered
    }
}
