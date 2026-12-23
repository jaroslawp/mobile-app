package io.music_assistant.client.data

import co.touchlab.kermit.Logger
import io.music_assistant.client.api.Answer
import io.music_assistant.client.api.Request
import io.music_assistant.client.ui.compose.common.action.PlayerAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlin.concurrent.Volatile

/**
 * Local-player commands travel over the MA API, not over Sendspin. While the
 * command transport is not ready they are queued (deduplicated per action) and
 * replayed by one worker that wakes when [isReady] turns true or when a
 * command is queued while already ready (a send that failed across a
 * readiness bounce). Sendspin activation is not a trigger: the audio
 * connection may stay up through an MA-only outage.
 *
 * Queueing also calls [requestRecovery]. Every command here comes from a user
 * gesture or an interruption, so the queue asks for the session back instead of
 * waiting for readiness to arrive on its own — a backgrounded session torn down
 * for idleness would otherwise only come back on the next foreground.
 *
 * A replay is sent once; a failure during replay is logged and dropped, so
 * a persistently failing command cannot spin the worker.
 *
 * A command that the server answers with an error is not sent again: the server
 * refused it, and [onRejected] gets its action so the caller can undo the
 * optimistic state. The server sends no update for a refused command.
 *
 * A command that starts or moves playback goes through [sendOrDrop] instead
 * and is never queued: replayed after an outage, it would move playback at a
 * moment the user no longer expects.
 */
