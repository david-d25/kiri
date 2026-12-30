package space.davids_digital.kiri.integration.anthropic

import com.anthropic.core.JsonValue
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.OutputConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import space.davids_digital.kiri.llm.ChatCompletionRequest.Reasoning.Effort
import space.davids_digital.kiri.llm.ChatCompletionRequest.Tools.ToolChoice
import space.davids_digital.kiri.llm.dsl.chatCompletionRequest
import space.davids_digital.kiri.orm.service.LlmUsageStatOrmService
import space.davids_digital.kiri.orm.service.SettingOrmService
import kotlin.jvm.optionals.getOrNull

class AnthropicChatCompletionServiceTest {
    private val service = AnthropicChatCompletionService(
        mock(SettingOrmService::class.java),
        mock(LlmUsageStatOrmService::class.java),
    )

    private val models56 = listOf("claude-opus-5-6", "claude-sonnet-5-6")

    @Test
    fun `5_6 models get a request without the parameters they reject`() {
        for (model in models56) for (reasoning in listOf(true, false)) {
            val params = buildParams(model, reasoning)

            assertTrue(params.temperature().isEmpty, model)
            assertTrue(params.toolChoice().get().isAuto(), model)
            assertTrue(params.thinking().get().isAdaptive(), model)
            assertFalse("thinking" in params._additionalBodyProperties(), model)
        }
    }

    @Test
    fun `5_6 models drop mismatched thinking and fall back on refusals`() {
        for (model in models56) for (reasoning in listOf(true, false)) {
            val params = buildParams(model, reasoning)

            assertEquals(
                JsonValue.from(mapOf("prefix_mismatch_behavior" to "drop_block")),
                params.thinking().get().asAdaptive()._additionalProperties()["block_binding"],
            )
            assertEquals(JsonValue.from("default"), params._additionalBodyProperties()["fallbacks"])
            assertEquals(
                listOf("thinking-binding-controls-2026-08-01,server-side-fallback-2026-07-01"),
                params._additionalHeaders().values("anthropic-beta"),
            )
        }
    }

    @Test
    fun `5_6 models take the configured effort and use low when reasoning is off`() {
        for (model in models56) {
            assertEquals(OutputConfig.Effort.HIGH, effort(buildParams(model, true, Effort.HIGH)))
            assertEquals(null, effort(buildParams(model, true, Effort.AUTO)))
            assertEquals(OutputConfig.Effort.LOW, effort(buildParams(model, false, Effort.HIGH)))
        }
    }

    @Test
    fun `Sonnet 5_5 still turns thinking off with between_tools`() {
        val params = buildParams("claude-sonnet-5-5", false)

        assertTrue(params.thinking().isEmpty)
        assertEquals(
            JsonValue.from(mapOf("type" to "between_tools")),
            params._additionalBodyProperties()["thinking"],
        )
        assertEquals(null, effort(params))
    }

    @Test
    fun `Haiku 5_5 gets no temperature and thinks only when asked to`() {
        val quick = buildParams("claude-haiku-5-5", false)
        assertTrue(quick.temperature().isEmpty)
        assertTrue(quick.thinking().get().isDisabled())

        val thinking = buildParams("claude-haiku-5-5", true)
        assertTrue(thinking.temperature().isEmpty)
        assertTrue(thinking.thinking().get().isAdaptive())
    }

    private fun effort(params: MessageCreateParams) =
        params.outputConfig().getOrNull()?.effort()?.getOrNull()

    private fun buildParams(model: String, reasoningEnabled: Boolean, effort: Effort = Effort.AUTO) =
        service.buildParams(chatCompletionRequest {
            modelHandle = "anthropic/$model"
            instructions = "Test"
            maxOutputTokens = 4096
            temperature = 1.0
            tools { choice = ToolChoice.REQUIRED }
            reasoning {
                enabled = reasoningEnabled
                maxTokens = 2048
                this.effort = effort
            }
            userMessage { text("Hi") }
        })
}
