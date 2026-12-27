package io.music_assistant.client.data.model.server

import io.music_assistant.client.data.factory.PlayerFactory
import io.music_assistant.client.data.model.client.PlayerMedia
import io.music_assistant.client.utils.myJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** Some stations send an internal number instead of the song: the station itself is shown then. */
class RadioNumberTitleTest {
    private val playerFactory = PlayerFactory(
        object : StubServiceClient() {
            override fun rebaseServerImageUrl(rawUrl: String): String = rawUrl
        },
    )

    private fun media(mediaType: String, title: String, artist: String = "", album: String = "NOSTALGIE"): PlayerMedia =
        assertNotNull(
            playerFactory.create(
                myJson.decodeFromString<ServerPlayer>(
                    """{"player_id": "pl1", "current_media": {"media_type": "$mediaType", "title": "$title",""" +
                        """ "artist": "$artist", "album": "$album", "image_url": "http://server/found.jpg"}}""",
                ),
            ).currentMedia,
        )

    @Test
    fun `a number without an artist gives way to the station and its own picture`() {
        val media = media("radio", "1984")

        assertEquals("NOSTALGIE", media.title)
        assertNull(media.album)
        assertNull(media.imageUrl)
    }

    @Test
    fun `a number repeated as the artist gives way too`() {
        val media = media("radio", "6012", artist = "6012")

        assertEquals("NOSTALGIE", media.title)
        assertNull(media.artist)
    }

    @Test
    fun `two different numbers give way too`() {
        val media = media("radio", "20140", artist = "22195")

        assertEquals("NOSTALGIE", media.title)
        assertNull(media.artist)
        assertNull(media.imageUrl)
    }

    @Test
    fun `real songs and tracks named by a number stay`() {
        val song = media("radio", "1984", artist = "David Bowie")
        assertEquals("1984", song.title)
        assertNotNull(song.imageUrl)
        assertEquals("99 Luftballons", media("radio", "99 Luftballons").title)
        assertEquals("1984", media("track", "1984").title)
        assertNotNull(media("track", "1984").imageUrl)
        assertEquals("1984", media("radio", "1984", album = "").title)
    }
}