internal class LocalCommandQueue(
    private val isReady: StateFlow<Boolean>,
    private val send: suspend (Request) -> Result<Answer>,
    scope: CoroutineScope,
    private val onRejected: (PlayerAction) -> Unit = {},
    /** A plain Play waits for the connection (true), or no longer does. */
    private val onWaiting: (Boolean) -> Unit = {},
    /** A plain Play was given up: refused every time, or no connection for [PLAY_WAIT_MS]. */
    private val onPlayFailed: () -> Unit = {},
    private val onSending: (Boolean) -> Unit = {},
    private val startedAfterAll: suspend () -> Boolean = { false },
    private val requestRecovery: () -> Unit,
) {
    private val log = Logger.withTag("Sendspin.LocalCommandQueue")
    private val mutex = Mutex()
    private val queue = mutableListOf<Entry>()
    private val wake = Channel<Unit>(Channel.CONFLATED)

    /** True from the first queued command until the drain has sent it. */
    private val pending = MutableStateFlow(false)

    /** Bumped by every Pause and Stop: a later one cancels a [sendOrDrop] that still waits. */
    @Volatile
    private var pauses = 0

    /** Changes with every Pause, Stop and newer play, to end a wait at once. */
    private val interrupts = MutableStateFlow(0)

    private val _playAttempt = MutableStateFlow(0)

    /** Attempt number (1..[PLAY_ATTEMPTS]) of the plain Play being sent, or 0 when none is. */
    val playAttempt: StateFlow<Int> = _playAttempt.asStateFlow()

    /** Bumped by every plain Play and every newer play request: the older Play is not sent again. */
    @Volatile
    private var plays = 0

    private data class Entry(val action: PlayerAction, val request: Request)

    init {
        scope.launch { isReady.filter { it }.collect { wake.trySend(Unit) } }
        scope.launch { wake.consumeEach { if (isReady.value) drain() } }
    }

    /** [userIntent] false marks a pause the app sends on its own: it never drops a waiting [sendOrDrop]. */
    suspend fun sendOrQueue(action: PlayerAction, request: Request, userIntent: Boolean = true) {
        if (action.movesPlayback) {
            sendOrDrop(listOf(request))
            return
        }
        if (action.endsPlayback && userIntent) {
            pauses++
            interrupts.value++
            _playAttempt.value = 0
        }
        if (!isReady.value) {
            // Enqueue first: the drain must see the entry when readiness flips.
            enqueue(action, request)
            requestRecovery()
            // Readiness can flip between the check and the enqueue, and its wake-up then finds an
            // empty queue. A second wake-up drains the entry, or does nothing while not ready.
            wake.trySend(Unit)
            return
        }
        send(request)
            .onSuccess { if (it.isError) onRejected(action) }
            .onFailure {
                enqueue(action, request)
                wake.trySend(Unit)
            }
    }

    /**
     * Sends [requests] in order, or drops them all. It waits for the session (and asks for it
     * back) and for the queued commands to go first, so an offline pause still lands before
     * it: up to [PLAY_WAIT_MS] for a plain Play, [SEND_OR_DROP_WAIT_MS] for the others. Then
     * [beforeSend] runs and the requests are sent; a failure drops the rest. A Pause or Stop
     * that arrives while it waits drops it too. Returns true when every request was sent.
     */
    suspend fun sendOrDrop(requests: List<Request>, beforeSend: () -> Unit = {}): Boolean {
        val command = requests.lastOrNull()?.command
        val isPlay = command == PLAY_COMMAND
        if (isPlay) supersede()
        val play = plays
        val pausesBefore = pauses
        fun replaced() = pauses != pausesBefore || isPlay && plays != play
        if (!isReady.value) requestRecovery()
        if (isPlay && !isReady.value) onWaiting(true)
        val clear = awaitClear(if (isPlay) PLAY_WAIT_MS else SEND_OR_DROP_WAIT_MS, ::replaced)
        if (isPlay && plays == play) onWaiting(false)
        return when {
            replaced() -> false.also { log.i { "Dropped $command: a later command replaced it" } }
            !clear -> false.also {
                log.i { "Dropped $command: the server is unreachable" }
                if (isPlay) onPlayFailed()
            }
            else -> {
                beforeSend()
                requests.all { request ->
                    val result = if (request.command == PLAY_COMMAND) sendPlay(request) else send(request)
                    result.onFailure { log.w { "Dropped ${request.command}: ${it.message}" } }.isSuccess
                }
            }
        }
    }

    /** False if the session and the queued commands were not ready within [waitMs]. */
    private suspend fun awaitClear(waitMs: Long, replaced: () -> Boolean): Boolean =
        withTimeoutOrNull(waitMs) {
            combine(isReady, pending, interrupts) { ready, queued, _ -> replaced() || ready && !queued }
                .first { it }
        } != null

    /** Another play request replaces the plain Play: stop sending that one again. */
    fun supersede() {
        plays++
        interrupts.value++
        _playAttempt.value = 0
        onWaiting(false)
        onSending(false)
    }

    /**
     * A plain Play the server refuses is sent again, up to [PLAY_ATTEMPTS] times in all: a radio
     * stream that does not deliver audio in time is refused, and can work on the next try. One
     * that lost its answer with the connection is looked up first, and sent again only if it did
     * not start. A Pause, a Stop or a newer play ends the retries.
     */
    private suspend fun sendPlay(request: Request): Result<Answer> {
        supersede()
        val play = plays
        val pausesBefore = pauses
        fun wanted() = plays == play && pauses == pausesBefore
        onSending(true)
        try {
            var attempt = 1
            var outages = 0
            while (true) {
                _playAttempt.value = attempt
                val left = isReady.value
                val result = send(request)
                val refused = result.getOrNull()?.isError == true
                when {
                    !wanted() -> return result
                    result.isFailure -> {
                        log.w { "${request.command} lost with the connection: ${result.exceptionOrNull()?.message}" }
                        onWaiting(true)
                        requestRecovery()
                        val back = awaitClear(PLAY_WAIT_MS) { !wanted() }
                        if (!wanted()) return result
                        if (back && left && startedAfterAll()) return Result.success(Answer(JsonObject(emptyMap())))
                        if (!wanted()) return result
                        onWaiting(false)
                        if (!back || ++outages > MAX_OUTAGES) {
                            onPlayFailed()
                            return result
                        }
                    }
                    !refused -> return result
                    attempt == PLAY_ATTEMPTS -> {
                        onPlayFailed()
                        return result
                    }
                    else -> {
                        log.w { "${request.command} refused by the server (attempt $attempt/$PLAY_ATTEMPTS)" }
                        delay(PLAY_RETRY_PAUSE_MS)
                        if (!wanted()) return result
                        attempt++
                    }
                }
            }
        } finally {
            if (plays == play) {
                _playAttempt.value = 0
                onWaiting(false)
                onSending(false)
            }
        }
    }

    suspend fun clear() = mutex.withLock {
        queue.clear()
        pending.value = false
    }

    private suspend fun drain() {
        val entries = mutex.withLock {
            if (queue.isEmpty()) return
            log.i { "Draining ${queue.size} queued commands" }
            queue.toList().also { queue.clear() }
        }
        entries.forEach { entry ->
            send(entry.request)
                .onSuccess { if (it.isError) onRejected(entry.action) }
                .onFailure { log.w { "Replay of ${entry.request.command} failed: ${it.message}" } }
            delay(REPLAY_SPACING_MS)
        }
        mutex.withLock { pending.value = queue.isNotEmpty() }
    }

    private suspend fun enqueue(action: PlayerAction, request: Request) {
        mutex.withLock {
            val entry = Entry(action, request)
            fun toggle(match: (PlayerAction) -> Boolean) {
                val idx = queue.indexOfFirst { match(it.action) }
                if (idx >= 0) queue.removeAt(idx) else queue.add(entry)
            }
            when (action) {
                PlayerAction.TogglePlayPause -> toggle { it is PlayerAction.TogglePlayPause }
                PlayerAction.Pause, PlayerAction.Stop -> {
                    queue.removeAll { it.action.endsPlayback }
                    queue.add(entry)
                }

                is PlayerAction.ToggleShuffle -> toggle { it is PlayerAction.ToggleShuffle }
                is PlayerAction.ToggleRepeatMode -> {
                    queue.removeAll { it.action is PlayerAction.ToggleRepeatMode }
                    queue.add(entry)
                }

                is PlayerAction.ToggleDontStopTheMusic -> toggle { it is PlayerAction.ToggleDontStopTheMusic }
                is PlayerAction.ToggleCrossfade -> toggle { it is PlayerAction.ToggleCrossfade }

                else -> queue.add(entry)
            }
            pending.value = queue.isNotEmpty()
        }
    }

    internal companion object {
        private const val REPLAY_SPACING_MS = 100L
        private const val PLAY_COMMAND = "players/cmd/play"
        const val PLAY_ATTEMPTS = 3
        const val PLAY_RETRY_PAUSE_MS = 2_000L

        /** The request gate's own budget: long enough to bring back a session torn down for idleness. */
        const val SEND_OR_DROP_WAIT_MS = 10_000L

        /** A plain Play is worth waiting for: a drive through a gap in coverage takes a while. */
        const val PLAY_WAIT_MS = 120_000L
        private const val MAX_OUTAGES = 5
    }
}

/** Pause and Stop: the last one queued wins, and either cancels a waiting [LocalCommandQueue.sendOrDrop]. */
private val PlayerAction.endsPlayback: Boolean
    get() = this == PlayerAction.Pause || this == PlayerAction.Stop

/** Play, Next, Previous and seeks: sent at once or dropped, never queued (see [LocalCommandQueue]). */
internal val PlayerAction.movesPlayback: Boolean
    get() = this == PlayerAction.Play || this == PlayerAction.Next || this == PlayerAction.Previous ||
        this is PlayerAction.SeekTo || this is PlayerAction.SeekBy
