package edu.saihs.touchsense.link

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.os.PatternMatcher
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/**
 * Joins the glove's own hotspot for this app only. The request leaves out internet access, so the
 * phone does not use the glove for anything else and keeps its normal (mobile data) connection.
 * Sockets must be made with the returned network's `socketFactory`.
 */
class GloveWifi(context: Context) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)

    /**
     * Emits the network once joined and null when it is gone, then completes. Completes without
     * emitting when the glove was not found or the user cancelled. An [ssid] ending in "-"
     * matches any network that starts with it. Android asks the user every time: it only remembers the answer
     * for a request that also names the hotspot's hardware address (setBssid), which the glove does not tell us.
     */
    fun join(ssid: String, password: String): Flow<Network?> = callbackFlow {
        val specifier = WifiNetworkSpecifier.Builder()
            .apply { if (ssid.endsWith("-")) setSsidPattern(PatternMatcher(ssid, PatternMatcher.PATTERN_PREFIX)) else setSsid(ssid) }
            .apply { if (password.isNotEmpty()) setWpa2Passphrase(password) }
            .build()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { trySend(network) }
            override fun onLost(network: Network) { trySend(null); close() }
            override fun onUnavailable() { close() }
        }
        manager.requestNetwork(request, callback, JOIN_MS)
        awaitClose { manager.unregisterNetworkCallback(callback) }
    }

    private companion object {
        /** Includes the time the user needs to answer Android's dialog. */
        const val JOIN_MS = 60_000
    }
}
