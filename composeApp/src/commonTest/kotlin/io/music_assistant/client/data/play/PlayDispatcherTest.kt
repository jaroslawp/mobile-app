package io.music_assistant.client.data.play

import io.music_assistant.client.api.Answer
import io.music_assistant.client.api.Request
import io.music_assistant.client.data.model.client.QueueOption
import io.music_assistant.client.data.model.server.StubServiceClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class PlayDispatcherTest {
    @Test
    fun `ten different taps during a running request send two requests`() = runTest {
        val client = GatedClient()
        val dispatcher = PlayDispatcher(client, backgroundScope)

        dispatcher.play(play("0"))
        runCurrent()
        (1..9).forEach { dispatcher.play(play("$it")) }
        runCurrent()
        client.answer()
        runCurrent()
        client.answer()
        runCurrent()

        assertEquals(listOf("0", "9"), client.sentMedia)
        assertEquals(emptySet(), dispatcher.busyQueueIds.value)
    }

    @Test
    fun `a repeat of the running request is not sent`() = runTest {
        val client = GatedClient()
        val dispatcher = PlayDispatcher(client, backgroundScope)

        dispatcher.play(play("a"))
        runCurrent()
        dispatcher.play(play("a"))
        client.answer()
        runCurrent()

        assertEquals(listOf("a"), client.sentMedia)
    }

    @Test
    fun `a tap on a queue row plays its item and shows its name`() = runTest {
        val sent = mutableListOf<Request>()
        val gate = CompletableDeferred<Result<Answer>>()
        val client = object : StubServiceClient() {
            override suspend fun sendRequest(request: Request): Result<Answer> {
                sent += request
                return gate.await()
            }
        }
        val dispatcher = PlayDispatcher(client, backgroundScope)

        dispatcher.play(PlayRequest(QUEUE, emptyList(), option = null, queueItemId = "row", name = "Song"))
        runCurrent()

        assertEquals("row", sent.single().args?.get("index")?.jsonPrimitive?.content)
        assertEquals("Song", dispatcher.targets.value[QUEUE]?.name)
    }

    @Test
    fun `a failed request does not stop the next one`() = runTest {
        val client = GatedClient()
        val dispatcher = PlayDispatcher(client, backgroundScope)

        dispatcher.play(play("a"))
        dispatcher.play(play("add-b", QueueOption.ADD))
        runCurrent()
        client.answer(Result.failure(IllegalStateException("boom")))
        runCurrent()

        assertEquals(listOf("a", "add-b"), client.sentMedia)
    }

    @Test
    fun `a queue stays busy while a failed request is retried`() = runTest {
        val client = GatedClient()
        val dispatcher = PlayDispatcher(client, backgroundScope)

        dispatcher.play(play("a"))
        runCurrent()
        assertEquals(setOf(QUEUE), dispatcher.busyQueueIds.value)

        // RpcEngine.failAll answers every open request this way when the connection drops.
        client.answer(Result.failure(IllegalStateException("connection lost")))
        runCurrent()
        assertEquals(setOf(QUEUE), dispatcher.busyQueueIds.value)

        advanceTimeBy(PlayDispatcher.OUTAGE_RETRY_PAUSE_MS + 1)
        client.answer()
        runCurrent()
        assertEquals(listOf("a", "a"), client.sentMedia)
        assertEquals(emptySet(), dispatcher.busyQueueIds.value)
    }

    @Test
    fun `a quick refusal is asked again`() = runTest {
        val client = GatedClient()
        val dispatcher = PlayDispatcher(client, backgroundScope, resolveName = { "Station" })

        dispatcher.play(play("a"))
        runCurrent()
        repeat(PlayDispatcher.MAX_ATTEMPTS) {
            client.answer(refusal())
            runCurrent()
            advanceTimeBy(PlayDispatcher.REFUSAL_RETRY_PAUSE_MS + 1)
        }

        assertEquals(List(PlayDispatcher.MAX_ATTEMPTS) { "a" }, client.sentMedia)
        assertEquals(emptySet(), dispatcher.busyQueueIds.value)
        assertEquals(true, dispatcher.targets.value[QUEUE]?.failed)
    }

    @Test
    fun `a failure is told for a moment while the previous item plays on`() = runTest {
        val client = GatedClient()
        val dispatcher = PlayDispatcher(client, backgroundScope, timeSource = testScheduler.timeSource)

        // An item without a name says that it is being started as well.
        dispatcher.play(play("a"))
        assertEquals("", dispatcher.targets.value[QUEUE]?.name)
        runCurrent()
        advanceTimeBy(PlayDispatcher.QUICK_REFUSAL_MS + 1)
        client.answer(refusal())
        runCurrent()
        assertEquals(true, dispatcher.targets.value[QUEUE]?.isShown(playing = true))

        advanceTimeBy(PlayDispatcher.FAILURE_NOTICE_MS + 1)
        assertEquals(false, dispatcher.targets.value[QUEUE]?.isShown(playing = true))
        assertEquals(true, dispatcher.targets.value[QUEUE]?.isShown(playing = false))
    }

    @Test
    fun `a refusal after a long wait is final and Play asks again`() = runTest {
        val client = GatedClient()
        val dispatcher = PlayDispatcher(
            client,
            backgroundScope,
            resolveName = { "Station" },
            timeSource = testScheduler.timeSource,
        )

        dispatcher.play(play("a"))
        runCurrent()
        advanceTimeBy(PlayDispatcher.QUICK_REFUSAL_MS + 1)
        client.answer(refusal())
        advanceTimeBy(PlayDispatcher.READY_WAIT_MS)
        assertEquals(listOf("a"), client.sentMedia)
        assertEquals(true, dispatcher.targets.value[QUEUE]?.failed)

        dispatcher.playPressed(QUEUE, PLAYER, "Other")
        runCurrent()
        assertEquals(listOf("a", "a"), client.sentMedia)
        assertEquals(false, dispatcher.targets.value[QUEUE]?.failed)
    }

    @Test
    fun `no answer is not followed by a second copy`() = runTest {
        val client = GatedClient()
        val dispatcher = PlayDispatcher(client, backgroundScope, resolveName = { "Station" })

        dispatcher.play(play("a"))
        runCurrent()
        advanceTimeBy(PlayDispatcher.ANSWER_TIMEOUT_MS * 3)

        assertEquals(listOf("a"), client.sentMedia)
        assertEquals(true, dispatcher.targets.value[QUEUE]?.failed)
    }

    @Test
    fun `Play pressed again and again sends one request`() = runTest {
        val client = GatedClient()
        val dispatcher = PlayDispatcher(client, backgroundScope)

        repeat(5) { dispatcher.playPressed(QUEUE, PLAYER, "Station") }
        runCurrent()
        repeat(5) { dispatcher.playPressed(QUEUE, PLAYER, "Station") }
        runCurrent()

        assertEquals(listOf("players/cmd/play"), client.sentCommands)
        assertEquals("Station", dispatcher.targets.value[QUEUE]?.name)
        client.answer()
        runCurrent()
        assertEquals(null, dispatcher.targets.value[QUEUE])
    }

    @Test
    fun `a player that is not registered yet uses up no attempt`() = runTest {
        val client = GatedClient()
        val dispatcher = PlayDispatcher(client, backgroundScope, timeSource = testScheduler.timeSource)

        dispatcher.playPressed(QUEUE, PLAYER, "Station")
        runCurrent()
        repeat(3) {
            client.answer(refusal(10))
            advanceTimeBy(PlayDispatcher.REFUSAL_RETRY_PAUSE_MS + 1)
        }
        client.answer()
        runCurrent()

        assertEquals(4, client.sentCommands.size)
        assertEquals(null, dispatcher.targets.value[QUEUE])
    }

    @Test
    fun `Play without a connection waits for it and says so`() = runTest {
        val client = GatedClient()
        val ready = MutableStateFlow(false)
        val dispatcher = PlayDispatcher(client, backgroundScope, isReady = ready)

        dispatcher.playPressed(QUEUE, PLAYER, "Station")
        runCurrent()
        assertEquals(true, dispatcher.targets.value[QUEUE]?.waiting)
        assertEquals(emptyList(), client.sentCommands)

        ready.value = true
        runCurrent()
        assertEquals(listOf("players/cmd/play"), client.sentCommands)
    }

    @Test
    fun `without a connection Play is given up after a while`() = runTest {
        val client = GatedClient()
        val dispatcher = PlayDispatcher(client, backgroundScope, isReady = MutableStateFlow(false))

        dispatcher.playPressed(QUEUE, PLAYER, "Station")
        advanceTimeBy(PlayDispatcher.READY_WAIT_MS + 1)

        assertEquals(emptyList(), client.sentCommands)
        assertEquals(true, dispatcher.targets.value[QUEUE]?.failed)
    }

    @Test
    fun `a newer tap ends the retries of the older one`() = runTest {
        val client = GatedClient()
        val dispatcher = PlayDispatcher(client, backgroundScope)

        dispatcher.play(play("a"))
        runCurrent()
        client.answer(Result.failure(IllegalStateException("connection lost")))
        runCurrent()
        dispatcher.play(play("b"))
        advanceTimeBy(PlayDispatcher.OUTAGE_RETRY_PAUSE_MS + 1)

        assertEquals(listOf("a", "b"), client.sentMedia)
    }

    @Test
    fun `a tap after the queue went idle starts a new request`() = runTest {
        val client = GatedClient()
        val dispatcher = PlayDispatcher(client, backgroundScope)

        dispatcher.play(play("a"))
        runCurrent()
        client.answer()
        runCurrent()
        dispatcher.play(play("a"))
        runCurrent()

        assertEquals(listOf("a", "a"), client.sentMedia)
    }

    @Test
    fun `queues do not wait for each other`() = runTest {
        val client = GatedClient()
        val dispatcher = PlayDispatcher(client, backgroundScope)

        dispatcher.play(play("a", queue = "kitchen"))
        dispatcher.play(play("b", queue = "office"))
        runCurrent()

        assertEquals(listOf("a", "b"), client.sentMedia)
        assertEquals(setOf("kitchen", "office"), dispatcher.busyQueueIds.value)
    }

    @Test
    fun `beforeSend runs with the queue id before each request leaves`() = runTest {
        val client = GatedClient()
        val prepared = mutableListOf<String>()
        val dispatcher = PlayDispatcher(client, backgroundScope) { queueId ->
            prepared += queueId
            assertEquals(prepared.size - 1, client.sentMedia.size)
        }

        dispatcher.play(play("a", queue = "kitchen"))
        runCurrent()
        client.answer()
        dispatcher.play(play("b", queue = "kitchen"))
        runCurrent()
        client.answer()
        runCurrent()

        assertEquals(listOf("kitchen", "kitchen"), prepared)
        assertEquals(listOf("a", "b"), client.sentMedia)
    }

    @Test
    fun `an audiobook request turns repeat off on its queue before play_media`() = runTest {
        val client = GatedClient()
        val dispatcher = PlayDispatcher(client, backgroundScope)

        dispatcher.play(play("library://audiobook/27", queue = "kitchen"))
        runCurrent()
        client.answer()
        runCurrent()

        assertEquals(listOf(REPEAT, PLAY_MEDIA), client.sentCommands)
        val repeat = client.sent.first().args
        assertEquals("kitchen", repeat?.get("queue_id")?.jsonPrimitive?.content)
        assertEquals("off", repeat?.get("repeat_mode")?.jsonPrimitive?.content)
    }

    @Test
    fun `an audiobook series request turns repeat off`() = runTest {
        val client = GatedClient()
        val dispatcher = PlayDispatcher(client, backgroundScope)

        dispatcher.play(play("audiobookshelf--x://collection/7"))
        runCurrent()
        client.answer()
        runCurrent()

        assertEquals(listOf(REPEAT, PLAY_MEDIA), client.sentCommands)
    }

    @Test
    fun `a music request leaves repeat alone`() = runTest {
        val client = GatedClient()
        val dispatcher = PlayDispatcher(client, backgroundScope)

        dispatcher.play(play("library://track/5"))
        dispatcher.play(play("spotify--x://album/9", QueueOption.ADD))
        runCurrent()
        client.answer()
        runCurrent()

        assertEquals(listOf(PLAY_MEDIA, PLAY_MEDIA), client.sentCommands)
    }

    @Test
    fun `a failed repeat off does not stop the audiobook request`() = runTest {
        val client = GatedClient()
        val dispatcher = PlayDispatcher(client, backgroundScope)

        dispatcher.play(play("library://audiobook/27"))
        runCurrent()
        client.answer(Result.failure(IllegalStateException("dynamic queue")))
        runCurrent()

        assertEquals(listOf(REPEAT, PLAY_MEDIA), client.sentCommands)
    }

    @Test
    fun `a pause ends the sending and pauses a request that starts anyway`() = runTest {
        val client = GatedClient()
        val paused = mutableListOf<String>()
        val dispatcher = PlayDispatcher(client, backgroundScope, pauseAgain = { paused += it })
        val refusal = refusal()

        dispatcher.play(play("a"))
        runCurrent()
        dispatcher.stop(QUEUE)
        runCurrent()
        assertEquals(emptySet(), dispatcher.busyQueueIds.value)
        client.answer(refusal)
        advanceTimeBy(PlayDispatcher.REFUSAL_RETRY_PAUSE_MS + 1)
        assertEquals(listOf("a"), client.sentMedia)

        dispatcher.play(play("b"))
        runCurrent()
        dispatcher.stop(QUEUE)
        client.answer()
        runCurrent()
        assertEquals(listOf(QUEUE), paused)
    }

    @Test
    fun `play during a running request adds nothing and takes a pause back`() = runTest {
        val client = GatedClient()
        val paused = mutableListOf<String>()
        val dispatcher = PlayDispatcher(client, backgroundScope, pauseAgain = { paused += it })

        dispatcher.play(play("a"))
        runCurrent()
        dispatcher.playPressed(QUEUE, PLAYER, "")
        dispatcher.stop(QUEUE)
        dispatcher.playPressed(QUEUE, PLAYER, "")
        client.answer()
        runCurrent()

        assertEquals(listOf("a"), client.sentMedia)
        assertEquals(emptyList(), paused)
    }

    /** Holds every request until the test answers it, oldest first. */
    private class GatedClient : StubServiceClient() {
        val sent = mutableListOf<Request>()
        private val pending = ArrayDeque<CompletableDeferred<Result<Answer>>>()

        val sentCommands: List<String>
            get() = sent.map { it.command }

        val sentMedia: List<String>
            get() = sent.map { request ->
                request.args?.get("media")?.jsonArray?.single()?.jsonPrimitive?.content.orEmpty()
            }

        override suspend fun sendRequest(request: Request): Result<Answer> {
            sent += request
            return CompletableDeferred<Result<Answer>>().also { pending.addLast(it) }.await()
        }

        fun answer(result: Result<Answer> = Result.success(emptyAnswer())) {
            pending.removeFirst().complete(result)
        }
    }

    private companion object {
        const val QUEUE = "queue"
        const val PLAYER = "player"

        fun refusal(code: Int = 2) =
            Result.success(Answer(buildJsonObject { put("error_code", JsonPrimitive(code)) }))
        const val REPEAT = "player_queues/repeat"
        const val PLAY_MEDIA = "player_queues/play_media"

        fun play(media: String, option: QueueOption = QueueOption.PLAY, queue: String = QUEUE) =
            PlayRequest(queueOrPlayerId = queue, media = listOf(media), option = option)

        fun emptyAnswer() = Answer(json = buildJsonObject { put("message_id", JsonPrimitive("fake")) })
    }
}
