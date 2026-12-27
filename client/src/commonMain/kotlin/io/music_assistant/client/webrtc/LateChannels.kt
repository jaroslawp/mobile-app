package io.music_assistant.client.webrtc

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update

/**
 * The channels opened on a live peer after its offer. Their callers own them, but no event
 * reports their end once the peer is gone: a caller would wait on such a channel until its own
 * timeout, while the next peer is long ready. So the peer's teardown closes them.
 */
internal class LateChannels {
    private val channels = MutableStateFlow<List<DataChannelWrapper>>(emptyList())

    fun add(channel: DataChannelWrapper) =
        channels.update { open -> open.filter { it.state.value != DataChannelState.Closed } + channel }

    suspend fun closeAll() = channels.getAndUpdate { emptyList() }.forEach { it.close() }
}
