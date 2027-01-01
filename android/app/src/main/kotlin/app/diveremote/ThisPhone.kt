package app.diveremote

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build

/** The phone the app runs on. */
class ThisPhone(private val context: Context, private val storage: Storage) : Phone {
    private val networks = context.getSystemService(ConnectivityManager::class.java)

    override var lastRoute by storage::route

    override val blocksLocalNetwork: Boolean
        get() = !mayUseLocalNetwork(context) && networks.getNetworkCapabilities(networks.activeNetwork)?.isLocal == true

    override fun watchNetwork(moved: () -> Unit): AutoCloseable {
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var started = false
            private var last: Pair<Network, Boolean>? = null

            // Behind a VPN the network stays the same while the phone goes from Wi-Fi to mobile data.
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = now(network to capabilities.isLocal)

            override fun onLost(network: Network) = now(null)

            private fun now(new: Pair<Network, Boolean>?) {
                if (started && new != last) moved()
                started = true
                last = new
            }
        }
        networks.registerDefaultNetworkCallback(callback)
        return AutoCloseable { networks.unregisterNetworkCallback(callback) }
    }

    private val NetworkCapabilities.isLocal: Boolean
        get() = hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)

    companion object {
        /** Android 17 is the first to ask the user about the local network. */
        fun mayUseLocalNetwork(context: Context): Boolean =
            Build.VERSION.SDK_INT < 37 || context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED
    }
}
