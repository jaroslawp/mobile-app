package io.music_assistant.client.api

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class NetworkMoveTest {
    private val network = MutableStateFlow<Long?>(WIFI)
    private val connected = MutableStateFlow(true)
    private var moves = 0

    private fun TestScope.follow() {
        backgroundScope.launch { followDefaultNetwork(network, connected, { WIFI }) { moves++ } }
        runCurrent()
    }

    private fun TestScope.settle() {
        advanceTimeBy(NETWORK_SETTLE_MS + 1)
    }

    @Test
    fun movesWhenTheSystemLeavesTheWifi() = runTest {
        follow()
        network.value = MOBILE
        settle()

        assertEquals(1, moves)
    }

    @Test
    fun staysWhenTheWifiComesBackAtOnce() = runTest {
        follow()
        network.value = MOBILE
        advanceTimeBy(NETWORK_SETTLE_MS / 2)
        network.value = WIFI
        settle()

        assertEquals(0, moves)
    }

    @Test
    fun staysWithoutAnyNetworkAndWhileNotConnected() = runTest {
        follow()
        network.value = null
        settle()
        connected.value = false
        network.value = MOBILE
        settle()

        assertEquals(0, moves)
    }

    @Test
    fun movesOnceConnectedWhenTheNetworkChangedDuringTheAttempt() = runTest {
        connected.value = false
        follow()
        network.value = MOBILE
        settle()
        connected.value = true
        settle()

        assertEquals(1, moves)
    }

    private companion object {
        const val WIFI = 1L
        const val MOBILE = 2L
    }
}
