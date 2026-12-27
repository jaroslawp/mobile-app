package io.music_assistant.client.api

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ReconnectBackoffTest {
    @Test
    fun reportsTheAttemptBeforeWaitingForTheNetwork() = runTest {
        val network = MutableStateFlow(false)
        val started = mutableListOf<Int>()
        val tried = mutableListOf<Int>()
        val loop = launch {
            runReconnectionLoop(
                networkAvailable = network,
                onAttemptStarting = { started += it },
                tryConnect = {
                    tried += it
                true
                },
            )
        }
        runCurrent()

        assertEquals(listOf(1), started)
        assertTrue(tried.isEmpty())

        network.value = true
        advanceUntilIdle()

        assertEquals(listOf(1), started)
        assertEquals(listOf(1), tried)
        assertTrue(loop.isCompleted)
    }

    @Test
    fun aStuckOfflineReportIsProbedWithoutUsingUpAttempts() = runTest {
        val network = MutableStateFlow(false)
        val tried = mutableListOf<Int>()
        val loop = launch {
            runReconnectionLoop(
                maxAttempts = 1,
                networkAvailable = network,
                onAttemptStarting = {},
                tryConnect = {
                    tried += it
                    false
                },
            )
        }
        advanceTimeBy(OFFLINE_PROBE_INTERVAL_MS * 3 + 1)

        assertEquals(listOf(1, 1, 1), tried)
        assertTrue(loop.isActive)
        loop.cancel()
    }

    @Test
    fun aWatchedLoopNeverGivesUpAndWaitsShortly() = runTest {
        var tries = 0
        val loop = launch {
            runReconnectionLoop(
                persistent = MutableStateFlow(true),
                maxAttempts = 1,
                onAttemptStarting = {},
                tryConnect = { ++tries == 30 },
            )
        }
        advanceTimeBy(PERSISTENT_BACKOFF_CAP_MS * 30)

        assertEquals(30, tries)
        assertTrue(loop.isCompleted)
    }

    @Test
    fun aLongWaitEndsWhenTheCarConnects() = runTest {
        val car = MutableStateFlow(false)
        var tries = 0
        val loop = launch {
            runReconnectionLoop(persistent = car, onAttemptStarting = {}, tryConnect = { ++tries == 11 })
        }
        // Ten attempts take about two minutes, then the loop waits two minutes for the next one.
        advanceTimeBy(260_000)
        val before = tries
        car.value = true
        advanceTimeBy(PERSISTENT_BACKOFF_CAP_MS * 2)

        assertEquals(10, before)
        assertTrue(loop.isCompleted)
    }
}
