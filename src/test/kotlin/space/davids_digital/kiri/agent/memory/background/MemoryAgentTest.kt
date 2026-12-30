package space.davids_digital.kiri.agent.memory.background

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import space.davids_digital.kiri.agent.engine.lifecycle.EngineLifecycleHookExecutor
import space.davids_digital.kiri.agent.frame.DataFrame
import space.davids_digital.kiri.agent.frame.FrameBuffer
import space.davids_digital.kiri.agent.frame.ToolCallFrame
import space.davids_digital.kiri.agent.frame.dsl.dataFrameContent
import space.davids_digital.kiri.agent.memory.MemoryRenderer
import space.davids_digital.kiri.llm.ChatCompletionToolUse
import space.davids_digital.kiri.model.MemoryPoint
import space.davids_digital.kiri.service.ChatCompletionServiceRegistry
import space.davids_digital.kiri.service.MemoryService
import space.davids_digital.kiri.testutil.FakeSettings
import java.time.ZonedDateTime
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

class MemoryAgentTest {
    private val settings = FakeSettings(ENABLED to true, MAX_WAIT to 2000L)
    private val prompts = MemoryAgentPrompts(settings)
    private val frames = FrameBuffer()
    private val recall = FakeRecall()
    private val agent = MemoryAgent(
        frames, FrameTextRenderer(), MemoryRenderer(mock(MemoryService::class.java)), recall, prompts, settings,
    )
    private val hooks = EngineLifecycleHookExecutor()

    private val cat = memory("Tom is a cat")
    private val dog = memory("Rex is a dog")

    @Test
    fun `does nothing when the feature is off`(): Unit = runBlocking {
        settings.values[ENABLED] = false
        recall.memories = listOf(cat)
        addToolCall("chat_read", LONG_TEXT)

        tick()

        assertEquals(emptyList<String>(), recall.news)
        assertEquals(1, frames.size)
        assertNull(agent.getAdditionalInstructions())
    }

    @Test
    fun `tells the main agent about itself when the feature is on`() {
        assertEquals(prompts.builtIn.core, agent.getAdditionalInstructions())
    }

    @Test
    fun `shows memories before the agent reacts to something new`(): Unit = runBlocking {
        recall.memories = listOf(cat)
        recall.duration = 100.milliseconds
        addToolCall("chat_read", LONG_TEXT)

        tick()

        assertEquals(1, recall.news.size)
        assertTrue(LONG_TEXT in recall.news.single())
        assertEquals(listOf("Tom is a cat"), shownMemories())
    }

    @Test
    fun `main agent does not wait longer than allowed, late memories come with the next tick`(): Unit = runBlocking {
        settings.values[MAX_WAIT] = 50L
        recall.memories = listOf(cat)
        recall.duration = 400.milliseconds
        addToolCall("chat_read", LONG_TEXT)

        assertTrue(measureTime { tick() } < 350.milliseconds)
        assertEquals(emptyList<String>(), shownMemories())

        delay(500)
        tick()
        assertEquals(listOf("Tom is a cat"), shownMemories())
    }

    @Test
    fun `looks at every frame once and passes the earlier ones as a context`(): Unit = runBlocking {
        addToolCall("chat_read", LONG_TEXT)
        tick()
        tick()
        addToolCall("chat_read", "another long message to look at")
        tick()

        assertEquals(2, recall.news.size)
        assertFalse(LONG_TEXT in recall.news[1])
        assertTrue(LONG_TEXT in recall.contexts[1])
    }

    @Test
    fun `short confirmations, service frames and memories themselves do not start recalling`(): Unit = runBlocking {
        addToolCall("chat_send", "sent")
        addToolCall("memory_query", LONG_TEXT)
        addData("current_time", LONG_TEXT)

        tick()

        assertEquals(emptyList<String>(), recall.news)
    }

    @Test
    fun `does not repeat memories that are still in the buffer`(): Unit = runBlocking {
        recall.memories = listOf(cat)
        addToolCall("chat_read", LONG_TEXT)
        tick()
        recall.memories = listOf(cat, dog)
        addToolCall("chat_read", "another long message to look at")
        tick()

        assertEquals(listOf("Tom is a cat", "Rex is a dog"), shownMemories())
    }

    @Test
    fun `failure to recall does not affect the main agent`(): Unit = runBlocking {
        recall.failure = IllegalStateException("no connection")
        addToolCall("chat_read", LONG_TEXT)

        tick()

        assertEquals(1, recall.news.size)
        assertEquals(1, frames.size)
    }

    @Test
    fun `notifications are recalled in parallel, without waiting for a tick`(): Unit = runBlocking {
        MemoryAgent::class.java.getDeclaredMethod("init").apply { isAccessible = true }.invoke(agent)
        recall.memories = listOf(cat)
        addData("notification", LONG_TEXT)
        delay(300)

        assertEquals(1, recall.news.size)
        assertEquals(emptyList<String>(), shownMemories(), "must not appear while the model may be responding")
        assertTrue(measureTime { tick() } < 1.seconds)
        assertEquals(listOf("Tom is a cat"), shownMemories())
    }

    private suspend fun tick() = hooks.executeBeforeTick(listOf(agent), frames)

    private fun shownMemories() = frames.filterIsInstance<DataFrame>().filter { it.tag == "memories" }
        .flatMap { frame -> (frame.renderContent().single() as DataFrame.Text).text.lines() }
        .filter { it.isNotBlank() && !it.startsWith("[id=") }

    private fun addToolCall(name: String, result: String) = frames.addToolCall {
        toolUse = ChatCompletionToolUse("id", name, ChatCompletionToolUse.Input.Object(emptyMap()))
        resultProvider = { ToolCallFrame.formatResult("id", name, result) }
    }

    private fun addData(tag: String, text: String) = frames.addStatic {
        this.tag = tag
        content = dataFrameContent { text(text) }
    }

    private fun memory(text: String) = MemoryPoint(UUID.randomUUID(), text, ZonedDateTime.now())

    private inner class FakeRecall : MemoryRecall(
        mock(MemoryService::class.java), ChatCompletionServiceRegistry(emptyList()), prompts, settings,
    ) {
        var memories = emptyList<MemoryPoint>()
        var duration = Duration.ZERO
        var failure: Exception? = null
        val contexts = mutableListOf<String>()
        val news = mutableListOf<String>()

        override suspend fun recall(context: String, news: String, isKnown: (MemoryPoint) -> Boolean): Result {
            contexts += context
            this.news += news
            delay(duration)
            failure?.let { throw it }
            val candidates = memories.filterNot(isKnown)
            return Result(emptyList(), candidates, candidates)
        }
    }

    private companion object {
        const val ENABLED = "agent.memoryAgent.enabled"
        const val MAX_WAIT = "agent.memoryAgent.maxWaitMs"
        const val LONG_TEXT = "a message long enough to be interesting"
    }
}
