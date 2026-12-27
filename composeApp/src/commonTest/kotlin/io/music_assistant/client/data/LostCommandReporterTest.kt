package io.music_assistant.client.data

import io.music_assistant.client.api.Answer
import io.music_assistant.client.api.ErrorMessageBus
import io.music_assistant.client.api.Request
import io.music_assistant.client.data.model.server.StubServiceClient
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class LostCommandReporterTest {
    private var answer: Result<Answer> = Result.failure(IllegalStateException("Not connected"))
    private var time = 0L
    private val bus = ErrorMessageBus()
    private val reporter = LostCommandReporter(
        client = object : StubServiceClient() {
            override suspend fun sendRequest(request: Request) = answer
        },
        errorBus = bus,
        now = { time },
        textOf = { "lost" },
    )

    @Test
    fun aLostCommandIsToldOncePerBurst() = runTest {
        val told = mutableListOf<String>()
        backgroundScope.launch { bus.messages.collect { told += it } }

        repeat(3) { reporter.sendRequest(Request.Queue.clear("queue")) }
        runCurrent()
        assertEquals(1, told.size)

        time += LostCommandReporter.REPEAT_MS
        reporter.sendRequest(Request.Queue.clear("queue"))
        runCurrent()
        assertEquals(2, told.size)
    }

    @Test
    fun anAnswerAndARequestWithItsOwnErrorTextAreNotTold() = runTest {
        val told = mutableListOf<String>()
        backgroundScope.launch { bus.messages.collect { told += it } }

        reporter.sendRequest(Request.Player.simpleCommand("player", "pause"))
        reporter.sendRequest(Request.Browse.atPath(null))
        answer = Result.success(Answer(JsonObject(emptyMap())))
        reporter.sendRequest(Request.Queue.clear("queue"))
        runCurrent()

        assertEquals(emptyList(), told)
    }
}
