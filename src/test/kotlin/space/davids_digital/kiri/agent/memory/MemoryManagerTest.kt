package space.davids_digital.kiri.agent.memory

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import space.davids_digital.kiri.agent.tool.AgentToolParameterMapper
import space.davids_digital.kiri.llm.ChatCompletionRequest.Tools.Function.ParameterValue.StringValue
import space.davids_digital.kiri.model.MemoryImportance
import space.davids_digital.kiri.service.MemoryService

class MemoryManagerTest {
    private val memoryService = mock(MemoryService::class.java)
    private val manager = MemoryManager(memoryService)

    @Test
    fun `trivial memories are not stored`() = runBlocking {
        val result = manager.memorize(listOf("slides"), "Asked for a slide, done", MemoryImportance.TRIVIAL)
        assertEquals("Not stored: trivial", result)
        verifyNoInteractions(memoryService)
    }

    @Test
    fun `agent has to choose the importance from a fixed list`() {
        val schema = AgentToolParameterMapper().map(manager::memorize)
        val importance = schema.properties.getValue("importance") as StringValue
        assertEquals(listOf("IMPORTANT", "NORMAL", "TRIVIAL"), importance.enum)
        assertTrue("importance" in schema.required)
    }
}
