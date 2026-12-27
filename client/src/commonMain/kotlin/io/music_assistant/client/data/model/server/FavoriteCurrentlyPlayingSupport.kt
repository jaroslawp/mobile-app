package io.music_assistant.client.data.model.server

/**
 * First server API schema with `players/add_currently_playing_to_favorites` is 27. Local patch: never.
 * The server looks the song up in its music sources; with local files only it nearly always refuses.
 */
const val FAVORITE_CURRENTLY_PLAYING_MIN_SCHEMA = Int.MAX_VALUE

fun supportsFavoriteCurrentlyPlaying(schemaVersion: Int?): Boolean =
    schemaVersion != null && schemaVersion >= FAVORITE_CURRENTLY_PLAYING_MIN_SCHEMA
