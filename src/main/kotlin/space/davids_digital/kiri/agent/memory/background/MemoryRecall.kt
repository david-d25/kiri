package space.davids_digital.kiri.agent.memory.background

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import space.davids_digital.kiri.llm.ChatCompletionRequest.Tools.Function.ParameterValue
import space.davids_digital.kiri.llm.ChatCompletionRequest.Tools.Function.ParameterValue.ArrayValue
import space.davids_digital.kiri.llm.ChatCompletionRequest.Tools.Function.ParameterValue.NumberValue
import space.davids_digital.kiri.llm.ChatCompletionRequest.Tools.Function.ParameterValue.ObjectValue
import space.davids_digital.kiri.llm.ChatCompletionRequest.Tools.Function.ParameterValue.StringValue
import space.davids_digital.kiri.llm.ChatCompletionRequest.Tools.ToolChoice
import space.davids_digital.kiri.llm.ChatCompletionResponse
import space.davids_digital.kiri.llm.ChatCompletionToolUse.Input
import space.davids_digital.kiri.llm.dsl.chatCompletionRequest
import space.davids_digital.kiri.model.MemoryPoint
import space.davids_digital.kiri.orm.service.SettingOrmService
import space.davids_digital.kiri.service.ChatCompletionServiceRegistry
import space.davids_digital.kiri.service.MemoryService
import java.time.format.DateTimeFormatter

/**
 * Finds memories useful for reacting to a text: a small model writes queries, the search finds candidates, and the
 * same model picks the ones worth reminding of. Knows nothing about where the text comes from.
 */
@Component
class MemoryRecall(
    private val memoryService: MemoryService,
    private val chatCompletionServices: ChatCompletionServiceRegistry,
    private val prompts: MemoryAgentPrompts,
    settings: SettingOrmService,
) {
    /**
     * @property queries what the model decided to look up
     * @property candidates everything the search found
     * @property picked the final choice, the most useful first
     */
    data class Result(
        val queries: List<List<String>>,
        val candidates: List<MemoryPoint>,
        val picked: List<MemoryPoint>,
    )

    companion object {
        const val DEFAULT_MODEL = "anthropic/claude-haiku-5-5"
        private const val MAX_QUERIES = 4
        private const val MAX_KEYS = 3
        private const val MAX_PICKED = 3
        private const val RESULTS_PER_QUERY = 6

        /** How many of the found memories to take the next associative step from, and how many it can bring. */
        private const val ASSOCIATION_SOURCES = 3
        private const val ASSOCIATION_RESULTS = 6

        private const val MAX_CONTEXT_LENGTH = 6_000
        private const val MAX_NEWS_LENGTH = 12_000
        private const val MAX_OUTPUT_TOKENS = 500L
        private val DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy")
    }

    private val log = LoggerFactory.getLogger(javaClass)

    private val modelHandle by settings.declareString("agent.memoryAgent.modelHandle", DEFAULT_MODEL)

    /**
     * @param context what the agent already knows
     * @param news what has just appeared
     * @param isKnown tells if the agent already has the memory at hand
     */
    suspend fun recall(context: String, news: String, isKnown: (MemoryPoint) -> Boolean = { false }): Result {
        val situation = buildString {
            if (context.isNotBlank()) appendLine("<context>\n${context.takeLast(MAX_CONTEXT_LENGTH)}\n</context>")
            append("<new>\n${news.takeLast(MAX_NEWS_LENGTH)}\n</new>")
        }
        val queries = writeQueries(situation)
        if (queries.isEmpty()) return Result(queries, emptyList(), emptyList())
        val candidates = withContext(Dispatchers.IO) { search(queries) }.filterNot(isKnown)
        if (candidates.isEmpty()) return Result(queries, emptyList(), emptyList())
        return Result(queries, candidates, pick(situation, candidates))
    }

    private suspend fun writeQueries(situation: String): List<List<String>> {
        val input = callTool(
            instructions = prompts.queries,
            text = situation,
            toolName = "search",
            parameterName = "queries",
            parameter = ArrayValue("0 to $MAX_QUERIES queries", ArrayValue("1 to $MAX_KEYS keys", StringValue(null, null))),
        )
        return input
            .map { query ->
                // A single key without a list around it is still a clear query
                val keys = if (query is Input.Array) query.items else listOf(query)
                keys.filterIsInstance<Input.Text>().map { it.text.trim() }.filter { it.isNotEmpty() }.take(MAX_KEYS)
            }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_QUERIES)
    }

    private suspend fun search(queries: List<List<String>>): List<MemoryPoint> {
        // One request to the embedding service for all queries instead of one per query
        if (queries.size > 1) memoryService.getOrCreateKeys(queries.flatten())
        val results = queries.map { keys ->
            memoryService.search(keys, RESULTS_PER_QUERY).memories.map { it.point }
        }
        // The best results of every query first
        val found = (0 until RESULTS_PER_QUERY).flatMap { rank -> results.mapNotNull { it.getOrNull(rank) } }
            .distinctBy { it.id }
        val associated = memoryService.findAssociated(found.take(ASSOCIATION_SOURCES), ASSOCIATION_RESULTS)
        return (found + associated).distinctBy { it.id }
    }

    private suspend fun pick(situation: String, candidates: List<MemoryPoint>): List<MemoryPoint> {
        val list = candidates.withIndex().joinToString("\n") { (index, point) ->
            "${index + 1}. [${point.createdAt.format(DATE_FORMAT)}] ${point.value.replace("\n", " ")}"
        }
        val input = callTool(
            instructions = prompts.select,
            text = "$situation\n<memories>\n$list\n</memories>",
            toolName = "pick",
            parameterName = "numbers",
            parameter = ArrayValue("Numbers of 0 to $MAX_PICKED memories, the most useful first", NumberValue(null)),
        )
        return input
            .filterIsInstance<Input.Number>()
            .mapNotNull { candidates.getOrNull(it.number.toInt() - 1) }
            .distinctBy { it.id }
            .take(MAX_PICKED)
    }

    /**
     * Makes the model call the only tool it has and returns the items of the only parameter of this tool.
     */
    private suspend fun callTool(
        instructions: String,
        text: String,
        toolName: String,
        parameterName: String,
        parameter: ParameterValue,
    ): List<Input> {
        val model = modelHandle
        val service = checkNotNull(chatCompletionServices.findByModelHandle(model)) { "Unknown model: $model" }
        val response = service.request(chatCompletionRequest {
            modelHandle = model
            this.instructions = instructions
            maxOutputTokens = MAX_OUTPUT_TOKENS
            tools {
                choice = ToolChoice.REQUIRED
                function {
                    name = toolName
                    parameters = ObjectValue(null, mapOf(parameterName to parameter), listOf(parameterName))
                }
            }
            userMessage { text(text) }
        })
        val toolUse = response.content.filterIsInstance<ChatCompletionResponse.ContentItem.ToolUse>()
            .firstOrNull { it.toolUse.name == toolName }
        if (toolUse == null) {
            log.warn("Model {} didn't call the tool '{}', stop reason: {}", model, toolName, response.stopReason)
            return emptyList()
        }
        val argument = (toolUse.toolUse.input as? Input.Object)?.items?.get(parameterName)
        return (argument as? Input.Array)?.items.orEmpty()
    }
}
