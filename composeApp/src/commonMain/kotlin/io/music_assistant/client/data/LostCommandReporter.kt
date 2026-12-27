package io.music_assistant.client.data

import io.music_assistant.client.api.APICommands
import io.music_assistant.client.api.Answer
import io.music_assistant.client.api.ErrorMessageBus
import io.music_assistant.client.api.Request
import io.music_assistant.client.api.ServiceClient
import io.music_assistant.client.utils.monotonicMs
import musicassistantclient.composeapp.generated.resources.Res
import musicassistantclient.composeapp.generated.resources.command_not_sent
import musicassistantclient.composeapp.generated.resources.library_error
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString

/**
 * Tells the user about a command that got no answer: no connection, a connection lost on the
 * way, or a silent server. A refusal of the server is told by [ErrorMessageBus] already, so
 * without this a tap on "clear queue" or "add to library" could end in nothing at all.
 *
 * Left out are the requests that have a place of their own to say it: lists and dialogs with an
 * error text, plays (the player shows them), and the transport commands, which
 * [LocalPlayerAdapter] sends again later. The volume is left out because a slider sends many.
 */
class LostCommandReporter(
    private val client: ServiceClient,
    private val errorBus: ErrorMessageBus,
    private val now: () -> Long = ::monotonicMs,
    private val textOf: suspend (StringResource) -> String = { getString(it) },
) : ServiceClient by client {
    private var lastReport: Long? = null

    // Interface delegation keeps a default body, so this one needs the call written out.
    override suspend fun openWebRTCDataChannel(label: String) = client.openWebRTCDataChannel(label)

    override suspend fun sendRequest(request: Request): Result<Answer> {
        val result = client.sendRequest(request)
        if (result.isFailure) {
            when (request.command) {
                in COMMANDS -> report(Res.string.command_not_sent)
                in SILENT_LOADS -> report(Res.string.library_error)
            }
        }
        return result
    }

    /** One message for a burst: removing ten queue items sends ten commands. */
    private suspend fun report(text: StringResource) {
        val at = now()
        if (lastReport?.let { at - it < REPEAT_MS } == true) return
        lastReport = at
        errorBus.emit(textOf(text), onlyInApp = true)
    }

    internal companion object {
        const val REPEAT_MS = 5_000L

        val COMMANDS = setOf(
            APICommands.PLAYERS_CMD_SET_MEMBERS,
            APICommands.PLAYERS_CMD_UNGROUP,
            APICommands.PLAYERS_SLEEP_TIMER_SET,
            APICommands.PLAYERS_SLEEP_TIMER_CLEAR,
            APICommands.PLAYER_QUEUES_MOVE_ITEM,
            APICommands.PLAYER_QUEUES_MOVE_ITEM_END,
            APICommands.PLAYER_QUEUES_DELETE_ITEM,
            APICommands.PLAYER_QUEUES_CLEAR,
            APICommands.PLAYER_QUEUES_TRANSFER,
            APICommands.PLAYER_QUEUES_OVERLAY,
            APICommands.MUSIC_PLAYLISTS_REMOVE_PLAYLIST_TRACKS,
            APICommands.MUSIC_PLAYLISTS_EXPORT_PLAYLIST,
            APICommands.MUSIC_SET_BOOKMARK,
            APICommands.MUSIC_REMOVE_BOOKMARK,
            APICommands.MUSIC_LIBRARY_ADD_ITEM,
            APICommands.MUSIC_LIBRARY_REMOVE_ITEM,
            APICommands.MUSIC_FAVORITES_ADD_ITEM,
            APICommands.MUSIC_FAVORITES_REMOVE_ITEM,
            APICommands.MUSIC_FAVORITES_SET_ITEM,
            APICommands.MUSIC_REFRESH_ITEM,
            APICommands.AI_RADIO_QUEUE_DJ_SET,
            APICommands.CONFIG_PLAYERS_DSP_SAVE,
            APICommands.CONFIG_PLAYERS_DSP_APPLY_PRESET,
        )

        /** A row of the home screen that fails to load is not shown at all. */
        val SILENT_LOADS = setOf(APICommands.MUSIC_RECOMMENDATIONS_ITEMS)
    }
}
