package app.localllm.models

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/** Live view of the real network, so a waiting download can say why it waits. */
class NetworkWatcher(context: Context) {
    private val cm = context.getSystemService(ConnectivityManager::class.java)

    private fun kindOf(c: NetworkCapabilities?) = if (c == null) NetKind.NONE else netKindOf(
        hasInternet = c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
        validated = c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
        notMetered = c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
    )

    fun current(): NetKind = kindOf(cm.activeNetwork?.let { cm.getNetworkCapabilities(it) })

    val flow: Flow<NetKind> = callbackFlow {
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { trySend(kindOf(caps)) }
            // The default network may already have switched to another one: ask again instead of assuming none.
            override fun onLost(network: Network) { trySend(current()) }
        }
        cm.registerDefaultNetworkCallback(cb)
        trySend(current())
        awaitClose { cm.unregisterNetworkCallback(cb) }
    }.distinctUntilChanged()
}
