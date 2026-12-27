package io.music_assistant.client.data

import io.music_assistant.client.data.model.client.ImageType
import io.music_assistant.client.data.model.client.PlayerData
import io.music_assistant.client.data.model.client.items.image

/**
 * Fill a null now-playing `imageUrl` from the queue's current-item track artwork. The server
 * sometimes omits the image on the player media payload while the track still carries metadata
 * images, and a cover found for a station's internal number is dropped; without this the player
 * cover, compact bar and media notification go blank even though the queue row shows art.
 */
internal fun PlayerData.withQueueArtwork(): PlayerData {
    val media = player.currentMedia ?: return this
    if (media.imageUrl != null) return this
    val currentItem = queueInfo?.currentItem ?: return this
    if (currentItem.id != media.queueItemId) return this // guard track transitions
    val url = currentItem.track.image(ImageType.THUMB)?.url ?: return this
    return copy(player = player.copy(currentMedia = media.copy(imageUrl = url)))
}
