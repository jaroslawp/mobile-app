package io.music_assistant.client.data.factory

import io.music_assistant.client.api.ServiceClient
import io.music_assistant.client.data.model.client.MediaType
import io.music_assistant.client.data.model.client.Player
import io.music_assistant.client.data.model.client.PlayerMedia
import io.music_assistant.client.data.model.client.PlayerSource
import io.music_assistant.client.data.model.client.PlayerType
import io.music_assistant.client.data.model.client.SongTiming
import io.music_assistant.client.data.model.server.PlayerFeature
import io.music_assistant.client.data.model.server.PlayerState
import io.music_assistant.client.data.model.server.ServerPlayer
import io.music_assistant.client.data.model.server.ServerPlayerMedia

/**
 * Maps server-side [ServerPlayer] DTOs (and their nested [ServerPlayerMedia])
 * to client-side [Player] / [PlayerMedia] models.
 */
class PlayerFactory(
    private val apiClient: ServiceClient,
) {
    fun create(server: ServerPlayer): Player = with(server) {
        Player(
            id = playerId,
            name = displayName,
            provider = provider,
            icon = icon,
            // Unknown/new server-side player types (coerced to null by myJson) are
            // treated as regular players so they still show up and aren't mistaken
            // for a group. If the server adds a genuinely new group-like type we
            // can surface it explicitly once the mobile app learns about it.
            type = PlayerType.fromServer(type) ?: PlayerType.PLAYER,
            isListed = enabled && (hidden != true) && (hideInUi != true),
            isEnabled = enabled,
            isAvailable = available,
            needsSetup = needsSetup == true,
            canSetVolume = supportedFeatures.contains(PlayerFeature.VOLUME_SET),
            canPower = supportedFeatures.contains(PlayerFeature.POWER) && powerControl != null && powerControl != PLAYER_CONTROL_NONE,
            isPowered = powered == true,
            volumeLevel = volumeLevel,
            volumeControl = volumeControl,
            volumeMuted = volumeMuted == true,
            canMute = supportedFeatures.contains(PlayerFeature.VOLUME_MUTE) && muteControl != null && muteControl != PLAYER_CONTROL_NONE,
            queueId = activeSource ?: currentMedia?.sourceId,
            isPlaying = state == PlayerState.PLAYING,
            isAnnouncing = announcementInProgress == true,
            canGroupWith = canGroupWith,
            groupMembers = groupMembers,
            staticGroupMembers = staticGroupMembers,
            activeGroup = activeGroup,
            syncedTo = syncedTo,
            groupVolume = groupVolume,
            groupVolumeMuted = groupVolumeMuted == true,
            currentMedia = currentMedia?.let(::createPlayerMedia),
            sleepTimerExpiresAt = sleepTimerExpiresAt,
            sleepTimerMode = sleepTimerMode,
            activeSource = activeSource,
            // An entry without an id cannot be selected or matched to the active source.
            sources = sourceList.mapNotNull {
                PlayerSource(
                    id = it.id ?: return@mapNotNull null,
                    name = it.name,
                    passive = it.passive,
                    canPlayPause = it.canPlayPause,
                    canSeek = it.canSeek,
                    canNextPrevious = it.canNextPrevious,
                )
            },
            legacyIds = legacyIds,
        )
    }

    fun createList(servers: List<ServerPlayer>): List<Player> =
        servers.map { create(it) }

    private fun createPlayerMedia(server: ServerPlayerMedia): PlayerMedia = with(server) {
        val clientMediaType = MediaType.fromServer(mediaType)
        val timing = timing()
        val songTiming = timing.takeIf { clientMediaType == MediaType.RADIO }
        // Its cover is one the server found for the number, so the station's own takes its place.
        val stationName = album?.takeIf { clientMediaType == MediaType.RADIO && it.isNotBlank() && hasNumberForTitle() }
        val song = songInTitle().takeIf { clientMediaType == MediaType.RADIO }
        PlayerMedia(
            title = stationName ?: song?.title ?: title,
            artist = (song?.artist ?: artist).takeIf { stationName == null },
            album = album.takeIf { stationName == null },
            imageUrl = imageUrl?.takeIf { stationName == null }?.let(apiClient::rebaseServerImageUrl),
            // A radio stream has a duration only for a song it reports its position in.
            duration = if (clientMediaType == MediaType.RADIO) songTiming?.duration else duration,
            queueId = sourceId,
            queueItemId = queueItemId,
            mediaType = clientMediaType,
            uri = uri,
            songTiming = songTiming,
            timing = timing,
        )
    }

    /**
     * Some stations send an internal number ("9999999") where the song's title belongs. The server
     * then names no artist, or gives a number for the artist too.
     */
    private fun ServerPlayerMedia.hasNumberForTitle(): Boolean {
        val number = title?.trim().orEmpty()
        if (number.isEmpty() || !number.all(Char::isDigit)) return false
        return artist.orEmpty().trim().all(Char::isDigit)
    }

    private class Song(val artist: String?, val title: String)

    /**
     * Some stations send "ARTIST / TITLE" as the title. The server only takes "ARTIST - TITLE" apart,
     * so it names no artist. The same text on both sides (a jingle) is a title alone.
     */
    private fun ServerPlayerMedia.songInTitle(): Song? {
        if (!artist.isNullOrBlank()) return null
        val parts = title.orEmpty().split(ARTIST_TITLE_MARK, limit = 2).map(String::trim)
        if (parts.size < 2 || parts.any(String::isEmpty)) return null
        val (first, second) = parts
        return Song(artist = first.takeUnless { it.equals(second, ignoreCase = true) }, title = second)
    }

    private fun ServerPlayerMedia.timing(): SongTiming? {
        val songDuration = duration?.takeIf { it > 0 } ?: return null
        val elapsed = elapsedTime ?: return null
        val updatedAt = elapsedTimeLastUpdated ?: return null
        return SongTiming(duration = songDuration, elapsed = elapsed, updatedAt = updatedAt)
    }

    private companion object {
        const val PLAYER_CONTROL_NONE = "none"
        const val ARTIST_TITLE_MARK = " / "
    }
}
