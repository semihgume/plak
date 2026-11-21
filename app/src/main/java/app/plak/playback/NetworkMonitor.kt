package app.plak.playback

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import app.plak.diagnostics.AppLog

/**
 * Watches the default network and tells listeners (on the main thread) each time a default
 * network with working internet appears: after an outage, or when the default switches (for
 * example from mobile data to Wi-Fi). Listeners only react if they were waiting for it.
 */
class NetworkMonitor(context: Context) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val listeners = mutableListOf<() -> Unit>()
    private var registered = false

    /** The validated default network listeners were last told about. Main thread only. */
    private var announced: Network? = null

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            val usable = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            if (!usable) {
                if (announced == network) announced = null
                return
            }
            if (announced == network) return
            announced = network
            AppLog.i(TAG, "default network available (${transport(capabilities)})")
            listeners.toList().forEach { it() }
        }

        override fun onLost(network: Network) {
            if (announced == network) {
                announced = null
                AppLog.i(TAG, "default network lost")
            }
        }
    }

    fun addListener(listener: () -> Unit) {
        listeners += listener
    }

    fun start() {
        if (registered || connectivity == null) return
        try {
            connectivity.registerDefaultNetworkCallback(callback, Handler(Looper.getMainLooper()))
            registered = true
        } catch (e: RuntimeException) {
            // Thrown when the app holds too many callbacks; playback still works without them.
            AppLog.e(TAG, "cannot watch the network", e)
        }
    }

    fun stop() {
        listeners.clear()
        if (!registered) return
        registered = false
        try {
            connectivity?.unregisterNetworkCallback(callback)
        } catch (_: IllegalArgumentException) {
            // Not registered after all.
        }
    }

    private companion object {
        const val TAG = "network"

        fun transport(capabilities: NetworkCapabilities) = when {
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) -> "bluetooth"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
            else -> "other"
        }
    }
}
