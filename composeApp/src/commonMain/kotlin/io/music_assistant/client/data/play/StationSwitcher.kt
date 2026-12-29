package io.music_assistant.client.data.play

import co.touchlab.kermit.Logger
import io.music_assistant.client.data.model.client.MediaType
import io.music_assistant.client.data.model.client.PlayerData
import io.music_assistant.client.data.model.client.QueueOption
import io.music_assistant.client.data.model.client.items.AppMediaItem
import io.music_assistant.client.data.model.client.items.isAiRadioShow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Next and Previous while a radio station plays: the next or previous favorite station by name,
 * as on a car radio. A stream has no next song. The station replaces the queue, as a tap on it does:
 * the server goes on to the next item when a station sends no sound, and that must not be old music.
 */
class StationSwitcher(
    private val scope: CoroutineScope,
    /** The favorite stations, or null when the server did not answer. */
    private val load: suspend () -> List<AppMediaItem>?,
    private val play: (PlayRequest) -> Unit,
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {
    private val log = Logger.withTag("Session.Stations")
    private val mutex = Mutex()
    private var stations: List<AppMediaItem> = emptyList()
    private var asked: TimeMark? = null

    /**
     * The last switch of a queue. Until [to] plays, the next press goes on from it: the server may still
     * show the first station, or for a moment one of those passed on the way (all in [passed]).
     */
    private data class Switch(val queueId: String, val passed: Set<String>, val to: AppMediaItem, val at: TimeMark)

    private var last: Switch? = null

    fun handles(data: PlayerData): Boolean {
        val track = data.queueInfo?.currentItem?.track ?: return false
        return track.mediaType == MediaType.RADIO && (track as? AppMediaItem)?.isAiRadioShow != true
    }

    /** Loads the stations while one plays, so that a press answers at once, also without a network. */
    fun prepare() {
        scope.launch { mutex.withLock { refresh() } }
    }

    /** Switches to the next or previous station; [otherwise] when there are no favorite stations. */
    fun switch(data: PlayerData, forward: Boolean, otherwise: () -> Unit) {
        val queueId = data.queueInfo?.id ?: return otherwise()
        val current = data.queueInfo?.currentItem?.track ?: return otherwise()
        scope.launch {
            mutex.withLock {
                refresh()
                val from = current.uri ?: current.displayName
                val pending = last?.takeIf {
                    it.queueId == queueId && from in it.passed && it.at.elapsedNow() < SWITCH_TIME
                }
                val name = pending?.to?.displayName ?: current.displayName
                val uri = pending?.to?.uri ?: current.uri
                val station = neighbour(stations, uri, name, forward)
                val media = station?.uri
                if (media == null) {
                    if (stations.isEmpty()) otherwise()
                } else {
                    log.i { "Station $name -> ${station.displayName}" }
                    val passed = pending?.let { it.passed + listOfNotNull(it.to.uri) }.orEmpty() + from
                    last = Switch(queueId, passed, station, timeSource.markNow())
                    play(PlayRequest(queueId, listOf(media), QueueOption.REPLACE, name = station.displayName))
                }
            }
        }
    }

    private suspend fun refresh() {
        if (asked?.let { it.elapsedNow() < (if (stations.isEmpty()) RETRY_TIME else KEEP_TIME) } == true) return
        asked = timeSource.markNow()
        load()?.let { loaded -> stations = loaded.sortedBy { it.displayName.lowercase() } }
    }

    private companion object {
        /** How long the stations are kept before they are asked for again. */
        val KEEP_TIME = 10.minutes
        val RETRY_TIME = 10.seconds

        /** Long enough for a station that does not start to be passed over. */
        val SWITCH_TIME = 1.minutes
    }
}

/** The station after (or before) the one playing, round the end; null if there is no other one. */
internal fun neighbour(
    stations: List<AppMediaItem>,
    uri: String?,
    name: String,
    forward: Boolean,
): AppMediaItem? {
    val index = stations.indexOfFirst { uri != null && it.uri == uri }
        .takeIf { it >= 0 } ?: stations.indexOfFirst { it.displayName.equals(name, ignoreCase = true) }
    if (index < 0) return if (forward) stations.firstOrNull() else stations.lastOrNull()
    if (stations.size < 2) return null
    return stations[(index + if (forward) 1 else -1).mod(stations.size)]
}
