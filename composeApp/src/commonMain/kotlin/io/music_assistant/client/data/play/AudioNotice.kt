package io.music_assistant.client.data.play

import io.music_assistant.client.utils.SessionState
import io.music_assistant.sendspin.api.AudioPhase
import io.music_assistant.sendspin.api.AudioStatus
import io.music_assistant.sendspin.api.PlayerState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.transformLatest
import musicassistantclient.composeapp.generated.resources.Res
import musicassistantclient.composeapp.generated.resources.play_status_buffering
import musicassistantclient.composeapp.generated.resources.play_status_connection_lost
import musicassistantclient.composeapp.generated.resources.play_status_from_buffer
import musicassistantclient.composeapp.generated.resources.play_status_resuming
import org.jetbrains.compose.resources.StringResource

/**
 * What the sound of the local player does when it is not what "playing" or "paused" says.
 * A play that was asked for and has no answer yet is told by the play target instead, which
 * goes first.
 */
enum class AudioNotice {
    /** The server plays and the connection is up, but there is no audio to play. */
    BUFFERING,

    /** The audio ran out because the connection is down. */
    CONNECTION_LOST,

    /** The connection that stopped the audio is back, and playback is about to go on. */
    RESUMING,

    /** The connection is down, and the audio received before still plays. */
    PLAYING_FROM_BUFFER,

    /** Paused, and the connection is down: Play works, but it has to wait. */
    PAUSED_OFFLINE,
    ;

    /** True when nothing sounds although something should. */
    val isSilent: Boolean get() = this != PLAYING_FROM_BUFFER && this != PAUSED_OFFLINE
}

internal val AudioNotice.label: StringResource
    get() = when (this) {
        AudioNotice.BUFFERING -> Res.string.play_status_buffering
        AudioNotice.CONNECTION_LOST, AudioNotice.PAUSED_OFFLINE -> Res.string.play_status_connection_lost
        AudioNotice.RESUMING -> Res.string.play_status_resuming
        AudioNotice.PLAYING_FROM_BUFFER -> Res.string.play_status_from_buffer
    }

/**
 * The notice for this moment, or null when "playing" and "paused" tell the truth.
 *
 * [interrupted] means that a lost connection stopped the playback, and that nobody has paused,
 * stopped or started anything since.
 */
internal fun audioNoticeOf(
    isPlaying: Boolean,
    interrupted: Boolean,
    session: SessionState,
    sessionReady: Boolean,
    link: PlayerState,
): AudioNotice? {
    // Nothing brings these sessions back by itself, so nothing may promise it.
    if (session is SessionState.Disconnected && session != SessionState.Disconnected.Backgrounded) return null
    if (link == PlayerState.Disabled || link is PlayerState.Failed) return null
    val connected = sessionReady && link is PlayerState.Connected
    return when {
        interrupted -> if (connected) AudioNotice.RESUMING else AudioNotice.CONNECTION_LOST
        !isPlaying -> AudioNotice.PAUSED_OFFLINE.takeIf { session is SessionState.Reconnecting }
        link.audio.sounds -> AudioNotice.PLAYING_FROM_BUFFER.takeUnless { connected }
        link is PlayerState.Connected -> AudioNotice.BUFFERING
        else -> AudioNotice.CONNECTION_LOST
    }
}

private val PlayerState.audio: AudioStatus
    get() = when (this) {
        is PlayerState.Connected -> audio
        is PlayerState.Reconnecting -> audio
        else -> AudioStatus.IDLE
    }

private val AudioStatus.sounds: Boolean get() = phase == AudioPhase.Playing && !starved

/** [pending]: a play request is shown at this moment. */
internal data class AudioNoticeInput(val notice: AudioNotice?, val pending: Boolean)

/**
 * Holds back a notice until it has lasted [AUDIO_NOTICE_DELAY_MS]: a track change and a short
 * reconnect must not flash a text. A notice that follows a play request or another notice shows at
 * once, so that the title does not appear for a moment in between.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun Flow<AudioNoticeInput>.settled(): Flow<AudioNotice?> {
    var shown = false
    return distinctUntilChanged().transformLatest { (notice, pending) ->
        // A stop by the outage is no gap that may pass: without its text "paused" would show.
        val certain = notice == AudioNotice.CONNECTION_LOST || notice == AudioNotice.RESUMING
        if (notice != null && !pending && !shown && !certain) {
            emit(null)
            delay(AUDIO_NOTICE_DELAY_MS)
        }
        shown = notice != null || pending
        emit(notice)
    }.distinctUntilChanged()
}

internal const val AUDIO_NOTICE_DELAY_MS = 1_000L
