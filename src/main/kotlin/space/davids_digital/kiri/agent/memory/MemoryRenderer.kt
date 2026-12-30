package space.davids_digital.kiri.agent.memory

import org.springframework.stereotype.Component
import space.davids_digital.kiri.model.MemoryPoint
import space.davids_digital.kiri.service.MemoryService
import java.time.Duration
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID

/**
 * Shows memories to the agent, with ids it can pass to `memory_forget`.
 */
@Component
class MemoryRenderer(private val memoryService: MemoryService) {
    fun render(points: List<MemoryPoint>): String {
        val shortIds = memoryService.resolveShortIds(points.map { it.id })
        val now = ZonedDateTime.now()
        return points.joinToString("\n") { point ->
            val id = shortIds[point.id] ?: point.id.toString().replace("-", "")
            "[id=$id, created=${formatCreatedAt(point.createdAt, now)}]\n${point.value}\n"
        }
    }

    /**
     * Tells if [text] contains a memory rendered by [render].
     */
    fun isRenderedIn(text: String, pointId: UUID): Boolean =
        "[id=${pointId.toString().replace("-", "").take(SHORTEST_ID_LENGTH)}" in text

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

    private companion object {
        /** See [MemoryService.resolveShortIds]. */
        const val SHORTEST_ID_LENGTH = 8

        val ABSOLUTE_DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm 'UTC'")
    }
}
