package space.davids_digital.kiri.agent.memory

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import space.davids_digital.kiri.agent.tool.AgentToolMethod
import space.davids_digital.kiri.agent.tool.AgentToolNamespace
import space.davids_digital.kiri.agent.tool.AgentToolParameter
import space.davids_digital.kiri.agent.tool.AgentToolProvider
import space.davids_digital.kiri.model.MemoryImportance
import space.davids_digital.kiri.service.MemoryService
import java.time.Duration
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * Exposes the agent's long-term memory as tools: nothing is memorized automatically,
 * the agent decides for itself what to store, recall and drop.
 */
@Component
@AgentToolNamespace("memory")
class MemoryManager(
    private val memoryService: MemoryService,
) : AgentToolProvider {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun getAvailableAgentToolMethods() = listOf(::memorize, ::query, ::relatedKeys, ::forget)

    @AgentToolMethod(description = "Remember something to general purpose memory")
    suspend fun memorize(
        @AgentToolParameter(
            name = "keys",
            description = "Specific terms to find the memory by, each one on its own: a name, a link or handle, a topic"
        )
        keyStrings: List<String>,

        @AgentToolParameter(
            description = "One self-contained fact in 1-2 sentences, searchable as well. " +
                    "Leave out details that can be looked up where they came from"
        )
        value: String,

        @AgentToolParameter(
            description = "HIGH: will matter in years. NORMAL: will matter in a month. LOW: might be useful someday"
        )
        importance: MemoryImportance,
    ): String {
        if (keyStrings.isEmpty()) {
            return "No keys provided"
        }
        if (value.isBlank()) {
            return "Value is empty"
        }
        val keys = memoryService.getOrCreateKeys(keyStrings.filter { it.isNotBlank() })
        val point = memoryService.getOrCreatePoint(value)
        memoryService.remember(keys, point, ZonedDateTime.now(), importance)
        log.info("Agent stored a memory, importance: {}", importance)
        return "ok"
    }

    @AgentToolMethod(description = "Returns memories closest to the provided keys")
    suspend fun query(
        @AgentToolParameter(
            name = "keys",
            description = "What to look for, 1-3 specific terms. Memories matching more of them come first"
        )
        keyStrings: List<String>,

        @AgentToolParameter(
            description = "Ids of memories you have already seen, to get other ones. Useful to collect a list"
        )
        exclude: List<String> = emptyList(),
    ): String {
        val seen = exclude.mapNotNull { memoryService.resolveMemoryPointIdFromHex(it).singleOrNull() }.toSet()
        val (memories, literal) = memoryService.search(keyStrings.filter { it.isNotBlank() }, SEARCH_SIZE, seen)
        val note = if (literal) "Search by meaning is unavailable now, only literal matches are shown. " else ""
        if (memories.isEmpty()) {
            return note + if (seen.isEmpty()) "No memories found for the provided keys." else "No other memories found."
        }
        val shortIds = memoryService.resolveShortIds(memories.map { it.point.id })
        val now = ZonedDateTime.now()
        return buildString {
            appendLine(note + "Most relevant memories:")
            memories.forEach { memory ->
                appendLine()
                append("[id=")
                append(shortIds[memory.point.id] ?: memory.point.id.toString().replace("-", ""))
                append(", created=")
                append(formatCreatedAt(memory.point.createdAt, now))
                appendLine("]")
                appendLine(memory.point.value)
            }
        }
    }

    @AgentToolMethod(
        description = "Lists keys of all memories on a topic, the most frequent first. " +
                "A cheap way to see which people and subjects it involves"
    )
    suspend fun relatedKeys(topic: String): String {
        if (topic.isBlank()) return "Topic is empty"
        val keys = memoryService.findRelatedKeys(topic, RELATED_KEYS_SIZE)
        return if (keys.isEmpty()) "No memories found on this topic." else keys.joinToString("; ")
    }

    @AgentToolMethod(
        description = "Forget a memory by its id (as shown in memory_query output). " +
                "Accepts either the short prefix or the full hex id."
    )
    suspend fun forget(
        @AgentToolParameter(description = "Memory id from memory_query output (short prefix or full hex)")
        id: String,
    ): String {
        val candidates = memoryService.resolveMemoryPointIdFromHex(id)
        return when (candidates.size) {
            0 -> "No memory found for id '$id'."
            1 -> {
                memoryService.forget(candidates[0])
                "Forgotten memory $id."
            }
            else -> "Ambiguous id '$id' — matches ${candidates.size} memories. " +
                    "Provide more characters. Candidates: " +
                    candidates.joinToString(", ") { it.toString().replace("-", "") }
        }
    }

    private fun formatCreatedAt(createdAt: ZonedDateTime, now: ZonedDateTime): String {
        val elapsed = Duration.between(createdAt, now)
        val seconds = elapsed.seconds
        return when {
            seconds < 60 -> "just now"
            seconds < 3600 -> "${elapsed.toMinutes()}m ago"
            seconds < 86400 -> "${elapsed.toHours()}h ago"
            seconds < 30 * 86400 -> "${elapsed.toDays()}d ago"
            else -> createdAt.withZoneSameInstant(ZoneOffset.UTC).format(ABSOLUTE_DATE_FORMAT)
        }
    }

    companion object {
        private const val SEARCH_SIZE = 6
        private const val RELATED_KEYS_SIZE = 100

        private val ABSOLUTE_DATE_FORMAT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm 'UTC'")
    }
}
