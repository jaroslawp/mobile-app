package io.music_assistant.client.data.play

import co.touchlab.kermit.Logger
import io.music_assistant.client.api.Answer
import io.music_assistant.client.api.Request
import io.music_assistant.client.api.ServiceClient
import io.music_assistant.client.data.model.client.PlayTarget
import io.music_assistant.client.data.model.client.QueueOption
import io.music_assistant.client.data.model.client.RepeatMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * How long an outage may last for playback to go on by itself after it: a long drive without
 * coverage, but not the next morning.
 */
const val OUTAGE_PATIENCE_MS = 30 * 60_000L

/**
 * The single sender of everything that starts playback: `player_queues/play_media` of every
 * surface (screens, Android Auto, CarPlay) and the local player's Play.
 *
 * The server runs the play actions of a queue one at a time, never cancels a running one, and
 * makes a Pause wait behind it. So each queue has one lane: at most one request on the server
 * and a waiting list that [coalesce] keeps short. Asking again for what is already being
 * started adds nothing. Lanes of different queues are independent.
 *
 * Requests run in the app [scope], not the caller's: the server answers only after it has
 * resolved the media and started playback, which can take tens of seconds, and leaving the
 * screen must not abandon the request.
 *
 * [beforeSend] runs before each request leaves, with its queue id. The local player uses it
 * to bring its audio link up first: the server rejects a play for a player it cannot reach.
 */
