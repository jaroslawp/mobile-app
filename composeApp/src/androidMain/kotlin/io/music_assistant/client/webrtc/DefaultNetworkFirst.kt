package io.music_assistant.client.webrtc

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.webrtc.NetworkChangeDetector
import org.webrtc.NetworkChangeDetector.ConnectionType
import org.webrtc.NetworkChangeDetector.NetworkInformation
import org.webrtc.NetworkChangeDetectorFactory
import org.webrtc.NetworkMonitorAutoDetect

/**
 * Makes WebRTC prefer the network that Android uses. WebRTC knows only the kind of a network and
 * takes any Wi-Fi before mobile data. Android leaves a Wi-Fi that has become too weak while it is
 * still there, so WebRTC would stay on it.
 *
 * WebRTC has no setting for this. It ranks a network by its type, so a Wi-Fi that Android has left
 * is reported as the most expensive type. It stays usable when nothing else reaches the server.
 */
class DefaultNetworkFirst(private val defaultNetwork: StateFlow<Long?>) : NetworkChangeDetectorFactory {
    override fun create(observer: NetworkChangeDetector.Observer, context: Context): NetworkChangeDetector {
        val ranking = RankingObserver(observer, defaultNetwork)
        val detector = NetworkMonitorAutoDetect(ranking, context)
        val scope = CoroutineScope(Job() + Dispatchers.Default)
        scope.launch { defaultNetwork.collect { ranking.reportAgain() } }
        return object : NetworkChangeDetector by detector {
            override fun getActiveNetworkList(): List<NetworkInformation>? =
                detector.activeNetworkList?.let { it.map { network -> network.ranked(it, defaultNetwork.value) } }

            override fun destroy() {
                scope.cancel()
                detector.destroy()
            }
        }
    }
}

private class RankingObserver(
    private val target: NetworkChangeDetector.Observer,
    private val defaultNetwork: StateFlow<Long?>,
) : NetworkChangeDetector.Observer() {
    private val known = LinkedHashMap<Long, NetworkInformation>()

    override fun onConnectionTypeChanged(type: ConnectionType) = target.onConnectionTypeChanged(type)

    // Any network can change the rank of the others, so all of them are reported again.
    @Synchronized
    override fun onNetworkConnect(network: NetworkInformation) {
        known[network.handle] = network
        reportAgain()
    }

    @Synchronized
    override fun onNetworkDisconnect(handle: Long) {
        known.remove(handle)
        target.onNetworkDisconnect(handle)
    }

    override fun onNetworkPreference(types: List<ConnectionType>, preference: Int) =
        target.onNetworkPreference(types, preference)

    override fun getFieldTrialsString(): String = target.fieldTrialsString

    @Synchronized
    fun reportAgain() {
        val networks = known.values.toList()
        networks.forEach { target.onNetworkConnect(it.ranked(networks, defaultNetwork.value)) }
    }
}

/** This network as WebRTC shall see it, next to [all] others, while Android uses [default]. */
internal fun NetworkInformation.ranked(all: List<NetworkInformation>, default: Long?): NetworkInformation {
    val used = all.firstOrNull { it.handle == default } ?: return this
    val left = handle != default && used.type in CELLULAR && type !in CELLULAR && type != ConnectionType.CONNECTION_VPN
    return if (left) {
        NetworkInformation(name, ConnectionType.CONNECTION_2G, underlyingTypeForVpn, handle, ipAddresses)
    } else {
        this
    }
}

private val CELLULAR = setOf(
    ConnectionType.CONNECTION_5G,
    ConnectionType.CONNECTION_4G,
    ConnectionType.CONNECTION_3G,
    ConnectionType.CONNECTION_2G,
    ConnectionType.CONNECTION_UNKNOWN_CELLULAR,
)
