package io.music_assistant.client.webrtc

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class LateChannelsTest {
    private fun silentChannel() = DataChannelWrapper.forTesting(
        receiveSource = object : DataChannelReceiveSource {
            override suspend fun receive(): DataChannelInbound = awaitCancellation()
        },
    )

    @Test
    fun theTeardownEndsTheWaitOnEachLateChannel() = runTest {
        val late = LateChannels()
        val channels = List(2) { silentChannel() }
        channels.forEach(late::add)

        late.closeAll()

        channels.forEach {
            assertEquals(DataChannelState.Closed, it.state.value)
            // Ends only because the channel closed: nothing was ever delivered.
            assertEquals(emptyList(), it.inbound.toList())
        }
    }

    @Test
    fun aChannelOfTheNextPeerIsNotClosedByTheLastTeardown() = runTest {
        val late = LateChannels()
        late.add(silentChannel())
        late.closeAll()
        val next = silentChannel()
        late.add(next)

        assertEquals(DataChannelState.Open, next.state.value)
        late.closeAll()
        assertEquals(DataChannelState.Closed, next.state.value)
    }
}
