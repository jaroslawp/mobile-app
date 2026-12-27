package io.music_assistant.client.data.play

import io.music_assistant.client.api.Answer
import io.music_assistant.client.api.Request
import io.music_assistant.client.data.model.server.StubServiceClient
import io.music_assistant.client.utils.myJson
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PlaySettlerTest {
    @Test
    fun aPlainPlayGoesOutAgainAtOnceWhenTheServerIsIdle() = runTest {
        assertFalse(client("idle", busy = false).playStartedAfterAll(QUEUE, plain = true))

        assertTrue(currentTime < 1_000, "waited $currentTime ms")
    }

    @Test
    fun aPlainPlayWaitsWhileTheServerIsBusyWithTheFirst() = runTest {
        var polls = 0
        val client = object : StubServiceClient() {
            override suspend fun sendRequest(request: Request): Result<Answer> {
                polls++
                return Result.success(queue(if (polls > 2) "playing" else "idle", busy = polls <= 2))
            }
        }

        assertTrue(client.playStartedAfterAll(QUEUE, plain = true))
    }

    @Test
    fun aNewItemGetsTheLongWait() = runTest {
        assertFalse(client("idle", busy = false).playStartedAfterAll(QUEUE, uri = "library://track/1"))

        assertTrue(currentTime > 30_000, "waited $currentTime ms")
    }

    private fun client(state: String, busy: Boolean) = object : StubServiceClient() {
        override suspend fun sendRequest(request: Request) = Result.success(queue(state, busy))
    }

    private fun queue(state: String, busy: Boolean) = Answer(
        json = myJson.decodeFromString<JsonObject>(
            """{"result":[{"queue_id":"$QUEUE","state":"$state",
                "extra_attributes":{"play_action_in_progress":$busy}}]}""",
        ),
    )

    private companion object {
        const val QUEUE = "queue"
    }
}
