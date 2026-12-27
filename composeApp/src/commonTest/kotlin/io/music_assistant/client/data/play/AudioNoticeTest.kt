package io.music_assistant.client.data.play

import io.music_assistant.client.api.ConnectionInfo
import io.music_assistant.client.utils.SessionState
import io.music_assistant.sendspin.api.AudioPhase
import io.music_assistant.sendspin.api.AudioStatus
import io.music_assistant.sendspin.api.ClockQuality
import io.music_assistant.sendspin.api.PlayerState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class AudioNoticeTest {
    private val sounding = AudioStatus(AudioPhase.Playing, bufferedMs = 5_000, starved = false)
    private val dry = AudioStatus(AudioPhase.Playing, bufferedMs = 0, starved = true)
    private val filling = AudioStatus(AudioPhase.Buffering, bufferedMs = 100, starved = false)

    private fun up(audio: AudioStatus) = PlayerState.Connected("id", "server", ClockQuality.Good, audio)
    private fun down(audio: AudioStatus) = PlayerState.Reconnecting(attempt = 1, nextRetryAtMs = null, audio = audio)

    private fun notice(
        link: PlayerState,
        isPlaying: Boolean = true,
        interrupted: Boolean = false,
        ready: Boolean = true,
        session: SessionState = SessionState.Disconnected.Backgrounded,
    ) = audioNoticeOf(isPlaying, interrupted, session, ready, link)

    @Test
    fun soundWithAConnectionNeedsNoNotice() = assertNull(notice(up(sounding)))

    @Test
    fun aPausedPlayerNeedsNoNotice() {
        assertNull(notice(up(AudioStatus.IDLE), isPlaying = false))
        assertNull(notice(down(AudioStatus.IDLE), isPlaying = false, ready = false))
    }

    @Test
    fun aPausedPlayerSaysThatItsConnectionIsDown() {
        val session = SessionState.Reconnecting.Direct(1, ConnectionInfo("host", 8095, false))
        val link = down(AudioStatus.IDLE)
        assertEquals(AudioNotice.PAUSED_OFFLINE, notice(link, isPlaying = false, ready = false, session = session))
        assertEquals(false, AudioNotice.PAUSED_OFFLINE.isSilent)
    }

    @Test
    fun playingWithoutSoundIsBuffering() {
        assertEquals(AudioNotice.BUFFERING, notice(up(dry)))
        assertEquals(AudioNotice.BUFFERING, notice(up(filling)))
        assertEquals(AudioNotice.BUFFERING, notice(up(AudioStatus.IDLE)))
    }

    @Test
    fun storedAudioPlaysOnWhenEitherConnectionIsDown() {
        assertEquals(AudioNotice.PLAYING_FROM_BUFFER, notice(down(sounding)))
        assertEquals(AudioNotice.PLAYING_FROM_BUFFER, notice(up(sounding), ready = false))
    }

    @Test
    fun anInterruptionIsLostUntilBothConnectionsAreBack() {
        val idle = AudioStatus.IDLE
        assertEquals(AudioNotice.CONNECTION_LOST, notice(down(idle), isPlaying = false, interrupted = true))
        assertEquals(
            AudioNotice.CONNECTION_LOST,
            notice(up(idle), isPlaying = false, interrupted = true, ready = false),
        )
        assertEquals(AudioNotice.RESUMING, notice(up(idle), isPlaying = false, interrupted = true))
    }

    @Test
    fun aSessionThatStaysAwayPromisesNothing() {
        assertNull(notice(down(dry), interrupted = true, session = SessionState.Disconnected.ByUser))
        assertNull(notice(down(dry), interrupted = true, session = SessionState.Disconnected.Error(null)))
        assertNull(notice(PlayerState.Disabled))
    }

    @Test
    fun aShortGapShowsNothing() = runTest {
        val input = MutableStateFlow(AudioNoticeInput(null, pending = false))
        val shown = mutableListOf<AudioNotice?>()
        backgroundScope.launch { input.settled().collect { shown += it } }
        runCurrent()

        input.value = AudioNoticeInput(AudioNotice.BUFFERING, pending = false)
        advanceTimeBy(AUDIO_NOTICE_DELAY_MS - 1)
        input.value = AudioNoticeInput(null, pending = false)
        advanceTimeBy(AUDIO_NOTICE_DELAY_MS * 2)
        assertEquals(listOf<AudioNotice?>(null), shown)

        input.value = AudioNoticeInput(AudioNotice.BUFFERING, pending = false)
        advanceTimeBy(AUDIO_NOTICE_DELAY_MS + 1)
        assertEquals(listOf(null, AudioNotice.BUFFERING), shown)
    }

    @Test
    fun aStopByTheOutageShowsAtOnce() = runTest {
        val input = MutableStateFlow(AudioNoticeInput(null, pending = false))
        val shown = mutableListOf<AudioNotice?>()
        backgroundScope.launch { input.settled().collect { shown += it } }
        runCurrent()

        input.value = AudioNoticeInput(AudioNotice.CONNECTION_LOST, pending = false)
        runCurrent()

        assertEquals(listOf(null, AudioNotice.CONNECTION_LOST), shown)
    }

    @Test
    fun aNoticeFollowsAPlayRequestAndAnotherNoticeAtOnce() = runTest {
        val input = MutableStateFlow(AudioNoticeInput(null, pending = true))
        val shown = mutableListOf<AudioNotice?>()
        backgroundScope.launch { input.settled().collect { shown += it } }
        runCurrent()

        input.value = AudioNoticeInput(AudioNotice.BUFFERING, pending = false)
        runCurrent()
        input.value = AudioNoticeInput(AudioNotice.CONNECTION_LOST, pending = false)
        runCurrent()

        assertEquals(listOf(null, AudioNotice.BUFFERING, AudioNotice.CONNECTION_LOST), shown)
    }
}
