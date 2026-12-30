package space.davids_digital.kiri.agent.memory.background

import org.springframework.stereotype.Component
import space.davids_digital.kiri.agent.frame.DataFrame
import space.davids_digital.kiri.agent.frame.Frame
import space.davids_digital.kiri.agent.frame.NativeWebSearchFrame
import space.davids_digital.kiri.agent.frame.ReasoningFrame
import space.davids_digital.kiri.agent.frame.ToolCallFrame
import space.davids_digital.kiri.llm.ChatCompletionToolUse.Input
import space.davids_digital.kiri.llm.ChatCompletionToolUseResult.Output

/**
 * Turns frames into plain text for the memory agent.
 */
@Component
class FrameTextRenderer {
    fun render(frames: List<Frame>): String = frames.mapNotNull(::render).joinToString("\n")

    private fun render(frame: Frame): String? = when (frame) {
        is DataFrame -> {
            val attributes = frame.attributes.entries.joinToString("") { (key, value) -> " $key=\"$value\"" }
            "<${frame.tag}$attributes>\n${contentOf(frame)}\n</${frame.tag}>"
        }
        is ToolCallFrame -> "<tool name=\"${frame.toolUse.name}\">\n" +
                "${render(frame.toolUse.input)}\n---\n${contentOf(frame)}\n</tool>"
        // The agent's thoughts and web pages tell nothing about people
        is ReasoningFrame, is NativeWebSearchFrame -> null
    }

    /**
     * What the frame brought to the agent, without the agent's own input.
     */
    fun contentOf(frame: Frame): String = when (frame) {
        is DataFrame -> frame.renderContent().joinToString("") {
            when (it) {
                is DataFrame.Text -> it.text
                is DataFrame.Image -> "[image]"
            }
        }
        is ToolCallFrame -> frame.resultProvider().output.joinToString("") {
            when (it) {
                is Output.Text -> it.text
                is Output.Image -> "[image]"
            }
        }
        is ReasoningFrame, is NativeWebSearchFrame -> ""
    }

    private fun render(input: Input): String = when (input) {
        is Input.Text -> input.text
        is Input.Number -> input.number.toString().removeSuffix(".0")
        is Input.Boolean -> input.boolean.toString()
        is Input.Array -> input.items.joinToString(", ", "[", "]", transform = ::render)
        is Input.Object -> input.items.entries.joinToString(", ") { (key, value) -> "$key: ${render(value)}" }
    }
}
