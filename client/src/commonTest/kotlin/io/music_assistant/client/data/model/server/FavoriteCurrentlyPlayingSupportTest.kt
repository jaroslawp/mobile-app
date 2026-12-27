package io.music_assistant.client.data.model.server

import kotlin.test.Test
import kotlin.test.assertFalse

/** Pins the radio-favorite schema gate against the server's `players/add_currently_playing_to_favorites`. */
class FavoriteCurrentlyPlayingSupportTest {
    @Test
    fun unknownSchemaIsUnsupported() {
        assertFalse(supportsFavoriteCurrentlyPlaying(null))
    }

    @Test
    fun schemaBelowThresholdIsUnsupported() {
        assertFalse(supportsFavoriteCurrentlyPlaying(20))
        assertFalse(supportsFavoriteCurrentlyPlaying(26))
    }

    @Test
    fun schemaAtOrAboveThresholdIsSupported() {
        assertFalse(supportsFavoriteCurrentlyPlaying(27))
        assertFalse(supportsFavoriteCurrentlyPlaying(LOCAL_SCHEMA_VERSION))
    }
}
