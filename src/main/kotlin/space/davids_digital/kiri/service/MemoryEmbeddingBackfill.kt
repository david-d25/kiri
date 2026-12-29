package space.davids_digital.kiri.service

import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import space.davids_digital.kiri.integration.openai.OpenaiEmbeddingService
import space.davids_digital.kiri.orm.service.MemoryOrmService

/**
 * Makes memories without a text embedding searchable by text: the ones created before text search was introduced,
 * edited in the admin UI, or saved while the embedding API was unavailable.
 */
@Service
class MemoryEmbeddingBackfill(
    private val memoryOrmService: MemoryOrmService,
    private val memoryService: MemoryService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    private companion object {
        const val BATCH_SIZE = 100
        const val INTERVAL_MS = 60_000L
    }

    @Scheduled(fixedDelay = INTERVAL_MS)
    fun run() {
        val points = memoryOrmService.findMemoryPointsWithoutEmbedding(BATCH_SIZE)
        if (points.isEmpty()) return
        try {
            runBlocking { memoryService.embedPoints(points) }
            log.info("Embedded the texts of {} memories", points.size)
        } catch (_: OpenaiEmbeddingService.ServiceDisabledException) {
            log.debug("Embedding service is disabled, {} or more memories are not searchable by text", points.size)
        } catch (e: Exception) {
            log.warn("Failed to embed the texts of {} memories, will retry", points.size, e)
        }
    }
}
