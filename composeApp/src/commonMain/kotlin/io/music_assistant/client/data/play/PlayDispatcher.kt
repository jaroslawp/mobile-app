package io.music_assistant.client.data.play

import co.touchlab.kermit.Logger
import io.music_assistant.client.api.Request
import io.music_assistant.client.api.ServiceClient
import io.music_assistant.client.data.model.client.PlayTarget
import io.music_assistant.client.data.model.client.QueueOption
import io.music_assistant.client.data.model.client.RepeatMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The single sender of `player_queues/play_media`, for every surface (screens, Android Auto,
 * CarPlay).
 *
 * Requests run in the app [scope], not the caller's: the server answers only after it has
 * resolved the media and started playback, which can take tens of seconds, and leaving the
 * screen must not abandon the request.
 *
 * Each queue has one lane: one request on the server and a waiting list that [coalesce]
 * keeps short. The server serializes play actions per queue and never cancels a running
 * one, so sending a burst of taps would only make it play each of them in turn. Lanes of
 * different queues are independent.
 *
 * [beforeSend] runs before each request leaves, with its queue id. The local player uses it
 * to bring its audio link up first: the server rejects a play for a player it cannot reach.
 */
class PlayDispatcher(
    private val apiClient: ServiceClient,
    private val scope: CoroutineScope,
    private val resolveName: suspend (uri: String) -> String? = { null },
    private val afterGiveUp: suspend (queueId: String) -> Unit = {},
    private val hasNothingToResume: (queueId: String) -> Boolean = { false },
    private val beforeSend: suspend (queueId: String) -> Unit = {},
) {
    /** The item being started per queue, while its request runs and shortly after it failed. */
    val targets = MutableStateFlow<Map<String, PlayTarget>>(emptyMap())
    private val failureNotices = mutableMapOf<String, Job>()

    private val log = Logger.withTag("Session.PlayDispatch")

    private data class Lane(
        val inProgress: PlayRequest? = null,
        val waiting: List<PlayRequest> = emptyList(),
    )

    /** A queue has a lane exactly while its worker runs; both change only inside `update`. */
    private val lanes = MutableStateFlow<Map<String, Lane>>(emptyMap())

    /** Queues with a request on the server or waiting for it. */
    val busyQueueIds: StateFlow<Set<String>> = lanes
        .map { it.keys }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, emptySet())

    private val _accepted = MutableSharedFlow<String>(
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** The queue of every request [play] accepts, once per request, coalesced or not. */
    val accepted: SharedFlow<String> = _accepted

    /** The last request of each queue, to start the same media again after the server lost the queue. */
    private val lastRequests = MutableStateFlow<Map<String, PlayRequest>>(emptyMap())

    fun lastRequest(queueId: String): PlayRequest? = lastRequests.value[queueId]

    /** Enqueues synchronously, so taps keep their order whatever thread the worker runs on. */
    fun play(request: PlayRequest) {
        dismissFailure(request.queueOrPlayerId)
        val queueId = request.queueOrPlayerId
        // Only requests that start playback: repeating "add to queue" or "play next" would duplicate items.
        if (request.option != QueueOption.ADD && request.option != QueueOption.NEXT) {
            lastRequests.update { it + (queueId to request) }
        }
        _accepted.tryEmit(queueId)
        var startWorker = false
        val lane = lanes.updateAndGet { current ->
            val lane = current[queueId]
            startWorker = lane == null
            val base = lane ?: Lane()
            current + (queueId to base.copy(waiting = coalesce(base.waiting, base.inProgress, request)))
        }.getValue(queueId)
        log.i { "$queueId: got $request; in progress=${lane.inProgress != null} waiting=${lane.waiting.size}" }
        if (startWorker) scope.launch { drain(queueId) }
    }

    private suspend fun drain(queueId: String) {
        try {
            while (true) {
                val next = takeNext(queueId) ?: return
                beforeSend(queueId)
                if (next.playsAudiobook) disableRepeat(queueId)
                val naming = announce(queueId, next)
                try {
                    sendWithRetries(queueId, next)
                } finally {
                    naming?.cancel()
                    targets.update { if (it[queueId]?.failed == true) it else it - queueId }
                }
            }
        } catch (e: Throwable) {
            // Only app-scope cancellation or a broken no-throw contract of sendRequest gets here.
            // A lane that outlived its worker would make the queue look busy and swallow every tap.
            lanes.update { it - queueId }
            throw e
        }
    }

    /**
     * A play the server has not answered within [ATTEMPT_TIMEOUT_MS] is
     * sent again, up to [MAX_ATTEMPTS] times in all. The attempt number is published in
     * [attempts] so the player bar can say "Retrying 2/3…". A transport failure (connection
     * down) is retried without using up an attempt for a while; a refusal by the server uses one.
     * Retries stop as soon as a newer request waits for the queue.
     */
    private suspend fun sendWithRetries(queueId: String, request: PlayRequest) {
        var outageRetries = 0
        try {
            var attempt = 1
            // A newer request for the queue replaces the retries of this one.
            while (attempt <= MAX_ATTEMPTS && (attempt + outageRetries == 1 || !hasWaiting(queueId))) {
                attempts.update { it + (queueId to attempt) }
                val result = withTimeoutOrNull(ATTEMPT_TIMEOUT_MS) { apiClient.sendRequest(request.toRequest()) }
                when {
                    result == null -> {
                        log.w { "$queueId: no answer to play_media within ${ATTEMPT_TIMEOUT_MS / 1000} s (attempt $attempt/$MAX_ATTEMPTS)" }
                        attempt++
                    }
                    result.isFailure -> {
                        // Transport problem (connection down, not ready): the link is not the
                        // station, so it does not use up an attempt. Wait for the connection for
                        // OUTAGE_RETRIES pauses in all, then count each failure as one.
                        log.w(result.exceptionOrNull()) {
                            "$queueId: play_media transport failure (attempt $attempt/$MAX_ATTEMPTS)"
                        }
                        if (outageRetries < OUTAGE_RETRIES) outageRetries++ else attempt++
                        if (!hasWaiting(queueId)) delay(OUTAGE_RETRY_PAUSE_MS)
                    }
                    // The server refused the play. Some refusals are timing (the stream probe of a
                    // radio station has a hard 5 s limit and some stations answer after about
                    // 5.5 s), so it is asked again, as often as the other attempts. A refused
                    // play_media changes nothing on the server, so asking again costs a few seconds.
                    result.getOrNull()?.json?.containsKey("error_code") == true -> {
                        log.w { "$queueId: play_media refused by the server (attempt $attempt/$MAX_ATTEMPTS): ${result.getOrNull()?.json}" }
                        attempt++
                        if (attempt <= MAX_ATTEMPTS) delay(REFUSAL_RETRY_PAUSE_MS)
                    }
                    else -> return
                }
            }
            if (attempt > MAX_ATTEMPTS) {
                log.w { "$queueId: giving up after $MAX_ATTEMPTS attempts" }
                if (!hasWaiting(queueId)) reportFailure(queueId)
            }
        } finally {
            attempts.update { it - queueId }
        }
    }

    /** Looks up what [request] starts, so the screens can name it. "Add" and "play next" start nothing. */
    private fun announce(queueId: String, request: PlayRequest): Job? {
        if (request.option == QueueOption.ADD || request.option == QueueOption.NEXT) return null
        val uri = request.startItem?.takeIf { "://" in it } ?: request.media.firstOrNull() ?: return null
        return scope.launch {
            resolveName(uri)?.let { name -> targets.update { it + (queueId to PlayTarget(name)) } }
        }
    }

    /**
     * Says which item failed. With something to go back to, for [FAILED_NOTICE_MS], then
     * [afterGiveUp] acts; else until the user does something. A new [play] ends it either way.
     */
    private fun reportFailure(queueId: String) {
        targets.update { current ->
            current[queueId]?.let { current + (queueId to it.copy(failed = true)) } ?: current
        }
        if (hasNothingToResume(queueId)) return
        failureNotices[queueId] = scope.launch {
            delay(FAILED_NOTICE_MS)
            targets.update { it - queueId }
            afterGiveUp(queueId)
        }
    }

    /** Ends a failure notice, and with it the return to the previous item. */
    fun dismissFailure(queueId: String) {
        failureNotices.remove(queueId)?.cancel()
        targets.update { if (it[queueId]?.failed == true) it - queueId else it }
    }

    /** Play while the failure is shown asks for the same item again. False if none is shown. */
    fun retryFailed(queueId: String): Boolean {
        val request = lastRequest(queueId)?.takeIf { targets.value[queueId]?.failed == true }
        request?.let(::play)
        return request != null
    }

    private fun hasWaiting(queueId: String) = !lanes.value[queueId]?.waiting.isNullOrEmpty()

    /** Attempt number (1..[MAX_ATTEMPTS]) of the play request running per queue. */
    val attempts = MutableStateFlow<Map<String, Int>>(emptyMap())

    /**
     * A repeating queue preloads its current audiobook as its own next item, from 0, and the
     * server then loses the seek and the resume position of the book. The player controls hide
     * repeat for audiobooks, so a repeat mode left from music would stay on unseen. A failure
     * does not stop the play request.
     */
    private suspend fun disableRepeat(queueId: String) {
        apiClient.sendRequest(Request.Queue.setRepeatMode(queueId, RepeatMode.OFF))
            .onFailure { log.w(it) { "$queueId: repeat off failed: ${it.message}" } }
    }

    /** Moves the first waiting request to "in progress", or closes the lane if none waits. */
    private fun takeNext(queueId: String): PlayRequest? {
        var next: PlayRequest? = null
        lanes.update { current ->
            val waiting = current[queueId]?.waiting.orEmpty()
            next = waiting.firstOrNull()
            next?.let { current + (queueId to Lane(inProgress = it, waiting = waiting.drop(1))) }
                ?: (current - queueId)
        }
        return next
    }

    private fun PlayRequest.toRequest() = Request.Library.play(
        media = media,
        queueOrPlayerId = queueOrPlayerId,
        option = option,
        endlessMixMode = endlessMixMode,
        startItem = startItem,
        shuffle = shuffle,
        startFromBeginning = startFromBeginning,
        sort = sort,
        startPosition = startPosition,
    )

    companion object {
        /** Longer than the server's own 30 s wait for audio, so that its refusal arrives first. */
        const val ATTEMPT_TIMEOUT_MS = 45_000L
        const val MAX_ATTEMPTS = 3
        const val OUTAGE_RETRIES = 40 // about two minutes
        const val OUTAGE_RETRY_PAUSE_MS = 3_000L
        const val REFUSAL_RETRY_PAUSE_MS = 2_000L
        const val FAILED_NOTICE_MS = 10_000L
    }
}
