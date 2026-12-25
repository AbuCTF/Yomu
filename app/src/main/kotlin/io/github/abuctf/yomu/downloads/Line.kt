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
 * although the one with the comics does. Only [reach] knows of it.
 */
class Line(context: Context) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    private val first = manager?.runCatching { getNetworkCapabilities(activeNetwork) }?.getOrNull()
    private val state = MutableStateFlow(netOf(first))
    private val _reach = MutableStateFlow(reachOf(first))
    val net: StateFlow<Net> = state.asStateFlow()

    /** What Android itself has found out. It is only for the words. */
    val reach: StateFlow<Reach> = _reach.asStateFlow()

    init {
        // It throws if an app asks for too many of these. One is not too many.
        manager?.runCatching {
            registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                    state.value = netOf(capabilities)
                    _reach.value = reachOf(capabilities)
                }

                override fun onLost(network: Network) {
                    state.value = netOf(null)
                    _reach.value = Reach.NONE
                }
            })
        }
    }
}

internal fun netOf(now: NetworkCapabilities?): Net = Net(
    online = now != null && now.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && !now.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),
    metered = now?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == false,
    wifi = now != null && (now.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || now.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)),
    tunnel = now?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true,
)

/** How far this phone gets on the network that it has. */
enum class Reach {
    /** There is no network, or nobody knows yet what it is good for. */
    NONE,

    /** It wants somebody to sign in first, as in a hotel. */
    SIGN_IN,

    /** There is Wi-Fi, but nothing comes through it. */
    SILENT,

    /** Something on the internet has answered. */
    PROVEN,
}

internal fun reachOf(now: NetworkCapabilities?): Reach = when {
    now == null || !now.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> Reach.NONE
    now.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) -> Reach.SIGN_IN
    now.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) -> Reach.PROVEN
    now.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> Reach.SILENT
    else -> Reach.NONE
}
