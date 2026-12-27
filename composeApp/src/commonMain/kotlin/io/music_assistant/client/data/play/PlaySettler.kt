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
 *
 * A [plain] Play starts nothing new, and a second one does no harm: it goes out again at once,
 * unless the server is busy with the first.
 */
suspend fun ServiceClient.playStartedAfterAll(queueId: String, uri: String? = null, plain: Boolean = false): Boolean {
    val settlePolls = if (plain) 1 else SETTLE_POLLS
    repeat(settlePolls + BUSY_POLLS) { poll ->
        delay(if (plain && poll == 0) PLAIN_FIRST_POLL_MS else SETTLE_POLL_MS)
        val queue = sendRequest(Request.Queue.all()).resultAsEach<ServerQueue>()
            ?.firstOrNull { it.queueId == queueId }
        val playing = queue?.state?.name.equals("playing", ignoreCase = true)
        if (playing && (uri == null || queue?.currentItem?.mediaItem?.uri == uri)) return true
        val busy = queue?.extraAttributes?.playActionInProgress == true
        if (queue != null && !busy && poll >= settlePolls - 1) return false
    }
    return false
}

private const val SETTLE_POLL_MS = 3_000L
private const val PLAIN_FIRST_POLL_MS = 500L
private const val SETTLE_POLLS = 12 // 36 s, past the server's own wait
private const val BUSY_POLLS = 20
