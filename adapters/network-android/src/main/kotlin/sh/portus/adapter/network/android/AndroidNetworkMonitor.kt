package sh.portus.adapter.network.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import sh.portus.domain.port.outbound.NetworkMonitor
import sh.portus.domain.port.outbound.NetworkStatus

/**
 * Observes the device's default network.
 *
 * "Online" means *any* default network exists (no internet validation required): a LAN-only Wi-Fi
 * or a VPN to a private network is perfectly valid for SFTP. "Metered" follows Android's own
 * classification (mobile data, metered hotspots), used to skip thumbnail downloads.
 */
class AndroidNetworkMonitor(context: Context) : NetworkMonitor {

    private val connectivity = context.applicationContext.getSystemService(ConnectivityManager::class.java)
    private val _status = MutableStateFlow(readCurrentStatus())
    override val status: StateFlow<NetworkStatus> = _status.asStateFlow()

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            _status.value = readStatusOf(network) ?: readCurrentStatus()
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            _status.value = statusFrom(networkCapabilities)
        }

        override fun onLost(network: Network) {
            _status.value = readCurrentStatus().let { current ->
                // The lost network may still be reported as active for a moment.
                if (connectivity?.activeNetwork == network) NetworkStatus(isOnline = false, isMetered = false) else current
            }
        }
    }

    init {
        runCatching { connectivity?.registerDefaultNetworkCallback(callback) }
    }

    private fun readCurrentStatus(): NetworkStatus {
        val cm = connectivity ?: return NetworkStatus(isOnline = true, isMetered = false)
        val network = cm.activeNetwork ?: return NetworkStatus(isOnline = false, isMetered = false)
        return readStatusOf(network) ?: NetworkStatus(isOnline = true, isMetered = cm.isActiveNetworkMetered)
    }

    private fun readStatusOf(network: Network): NetworkStatus? =
        connectivity?.getNetworkCapabilities(network)?.let(::statusFrom)

    private fun statusFrom(caps: NetworkCapabilities): NetworkStatus = NetworkStatus(
        isOnline = true,
        isMetered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
    )
}
