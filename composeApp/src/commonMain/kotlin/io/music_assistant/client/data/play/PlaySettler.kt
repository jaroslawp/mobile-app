package io.music_assistant.client.data.play

import io.music_assistant.client.api.Request
import io.music_assistant.client.api.ServiceClient
import io.music_assistant.client.data.model.server.ServerQueue
import io.music_assistant.client.utils.resultAsEach
import kotlinx.coroutines.delay

/**
 * For a play request that left and lost its answer with the connection. The server still
 * works on it (it waits up to 30 s for audio), and a copy sent now would only queue up
 * behind it. True when the queue plays what was asked, [uri] or anything if null; false
 * when the server is done with it and it is not playing, so it can be sent again.
 */
suspend fun ServiceClient.playStartedAfterAll(queueId: String, uri: String? = null): Boolean {
    repeat(SETTLE_POLLS + BUSY_POLLS) { poll ->
        delay(SETTLE_POLL_MS)
        val queue = sendRequest(Request.Queue.all()).resultAsEach<ServerQueue>()
            ?.firstOrNull { it.queueId == queueId }
        val playing = queue?.state?.name.equals("playing", ignoreCase = true)
        if (playing && (uri == null || queue?.currentItem?.mediaItem?.uri == uri)) return true
        val busy = queue?.extraAttributes?.playActionInProgress == true
        if (queue != null && !busy && poll >= SETTLE_POLLS - 1) return false
    }
    return false
}

private const val SETTLE_POLL_MS = 3_000L
private const val SETTLE_POLLS = 12 // 36 s, past the server's own wait
private const val BUSY_POLLS = 20
