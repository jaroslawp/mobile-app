package io.music_assistant.client.services

import android.content.Context
import android.graphics.Bitmap
import coil3.BitmapImage
import coil3.ImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.withTimeoutOrNull

internal suspend fun loadCoilBitmap(
    context: Context,
    imageLoader: ImageLoader,
    url: String,
): Bitmap? = (
    (
        imageLoader.execute(
            ImageRequest.Builder(context)
                .data(url)
                .allowHardware(false)
                .memoryCachePolicy(CachePolicy.ENABLED)
                .memoryCacheKey(url)
                .build(),
        ) as? SuccessResult
        )?.image as? BitmapImage
    )?.bitmap

/**
 * Pairs each upstream [MediaNotificationData] emission with the freshest
 * available bitmap. Bitmap loading runs on its own flow keyed by `imageUrl`;
 * a URL change cancels any in-flight fetch (via `transformLatest`) and starts a
 * new one. Slow or failing artwork never blocks downstream emissions — the
 * upstream data lands immediately paired with the last-known bitmap, which is
 * dropped after [STALE_BITMAP_MS] if the new one has not arrived by then (at
 * once if the item has no picture), and a later emission brings the new one.
 * Crucially the fetch is cancelled *only* on a URL change, so frequent
 * non-artwork updates (position ticks, play/pause) never restart or starve a
 * slow load.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun Flow<MediaNotificationData>.withAsyncBitmap(
    scope: CoroutineScope,
    loadBitmap: suspend (String) -> Bitmap?,
): Flow<Pair<MediaNotificationData, Bitmap?>> {
    val bitmap = map { it.imageUrl }
        .distinctUntilChanged()
        .transformLatest { url ->
            // The previous item's picture must not stand for this one while it loads. The short
            // wait keeps a cached picture from flickering.
            if (url == null) {
                emit(null)
            } else {
                coroutineScope {
                    val loading = async { loadBitmap(url) }
                    if (withTimeoutOrNull(STALE_BITMAP_MS) { loading.join() } == null) emit(null)
                    emit(loading.await())
                }
            }
        }
        .stateIn(scope, SharingStarted.WhileSubscribed(), null)
    return combine(this, bitmap) { data, bmp -> data to bmp }
}

/** How long the previous item's picture may stay while the new one loads. */
internal const val STALE_BITMAP_MS = 500L
