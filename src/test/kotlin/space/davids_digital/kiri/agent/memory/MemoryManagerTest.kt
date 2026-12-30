package space.davids_digital.kiri.agent.memory

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import space.davids_digital.kiri.agent.tool.AgentToolParameterMapper
import space.davids_digital.kiri.llm.ChatCompletionRequest.Tools.Function.ParameterValue.StringValue
import space.davids_digital.kiri.service.MemoryService

class MemoryManagerTest {
    private val memoryService = mock(MemoryService::class.java)
    private val manager = MemoryManager(memoryService, MemoryRenderer(memoryService))

    @Test
    fun `agent has to choose the importance from a fixed list`() {
        val schema = AgentToolParameterMapper().map(manager::memorize)
        val importance = schema.properties.getValue("importance") as StringValue
        assertEquals(listOf("HIGH", "NORMAL", "LOW"), importance.enum)
        assertTrue("importance" in schema.required)
    }
}
