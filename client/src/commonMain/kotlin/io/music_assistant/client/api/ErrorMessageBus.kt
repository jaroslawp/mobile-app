package io.music_assistant.client.api

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.receiveAsFlow

/**
 * App-wide bus for user-visible error messages emitted from non-UI layers
 * (currently: RPC error responses from the server).
 *
 * Backed by a buffered [Channel] rather than a `SharedFlow`, because
 * `MutableSharedFlow.tryEmit` with `replay = 0` drops values when no
 * subscriber is active — and the UI collector only exists while
 * `MainNavigationRoot` is composed. Channels buffer until consumed,
 * so an error emitted before the collector attaches still gets delivered.
 *
 * Single-consumer by construction (only `MainNavigationRoot` collects).
 */
class ErrorMessageBus {
    private val channel = Channel<String>(capacity = Channel.BUFFERED)
    val messages = channel.receiveAsFlow()

    // The same messages for a second listener (the Android Auto session).
    // Not buffered for a late listener: an old error must not show up in the car later.
    private val _broadcast = MutableSharedFlow<String>(
        extraBufferCapacity = 8,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val broadcast: SharedFlow<String> = _broadcast.asSharedFlow()

    /**
     * Non-suspending — safe to call from any context. [onlyInApp] is for a message about something
     * done on the phone's screen: in the car it would cover the music that plays.
     */
    fun emit(message: String, onlyInApp: Boolean = false) {
        channel.trySend(message)
        if (!onlyInApp) _broadcast.tryEmit(message)
    }
}
