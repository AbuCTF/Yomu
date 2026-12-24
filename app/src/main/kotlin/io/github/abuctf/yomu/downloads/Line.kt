package io.github.abuctf.yomu.downloads

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import yomu.engine.Net

/**
 * Whether the phone is online, and what that costs.
 *
 * Android also says whether Google's own servers answered. That isn't asked here: on a very slow line they may not,
 * although the one with the comics does.
 */
class Line(context: Context) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    private val state = MutableStateFlow(netOf(manager?.runCatching { getNetworkCapabilities(activeNetwork) }?.getOrNull()))
    val net: StateFlow<Net> = state.asStateFlow()

    init {
        // It throws if an app asks for too many of these. One is not too many.
        manager?.runCatching {
            registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                    state.value = netOf(capabilities)
                }

                override fun onLost(network: Network) {
                    state.value = netOf(null)
                }
            })
        }
    }
}

internal fun netOf(now: NetworkCapabilities?): Net = Net(
    online = now != null && now.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && !now.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),
    metered = now?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == false,
    wifi = now != null && (now.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || now.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)),
)