@Suppress("TooManyFunctions")
class PlayDispatcher(
    private val apiClient: ServiceClient,
    private val scope: CoroutineScope,
    private val resolveName: suspend (uri: String) -> String? = { null },
    private val isReady: StateFlow<Boolean> = MutableStateFlow(true),
    private val requestRecovery: () -> Unit = {},
    private val startedAfterAll: suspend (queueId: String, uri: String?, plain: Boolean) -> Boolean =
        { _, _, _ -> false },
    private val pauseAgain: (queueId: String) -> Unit = {},
    /** The server took a request that starts playback: the sound follows later. */
    private val taken: (queueId: String) -> Unit = {},
    private val beforeResume: suspend (queueId: String) -> Unit = {},
    private val timeSource: TimeSource = TimeSource.Monotonic,
    private val beforeSend: suspend (queueId: String) -> Unit = {},
) {
    /** What is being started per queue, or could not be. */
    val targets = MutableStateFlow<Map<String, PlayTarget>>(emptyMap())

    /** Attempt number (1..[MAX_ATTEMPTS]) of the request running per queue. */
    val attempts = MutableStateFlow<Map<String, Int>>(emptyMap())

    private val log = Logger.withTag("Session.PlayDispatch")

    private data class Lane(
        val inProgress: PlayRequest? = null,
        val waiting: List<PlayRequest> = emptyList(),
    )

    /** A queue has a lane exactly while its worker runs; both change only inside `update`. */
    private val lanes = MutableStateFlow<Map<String, Lane>>(emptyMap())

    /** Queues whose running request was paused: not sent again, and paused if it starts anyway. */
    private val stopped = MutableStateFlow<Set<String>>(emptySet())

    /** The newest request that starts playback per queue: only its name may be shown. */
    private val latest = MutableStateFlow<Map<String, PlayRequest>>(emptyMap())

    /** The request behind a shown failure: Play asks for it again. */
    private val failed = MutableStateFlow<Map<String, PlayRequest>>(emptyMap())

    /** What a paused request showed, to show it again if Play takes the pause back. */
    private val stoppedTargets = MutableStateFlow<Map<String, PlayTarget>>(emptyMap())

    /**
     * Name of an item that did not start, or was paused while starting: the server's queue may
     * hold it while it reports the previous one as current, and a plain Play starts it.
     */
    private val leftInQueue = MutableStateFlow<Map<String, String>>(emptyMap())

    /** Queues with a request on the server or waiting for it. */
    val busyQueueIds: StateFlow<Set<String>> = lanes
        .combine(stopped) { lanes, stopped -> lanes.keys - stopped }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, emptySet())

    private val _accepted = MutableSharedFlow<String>(
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** The queue of every request [play] accepts, once per request, coalesced or not. */
    val accepted: SharedFlow<String> = _accepted

    /** Enqueues synchronously, so taps keep their order whatever thread the worker runs on. */
    fun play(request: PlayRequest) = enqueue(request, currentName = "")

    /**
     * The local player's Play. While something is being started it adds nothing (after [stop] it
     * takes the pause back), after a failure it asks for the failed item again, and else it
     * resumes [playerId], whose current item is [currentName].
     */
    fun playPressed(queueId: String, playerId: String, currentName: String) {
        val lane = lanes.value[queueId]
        if (lane?.inProgress?.startsPlayback == true) {
            if (queueId in stopped.value && lane.waiting.isEmpty()) {
                stopped.update { it - queueId }
                stoppedTargets.value[queueId]?.let { target -> targets.update { it + (queueId to target) } }
            }
            return
        }
        val again = failed.value[queueId]?.takeIf { targets.value[queueId]?.failed == true }
        enqueue(
            again ?: PlayRequest(queueId, emptyList(), option = null, resumePlayerId = playerId),
            currentName,
        )
    }

    /**
     * Pause or Stop: what is being started is not sent again, waiting requests to start something
     * are dropped, and it no longer shows as connecting.
     */
    fun stop(queueId: String) {
        dismissFailure(queueId)
        lanes.value[queueId]?.inProgress?.takeIf { it.startsPlayback } ?: return
        lanes.update { current ->
            current[queueId]?.let { lane ->
                current + (queueId to lane.copy(waiting = lane.waiting.filterNot { it.startsPlayback }))
            } ?: current
        }
        stopped.update { it + queueId }
        targets.value[queueId]?.let { target ->
            stoppedTargets.update { it + (queueId to target.copy(waiting = false)) }
            remember(queueId, target.name)
        }
        targets.update { it - queueId }
        attempts.update { it - queueId }
        log.i { "$queueId: stopped while starting" }
    }

    /** Next or Previous: the server's queue moves on from the item that was left in it. */
    fun skip(queueId: String) {
        dismissFailure(queueId)
        leftInQueue.update { it - queueId }
    }

    private fun dismissFailure(queueId: String) {
        failed.update { it - queueId }
        targets.update { if (it[queueId]?.failed == true) it - queueId else it }
    }

    private fun enqueue(request: PlayRequest, currentName: String) {
        val queueId = request.queueOrPlayerId
        dismissFailure(queueId)
        if (request.startsPlayback) {
            stopped.update { it - queueId }
            latest.update { it + (queueId to request) }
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
        if (request.startsPlayback) announce(queueId, request, currentName)
        if (startWorker) scope.launch { drain(queueId) }
    }

    /** Shows the newest thing asked for, at once: also while an older request is still running. */
    private fun announce(queueId: String, request: PlayRequest, currentName: String) {
        if (request.resumePlayerId != null) {
            val name = leftInQueue.value[queueId] ?: currentName
            targets.update { it + (queueId to PlayTarget(name)) }
            return
        }
        // Without a name the player still says that something is being started.
        targets.update { it + (queueId to PlayTarget(request.name.orEmpty())) }
        if (request.name != null) return
        val uri = request.startItem?.takeIf { "://" in it } ?: request.media.firstOrNull() ?: return
        scope.launch {
            val name = resolveName(uri) ?: return@launch
            val lane = lanes.value[queueId]
            val pending = lane?.inProgress == request || lane?.waiting?.contains(request) == true
            val wanted = latest.value[queueId] == request &&
                queueId !in stopped.value &&
                (pending || failed.value[queueId] == request)
            if (!wanted) return@launch
            targets.update { it + (queueId to (it[queueId] ?: PlayTarget(name)).copy(name = name)) }
            if (failed.value[queueId] == request) remember(queueId, name)
        }
    }

    private suspend fun drain(queueId: String) {
        try {
            while (true) {
                val next = takeNext(queueId) ?: return
                if (next.playsAudiobook) disableRepeat(queueId)
                try {
                    send(queueId, next)
                } finally {
                    attempts.update { it - queueId }
                    if (!hasWaiting(queueId)) {
                        targets.update { if (it[queueId]?.failed == true) it else it - queueId }
                    }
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
     * Sends one request and sees it through. It is sent again only when the server cannot have
     * started it: the connection dropped (and the queue does not play it), the player was not
     * registered yet, or the refusal came quickly, as when a radio stream answers just too slowly
     * for the server's probe. A refusal after the server's long wait for audio is final, and so
     * is silence: another copy would only queue up behind the first.
     */
    private suspend fun send(queueId: String, request: PlayRequest) {
        val starts = request.startsPlayback
        val uri = request.startItem?.takeIf { "://" in it } ?: request.media.singleOrNull()
        val plain = request.resumePlayerId != null
        var refusals = 0
        var outages = 0
        var unavailable = 0
        while (queueId !in stopped.value) {
            if (!awaitReady(queueId)) return reportFailure(queueId, request)
            if (request.resumePlayerId != null) beforeResume(queueId)
            beforeSend(queueId)
            if (queueId in stopped.value) return
            if (starts) attempts.update { it + (queueId to refusals + 1) }
            val left = isReady.value
            val sentAt = timeSource.markNow()
            val result = withTimeoutOrNull(ANSWER_TIMEOUT_MS) { apiClient.sendRequest(request.toRequest()) }
            when {
                result == null -> {
                    log.w { "$queueId: no answer within ${ANSWER_TIMEOUT_MS / 1000} s" }
                    if (starts && startedAfterAll(queueId, uri, plain)) return pauseIfStopped(queueId)
                    return reportFailure(queueId, request)
                }

                result.isFailure -> {
                    log.w(result.exceptionOrNull()) { "$queueId: transport failure" }
                    if (hasWaiting(queueId) || (!starts && left)) return
                    if (++outages > MAX_OUTAGES) return reportFailure(queueId, request)
                    markWaiting(queueId, true)
                    delay(OUTAGE_RETRY_PAUSE_MS)
                    if (!awaitReady(queueId)) return reportFailure(queueId, request)
                    val started = starts && left && startedAfterAll(queueId, uri, plain)
                    markWaiting(queueId, false)
                    if (started) return pauseIfStopped(queueId)
                }

                result.getOrNull().errorCode() != null -> {
                    log.w { "$queueId: refused by the server: ${result.getOrNull()?.json}" }
                    if (hasWaiting(queueId)) return
                    if (result.getOrNull().errorCode() == PLAYER_UNAVAILABLE) {
                        if (++unavailable > MAX_UNAVAILABLE) return reportFailure(queueId, request)
                    } else {
                        val quick = sentAt.elapsedNow() < QUICK_REFUSAL_MS.milliseconds
                        if (++refusals >= MAX_ATTEMPTS || !quick) return reportFailure(queueId, request)
                    }
                    delay(REFUSAL_RETRY_PAUSE_MS)
                }

                else -> {
                    if (starts) leftInQueue.update { it - queueId }
                    if (starts && queueId !in stopped.value) taken(queueId)
                    return pauseIfStopped(queueId)
                }
            }
            if (hasWaiting(queueId)) return
        }
    }

    /** False if the session did not come back within [READY_WAIT_MS]. A stop or newer request ends the wait. */
    private suspend fun awaitReady(queueId: String): Boolean {
        if (isReady.value) return true
        markWaiting(queueId, true)
        requestRecovery()
        val ended = withTimeoutOrNull(READY_WAIT_MS) {
            combine(isReady, stopped, lanes) { ready, stops, lanes ->
                ready || queueId in stops || lanes[queueId]?.waiting.orEmpty().isNotEmpty()
            }.first { it }
        } != null
        markWaiting(queueId, false)
        return ended
    }

    /** Says which item failed, until the next command. Nothing else is started by itself. */
    private fun reportFailure(queueId: String, request: PlayRequest) {
        if (!request.startsPlayback || queueId in stopped.value || hasWaiting(queueId)) return
        log.w { "$queueId: giving up" }
        failed.update { it + (queueId to request) }
        targets.update {
            it + (queueId to (it[queueId] ?: PlayTarget("")).copy(failed = true, waiting = false, justFailed = true))
        }
        scope.launch {
            delay(FAILURE_NOTICE_MS)
            if (failed.value[queueId] !== request) return@launch
            targets.update { current ->
                current[queueId]?.let { current + (queueId to it.copy(justFailed = false)) } ?: current
            }
        }
        targets.value[queueId]?.let { remember(queueId, it.name) }
    }

    private fun remember(queueId: String, name: String) {
        if (name.isNotEmpty()) leftInQueue.update { it + (queueId to name) }
    }

    private fun markWaiting(queueId: String, waiting: Boolean) {
        if (hasWaiting(queueId)) return
        targets.update { current ->
            current[queueId]?.let { current + (queueId to it.copy(waiting = waiting)) } ?: current
        }
    }

    private fun pauseIfStopped(queueId: String) {
        if (queueId in stopped.value) pauseAgain(queueId)
    }

    private fun hasWaiting(queueId: String) = !lanes.value[queueId]?.waiting.isNullOrEmpty()

    private val PlayRequest.startsPlayback
        get() = option != QueueOption.ADD && option != QueueOption.NEXT

    private fun Answer?.errorCode(): Int? =
        this?.json?.get("error_code")?.let { it.jsonPrimitive.intOrNull }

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

    private fun PlayRequest.toRequest() = resumePlayerId
        ?.let { Request.Player.simpleCommand(playerId = it, command = "play") }
        ?: queueItemId?.let { Request.Queue.playIndex(queueId = queueOrPlayerId, queueItemId = it) }
        ?: Request.Library.play(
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
        const val ANSWER_TIMEOUT_MS = 45_000L

        /** A plain Play is worth waiting for: a drive through a gap in coverage takes a while. */
        const val READY_WAIT_MS = OUTAGE_PATIENCE_MS
        const val MAX_ATTEMPTS = 3

        /** How long "could not play" covers the title of an item that still plays. */
        const val FAILURE_NOTICE_MS = 8_000L
        const val QUICK_REFUSAL_MS = 15_000L

        /** On the move the connection comes and goes many times before it holds. */
        const val MAX_OUTAGES = 20
        const val OUTAGE_RETRY_PAUSE_MS = 3_000L
        const val MAX_UNAVAILABLE = 10
        const val REFUSAL_RETRY_PAUSE_MS = 2_000L
        private const val PLAYER_UNAVAILABLE = 10
    }
}
