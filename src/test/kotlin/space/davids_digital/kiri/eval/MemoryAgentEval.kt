package space.davids_digital.kiri.eval

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import space.davids_digital.kiri.agent.memory.background.MemoryAgentPrompts
import space.davids_digital.kiri.agent.memory.background.MemoryRecall
import space.davids_digital.kiri.integration.anthropic.AnthropicChatCompletionService
import space.davids_digital.kiri.integration.openai.OpenaiEmbeddingService
import space.davids_digital.kiri.model.EmbeddingModel
import space.davids_digital.kiri.model.ExternalServiceGatewayStatus
import space.davids_digital.kiri.model.MemoryPoint
import space.davids_digital.kiri.orm.repository.LlmUsageStatRepository
import space.davids_digital.kiri.orm.mapper.LlmUsageStatEntityMapper
import space.davids_digital.kiri.orm.service.EmbeddingModelOrmService
import space.davids_digital.kiri.orm.service.LlmUsageStatOrmService
import space.davids_digital.kiri.service.ChatCompletionServiceRegistry
import space.davids_digital.kiri.service.MemoryService
import space.davids_digital.kiri.testutil.FakeSettings
import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.UUID
import kotlin.math.ceil
import kotlin.time.measureTimedValue

/**
 * Checks what the memory agent recalls with real models on invented memories and messages. Not a part of the build:
 * needs API keys and costs a few cents. See README for how to run it.
 */
@Tag("eval")
class MemoryAgentEval {
    private data class Case(
        val name: String,
        val context: String,
        val news: String,
        val want: Set<String>,
        val acceptable: Set<String>,
    )

    private data class Outcome(
        val case: Case,
        val queries: List<List<String>>,
        val candidates: Set<String>,
        val picked: List<String>,
        val durationMs: Long,
    ) {
        val found = candidates.containsAll(case.want)
        val recalled = picked.containsAll(case.want)
        val extra = picked.filter { it !in case.want && it !in case.acceptable }
        val passed = recalled && extra.isEmpty()
    }

    private val runs = System.getenv("EVAL_RUNS")?.toInt() ?: 3
    private val model = System.getenv("EVAL_MODEL") ?: MemoryRecall.DEFAULT_MODEL

    private val settings = FakeSettings(
        AnthropicChatCompletionService.SettingKeys.API_KEY to requireEnv("ANTHROPIC_API_KEY"),
        OpenaiEmbeddingService.SettingKeys.API_KEY to requireEnv("OPENAI_API_KEY"),
        "agent.memoryAgent.modelHandle" to model,
    )
    private val usage = UsageCounter()
    private val chat = AnthropicChatCompletionService(settings, usage).also(::initialize)
    private val embeddings = OpenaiEmbeddingService(settings).also(::initialize)
    private val orm = InMemoryMemoryOrmService()
    private val memoryService = MemoryService(orm, embeddings, embeddingModels())
    private val recall =
        MemoryRecall(memoryService, ChatCompletionServiceRegistry(listOf(chat)), MemoryAgentPrompts(settings), settings)

    private val names = mutableMapOf<UUID, String>()

    @Test
    fun run(): Unit = runBlocking {
        val data = ObjectMapper().readTree(javaClass.getResource("/memory-agent-eval.json"))
        waitForClients()
        fillMemory(data["memories"].toList())
        val outcomes = data["cases"].map(::toCase).flatMap { case -> List(runs) { check(case) } }

        val report = report(outcomes)
        File("build/reports/memory-agent-eval.md").apply { parentFile.mkdirs() }.writeText(report)
        println(report)
    }

    private suspend fun waitForClients() {
        repeat(50) {
            if (chat.getStatus() == ExternalServiceGatewayStatus.READY) return
            delay(200)
        }
        error("Anthropic API is not available, check ANTHROPIC_API_KEY")
    }

    private suspend fun fillMemory(memories: List<JsonNode>) {
        memoryService.getOrCreateKeys(memories.flatMap { it.strings("keys") })
        val textEmbeddings = memoryService.createEmbeddings(memories.map { it["text"].asText() })
        memories.zip(textEmbeddings).forEach { (memory, embedding) ->
            val createdAt = LocalDate.parse(memory["date"].asText()).atStartOfDay(ZoneOffset.UTC)
            val point = MemoryPoint(UUID.randomUUID(), memory["text"].asText(), createdAt)
            names[point.id] = memory["id"].asText()
            orm.addPoint(point, embedding)
            memoryService.remember(memoryService.getOrCreateKeys(memory.strings("keys")), point, createdAt)
        }
    }

