package io.music_assistant.client.data.play

import io.music_assistant.client.data.model.client.PlayerData
import io.music_assistant.client.data.model.client.PlayerDataFixtures
import io.music_assistant.client.data.model.client.PlayerDataFixtures.toQueue
import io.music_assistant.client.data.model.client.QueueOption
import io.music_assistant.client.data.model.client.QueueTrack
import io.music_assistant.client.data.model.client.items.AppMediaItem
import io.music_assistant.client.data.model.client.items.PlayableItem
import io.music_assistant.client.data.model.client.testRadio
import io.music_assistant.client.data.model.client.testTrack
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

@OptIn(ExperimentalCoroutinesApi::class)
class StationSwitcherTest {
    private val nostalgie = station("NOSTALGIE")
    private val lac = station("Radio Lac")
    private val zet = station("Radio Zet")
    private var favorites: List<AppMediaItem>? = listOf(zet, nostalgie, lac)
    private val played = mutableListOf<String>()
    private var plain = 0

    private fun station(name: String) = testRadio().copy(name = name, uri = "library://radio/$name")

    private fun playing(item: PlayableItem): PlayerData =
        PlayerDataFixtures.playerData(
            listOf(
                QueueTrack("item", item, true, null, "test"),
            ).toQueue().let { it.copy(info = it.info.copy(id = "queue")) },
        )

    private fun TestScope.switcher() =
        StationSwitcher(
            backgroundScope,
            { favorites },
            { played += it.media.single().substringAfterLast('/') },
            testTimeSource,
        )

    private fun TestScope.press(switcher: StationSwitcher, data: PlayerData, forward: Boolean = true) {
        switcher.switch(data, forward) { plain++ }
        runCurrent()
    }

    @Test
    fun `the station replaces the queue`() = runTest {
        val options = mutableListOf<QueueOption?>()
        val switcher = StationSwitcher(backgroundScope, { favorites }, { options += it.option }, testTimeSource)
        press(switcher, playing(nostalgie))

        assertEquals(listOf<QueueOption?>(QueueOption.REPLACE), options)
    }

    @Test
    fun `next and previous go through the favorites by name and round the end`() = runTest {
        val switcher = switcher()
        press(switcher, playing(nostalgie))
        press(switcher, playing(lac))
        press(switcher, playing(zet))
        press(switcher, playing(nostalgie), forward = false)

        assertEquals(listOf("Radio Lac", "Radio Zet", "NOSTALGIE", "Radio Zet"), played)
        assertEquals(0, plain)
    }

    @Test
    fun `quick presses go on from the station that is starting`() = runTest {
        val switcher = switcher()
        val data = playing(nostalgie)
        press(switcher, data)
        press(switcher, data)
        press(switcher, data, forward = false)
        assertEquals(listOf("Radio Lac", "Radio Zet", "Radio Lac"), played)

        advanceTimeBy(2.minutes)
        press(switcher, data)
        assertEquals("Radio Lac", played.last())
    }

    @Test
    fun `a station passed on the way that shows up late does not count`() = runTest {
        val switcher = switcher()
        press(switcher, playing(nostalgie))
        press(switcher, playing(nostalgie))
        press(switcher, playing(lac))
        press(switcher, playing(nostalgie), forward = false)
        assertEquals(listOf("Radio Lac", "Radio Zet", "NOSTALGIE", "Radio Zet"), played)
    }

    @Test
    fun `a station that is no favorite is left for the first or the last one`() = runTest {
        press(switcher(), playing(station("Other")))
        press(switcher(), playing(station("Other")), forward = false)
        assertEquals(listOf("NOSTALGIE", "Radio Zet"), played)
    }

    @Test
    fun `without favorites the button does what it did and with one station nothing`() = runTest {
        favorites = null
        press(switcher(), playing(nostalgie))
        assertEquals(1, plain)

        favorites = listOf(nostalgie)
        press(switcher(), playing(nostalgie))
        assertEquals(1, plain)
        assertTrue(played.isEmpty())
    }

    @Test
    fun `the stations loaded before are used when the server does not answer`() = runTest {
        val switcher = switcher()
        switcher.prepare()
        runCurrent()
        favorites = null
        advanceTimeBy(20.minutes)
        press(switcher, playing(nostalgie))
        assertEquals(listOf("Radio Lac"), played)
    }

    @Test
    fun `only radio stations are handled`() = runTest {
        assertTrue(switcher().handles(playing(nostalgie)))
        assertFalse(switcher().handles(playing(testTrack())))
    }
}
