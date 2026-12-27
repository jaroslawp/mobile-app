package io.music_assistant.client.services

import io.music_assistant.client.data.model.client.items.EpisodeNumberFormat
import musicassistantclient.composeapp.generated.resources.Res
import musicassistantclient.composeapp.generated.resources.action_pause
import musicassistantclient.composeapp.generated.resources.action_play
import musicassistantclient.composeapp.generated.resources.cd_favorite
import musicassistantclient.composeapp.generated.resources.media_action_forward
import musicassistantclient.composeapp.generated.resources.media_action_next
import musicassistantclient.composeapp.generated.resources.media_action_next_player
import musicassistantclient.composeapp.generated.resources.media_action_open_app
import musicassistantclient.composeapp.generated.resources.media_action_previous
import musicassistantclient.composeapp.generated.resources.media_action_repeat
import musicassistantclient.composeapp.generated.resources.media_action_rewind
import musicassistantclient.composeapp.generated.resources.media_action_shuffle
import musicassistantclient.composeapp.generated.resources.media_artist_on_player
import musicassistantclient.composeapp.generated.resources.media_queue_now_playing
import musicassistantclient.composeapp.generated.resources.media_unknown_artist
import musicassistantclient.composeapp.generated.resources.media_unknown_track
import musicassistantclient.composeapp.generated.resources.play_status_buffering
import musicassistantclient.composeapp.generated.resources.play_status_connecting
import musicassistantclient.composeapp.generated.resources.play_status_connection_lost
import musicassistantclient.composeapp.generated.resources.play_status_failed
import musicassistantclient.composeapp.generated.resources.play_status_from_buffer
import musicassistantclient.composeapp.generated.resources.play_status_resuming
import musicassistantclient.composeapp.generated.resources.play_status_retrying
import musicassistantclient.composeapp.generated.resources.play_status_waiting
import org.jetbrains.compose.resources.getString

/**
 * Media session / notification labels resolved once for the active locale from the
 * shared Compose string catalog — the same Lokalise-managed source the rest of the
 * app uses. Mirrors [io.music_assistant.client.carplay.CarPlayStrings]: the session
 * writers are synchronous, so they read these fields after [load] completes (the
 * writer collectors are started only after loading, see SharedMediaSessionManager).
 */
class MediaSessionStrings internal constructor(
    val unknownTrack: String,
    val unknownArtist: String,
    val nowPlaying: String,
    val rewind: String,
    val forward: String,
    val nextPlayer: String,
    val shuffle: String,
    val repeat: String,
    val favorite: String,
    val openApp: String,
    val play: String,
    val pause: String,
    val next: String,
    val previous: String,
    val connecting: String,
    val failed: String,
    val waiting: String,
    val buffering: String,
    val connectionLost: String,
    val resuming: String,
    val fromBuffer: String,
    private val retryingTemplate: String,
    val episodeNumbers: EpisodeNumberFormat,
    private val artistOnPlayerTemplate: String,
) {
    /** Localized "Retrying 2/3…" for the title line while a play is asked again. */
    fun retrying(attempt: Int, max: Int): String =
        retryingTemplate.replace("%1\$d", attempt.toString()).replace("%2\$d", max.toString())

    /** Localized "<artist> (on <player>)" for the multi-player artist suffix. */
    fun artistWithPlayer(artist: String, player: String): String =
        artistOnPlayerTemplate.replace("%1\$s", artist).replace("%2\$s", player)

    companion object {
        suspend fun load(): MediaSessionStrings = MediaSessionStrings(
            unknownTrack = getString(Res.string.media_unknown_track),
            unknownArtist = getString(Res.string.media_unknown_artist),
            nowPlaying = getString(Res.string.media_queue_now_playing),
            rewind = getString(Res.string.media_action_rewind),
            forward = getString(Res.string.media_action_forward),
            nextPlayer = getString(Res.string.media_action_next_player),
            shuffle = getString(Res.string.media_action_shuffle),
            repeat = getString(Res.string.media_action_repeat),
            favorite = getString(Res.string.cd_favorite),
            openApp = getString(Res.string.media_action_open_app),
            play = getString(Res.string.action_play),
            pause = getString(Res.string.action_pause),
            next = getString(Res.string.media_action_next),
            previous = getString(Res.string.media_action_previous),
            connecting = getString(Res.string.play_status_connecting),
            failed = getString(Res.string.play_status_failed),
            waiting = getString(Res.string.play_status_waiting),
            buffering = getString(Res.string.play_status_buffering),
            connectionLost = getString(Res.string.play_status_connection_lost),
            resuming = getString(Res.string.play_status_resuming),
            fromBuffer = getString(Res.string.play_status_from_buffer),
            retryingTemplate = getString(Res.string.play_status_retrying),
            episodeNumbers = EpisodeNumberFormat.load(),
            artistOnPlayerTemplate = getString(Res.string.media_artist_on_player),
        )
    }
}
