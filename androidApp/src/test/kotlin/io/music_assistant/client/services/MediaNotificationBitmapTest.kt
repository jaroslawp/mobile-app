package io.music_assistant.client.services

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.music_assistant.client.data.model.client.PlayerDataFixtures
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertNull
import kotlin.test.assertSame

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class MediaNotificationBitmapTest {
    private val first = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
    private val second = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)

    @Test
    fun `the picture of the previous item goes when the next one has none or loads slowly`() = runTest {
        val slow = CompletableDeferred<Bitmap?>()
        val items = MutableStateFlow(item("first"))
        var shown: Bitmap? = null
        backgroundScope.launch {
            items.withAsyncBitmap(backgroundScope) { if (it == "slow") slow.await() else first }
                .collect { (_, bitmap) -> shown = bitmap }
        }
        runCurrent()
        assertSame(first, shown)

        items.value = item(null)
        runCurrent()
        assertNull(shown)

        items.value = item("first")
        runCurrent()
        items.value = item("slow")
        runCurrent()
        assertSame(first, shown, "a short wait keeps a cached picture from flickering")
        advanceTimeBy(STALE_BITMAP_MS + 1)
        assertNull(shown)

        slow.complete(second)
        runCurrent()
        assertSame(second, shown)
    }

    private fun item(imageUrl: String?) = MediaNotificationData.from(
        PlayerDataFixtures.playerData(),
        multiplePlayers = false,
        canEditLibrary = false,
        effectiveElapsedSec = null,
    ).copy(imageUrl = imageUrl)
}