    private suspend fun check(case: Case): Outcome {
        val (result, duration) = measureTimedValue { recall.recall(case.context, case.news) }
        return Outcome(
            case = case,
            queries = result.queries,
            candidates = result.candidates.map { names.getValue(it.id) }.toSet(),
            picked = result.picked.map { names.getValue(it.id) },
            durationMs = duration.inWholeMilliseconds,
        )
    }

    private fun report(outcomes: List<Outcome>) = buildString {
        val (useful, useless) = outcomes.partition { it.case.want.isNotEmpty() }
        val durations = outcomes.map { it.durationMs }.sorted()
        fun share(list: List<Outcome>, predicate: (Outcome) -> Boolean) =
            "${list.count(predicate)} of ${list.size} (${100 * list.count(predicate) / list.size.coerceAtLeast(1)}%)"

        appendLine("# Memory agent evaluation")
        appendLine()
        appendLine("Model: $model, runs per case: $runs")
        appendLine()
        appendLine("| | |")
        appendLine("| --- | --- |")
        appendLine("| There is something to recall: found by the search | ${share(useful) { it.found }} |")
        appendLine("| There is something to recall: recalled | ${share(useful) { it.recalled }} |")
        appendLine("| There is something to recall: recalled, nothing irrelevant | ${share(useful) { it.passed }} |")
        appendLine("| There is nothing to recall: kept silent | ${share(useless) { it.passed }} |")
        appendLine("| Time, median / 95th percentile | ${durations.percentile(0.5)} / ${durations.percentile(0.95)} ms |")
        appendLine("| Tokens per message, input / cached / output | ${usage.perMessage(outcomes.size)} |")
        appendLine()
        appendLine("## Mistakes")
        outcomes.filterNot { it.passed }.groupBy { it.case }.forEach { (case, failures) ->
            appendLine()
            appendLine("**${case.name}**, ${failures.size} of $runs: ${case.news}")
            failures.forEach {
                val reason = when {
                    !it.found -> "not found"
                    !it.recalled -> "found but not picked"
                    else -> "irrelevant: ${it.extra.joinToString()}"
                }
                appendLine("- $reason; wanted ${case.want}, picked ${it.picked}, queries ${it.queries}")
            }
        }
    }

    private fun List<Long>.percentile(share: Double) = this[(ceil(size * share).toInt() - 1).coerceAtLeast(0)]

    private fun toCase(node: JsonNode) = Case(
        name = node["name"].asText(),
        context = node.strings("context").joinToString("\n"),
        news = node["new"].asText(),
        want = node.strings("want").toSet(),
        acceptable = node.strings("acceptable").toSet(),
    )

    private fun JsonNode.strings(field: String) = this[field].map { it.asText() }

    private fun requireEnv(name: String) =
        requireNotNull(System.getenv(name)?.takeIf { it.isNotBlank() }) { "Set the environment variable $name" }

    /** The clients are created in a method that Spring calls. */
    private fun initialize(service: Any) {
        service.javaClass.getDeclaredMethod("init").apply { isAccessible = true }.invoke(service)
    }

    private fun embeddingModels(): EmbeddingModelOrmService {
        val models = mock(EmbeddingModelOrmService::class.java)
        `when`(models.getOrCreate(anyString() ?: "", anyString() ?: "", anyInt()))
            .thenReturn(EmbeddingModel(1, "model", "vendor", 1))
        return models
    }

    private class UsageCounter :
        LlmUsageStatOrmService(mock(LlmUsageStatRepository::class.java), mock(LlmUsageStatEntityMapper::class.java)) {
        private var input = 0L
        private var cached = 0L
        private var output = 0L

        override fun record(
            provider: String,
            model: String,
            inputTokens: Long,
            outputTokens: Long,
            cacheReadInputTokens: Long,
            cacheCreationInputTokens: Long,
            durationMs: Long,
            timestamp: ZonedDateTime,
        ) {
            input += inputTokens + cacheCreationInputTokens
            cached += cacheReadInputTokens
            output += outputTokens
        }

        fun perMessage(messages: Int) = "${input / messages} / ${cached / messages} / ${output / messages}"
    }
}
