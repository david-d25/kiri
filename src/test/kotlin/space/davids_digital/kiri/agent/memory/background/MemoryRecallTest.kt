package space.davids_digital.kiri.agent.memory.background

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import space.davids_digital.kiri.llm.ChatCompletionRequest
import space.davids_digital.kiri.llm.ChatCompletionResponse
import space.davids_digital.kiri.llm.ChatCompletionToolUse
import space.davids_digital.kiri.llm.ChatCompletionToolUse.Input
import space.davids_digital.kiri.model.ChatCompletionModel
import space.davids_digital.kiri.model.ExternalServiceGatewayStatus
import space.davids_digital.kiri.model.MemoryPoint
import space.davids_digital.kiri.model.ScoredMemoryPoint
import space.davids_digital.kiri.service.ChatCompletionService
import space.davids_digital.kiri.service.ChatCompletionServiceRegistry
import space.davids_digital.kiri.service.MemoryService
import space.davids_digital.kiri.testutil.FakeSettings
import java.time.ZonedDateTime
import java.util.UUID

class MemoryRecallTest {
    private val memoryService = mock(MemoryService::class.java)
    private val model = FakeModel()
    private val settings = FakeSettings()
    private val recall =
        MemoryRecall(memoryService, ChatCompletionServiceRegistry(listOf(model)), MemoryAgentPrompts(settings), settings)

    private val cat = memory("Tom is a cat")
    private val dog = memory("Rex is a dog")
    private val trip = memory("The trip is in May")

    @Test
    fun `picks memories by their numbers, ignoring the ones that don't exist`(): Unit = runBlocking {
        model.answers += array(array(text("Tom"), text("cat")), text("trip"))
        model.answers += array(Input.Number(2.0), Input.Number(9.0), Input.Number(1.0))
        found(listOf("Tom", "cat"), cat, dog)
        found(listOf("trip"), trip)

        val result = recall.recall("", "news")

        assertEquals(listOf(listOf("Tom", "cat"), listOf("trip")), result.queries)
        assertEquals(listOf(cat, trip, dog), result.candidates)
        assertEquals(listOf(trip, cat), result.picked)
    }

    @Test
    fun `adds associated memories to the candidates`(): Unit = runBlocking {
        model.answers += array(text("Tom"))
        model.answers += array(Input.Number(2.0))
        found(listOf("Tom"), cat)
        `when`(memoryService.findAssociated(listOf(cat), 6)).thenReturn(listOf(trip))

        assertEquals(listOf(trip), recall.recall("", "news").picked)
    }

    @Test
    fun `asks the model only once if there is nothing to look up`(): Unit = runBlocking {
        model.answers += array()

        val result = recall.recall("", "news")

        assertEquals(emptyList<MemoryPoint>(), result.picked)
        assertEquals(1, model.requests.size)
    }

    @Test
    fun `does not offer known memories`(): Unit = runBlocking {
        model.answers += array(text("Tom"))
        model.answers += array(Input.Number(1.0))
        found(listOf("Tom"), cat, dog)

        assertEquals(listOf(dog), recall.recall("", "news", isKnown = { it == cat }).picked)
    }

    @Test
    fun `context and news go to the model separately, with the built-in prompts`(): Unit = runBlocking {
        model.answers += array()
        recall.recall("earlier", "just now")

        val request = model.requests.single()
        val text = (request.messages.single().content.single() as ChatCompletionRequest.Message.ContentItem.Text).text
        assertTrue("<context>\nearlier\n</context>" in text && "<new>\njust now\n</new>" in text)
        assertTrue("Call `search` once" in request.instructions)
        assertFalse(request.reasoning.enabled)
    }

    private fun found(terms: List<String>, vararg points: MemoryPoint) {
        runBlocking {
            `when`(memoryService.search(terms, 6)).thenReturn(
                MemoryService.SearchResult(points.map { ScoredMemoryPoint(it, 1.0) }, literal = false)
            )
        }
    }

    private fun memory(text: String) = MemoryPoint(UUID.randomUUID(), text, ZonedDateTime.now())
    private fun text(value: String) = Input.Text(value)
    private fun array(vararg items: Input) = Input.Array(items.toList())

    /** Answers with the given arguments of the only tool. */
    private class FakeModel : ChatCompletionService {
        val answers = ArrayDeque<Input>()
        val requests = mutableListOf<ChatCompletionRequest>()

        override val serviceHandle = "anthropic"
        override suspend fun getModels() = emptyList<ChatCompletionModel>()
        override suspend fun getStatus() = ExternalServiceGatewayStatus.READY
        override suspend fun request(request: ChatCompletionRequest): ChatCompletionResponse {
            requests += request
            val function = request.tools.functions.single()
            val input = Input.Object(mapOf(function.parameters!!.properties.keys.single() to answers.removeFirst()))
            return ChatCompletionResponse(
                content = listOf(
                    ChatCompletionResponse.ContentItem.ToolUse(ChatCompletionToolUse("id", function.name, input))
                ),
                id = "id",
                stopReason = null,
                usage = ChatCompletionResponse.Usage(0, 0),
            )
        }
    }
}
