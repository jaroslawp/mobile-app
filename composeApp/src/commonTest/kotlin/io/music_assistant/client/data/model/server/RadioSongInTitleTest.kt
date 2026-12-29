package io.music_assistant.client.data.model.server

import io.music_assistant.client.data.factory.PlayerFactory
import io.music_assistant.client.data.model.client.PlayerMedia
import io.music_assistant.client.utils.myJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** Some stations send "ARTIST / TITLE" as the title: each gets its own line. */
class RadioSongInTitleTest {
    private val playerFactory = PlayerFactory(
        object : StubServiceClient() {
            override fun rebaseServerImageUrl(rawUrl: String): String = rawUrl
        },
    )

    private fun media(mediaType: String, title: String, artist: String = ""): PlayerMedia =
        assertNotNull(
            playerFactory.create(
                myJson.decodeFromString<ServerPlayer>(
                    """{"player_id": "pl1", "current_media": {"media_type": "$mediaType", "title": "$title",""" +
                        """ "artist": "$artist", "album": "Example Radio"}}""",
                ),
            ).currentMedia,
        )

    @Test
    fun `artist and title are taken apart`() {
        val media = media("radio", "MODERN TALKING / BROTHER LOUIE")

        assertEquals("BROTHER LOUIE", media.title)
        assertEquals("MODERN TALKING", media.artist)
        assertEquals("Example Radio", media.album)
    }

    @Test
    fun `the same text twice is shown once`() {
        val media = media("radio", "EXAMPLE / Example")

        assertEquals("Example", media.title)
        assertEquals(true, media.artist.isNullOrBlank())
    }

    @Test
    fun `other titles stay whole`() {
        assertEquals("Medley A / B", media("radio", "Medley A / B", artist = "Someone").title)
        assertEquals("A / B", media("track", "A / B").title)
        assertEquals("24/7", media("radio", "24/7").title)
        assertEquals("Song / ", media("radio", "Song / ").title)
        assertNull(media("radio", "News").artist?.takeIf { it.isNotBlank() })
    }
}
