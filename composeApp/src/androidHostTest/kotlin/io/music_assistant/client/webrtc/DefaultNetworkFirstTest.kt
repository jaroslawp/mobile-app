package io.music_assistant.client.webrtc

import org.webrtc.NetworkChangeDetector.ConnectionType
import org.webrtc.NetworkChangeDetector.NetworkInformation
import kotlin.test.Test
import kotlin.test.assertEquals

class DefaultNetworkFirstTest {
    private val wifi = network(ConnectionType.CONNECTION_WIFI, handle = 1)
    private val mobile = network(ConnectionType.CONNECTION_5G, handle = 2)
    private val vpn = network(ConnectionType.CONNECTION_VPN, handle = 3)

    @Test
    fun aWifiThatAndroidHasLeftIsTheLastChoice() {
        assertEquals(
            listOf(ConnectionType.CONNECTION_2G, ConnectionType.CONNECTION_5G, ConnectionType.CONNECTION_VPN),
            types(default = mobile.handle),
        )
    }

    @Test
    fun nothingChangesOnWifiOnAVpnOrWhenTheNetworkIsNotKnown() {
        val asTheyAre = listOf(wifi, mobile, vpn).map { it.type }

        listOf(wifi.handle, vpn.handle, 99L, null).forEach { assertEquals(asTheyAre, types(default = it)) }
    }

    private fun types(default: Long?) =
        listOf(wifi, mobile, vpn).let { all -> all.map { it.ranked(all, default).type } }

    private fun network(type: ConnectionType, handle: Long) =
        NetworkInformation("net$handle", type, ConnectionType.CONNECTION_NONE, handle, emptyArray())
}
