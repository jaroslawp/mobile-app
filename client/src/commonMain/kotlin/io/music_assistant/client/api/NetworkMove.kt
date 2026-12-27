package io.music_assistant.client.api

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/** Networks change back and forth at the edge of the Wi-Fi: only a choice that lasts counts. */
const val NETWORK_SETTLE_MS = 3_000L

/**
 * Calls [move] when the system has chosen another network than the one it used when the connection
 * started. WebRTC looks for networks only at the start, so without this a phone that leaves the
 * house stays on the fading Wi-Fi, where little still arrives, until that is dead at last.
 */
suspend fun followDefaultNetwork(
    defaultNetwork: Flow<Long?>,
    connected: Flow<Boolean>,
    startedOn: () -> Long?,
    move: () -> Unit,
) = combine(defaultNetwork, connected, ::Pair).distinctUntilChanged().collectLatest { (network, up) ->
    val before = startedOn()
    if (!up || network == null || before == null || network == before) return@collectLatest
    delay(NETWORK_SETTLE_MS)
    move()
}
