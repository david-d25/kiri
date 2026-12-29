package space.davids_digital.kiri.service

import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import space.davids_digital.kiri.integration.openai.OpenaiEmbeddingService
import space.davids_digital.kiri.orm.service.MemoryOrmService

/**
 * Computes missing embeddings of memory texts and keys, so that memories can be searched by meaning. Texts have none
 * if they were saved before text search was introduced or edited in the admin UI. Anything has none if it was saved
 * while the embedding service was unavailable.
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
        val keys = memoryOrmService.findMemoryKeysWithoutEmbedding(BATCH_SIZE)
        val points = memoryOrmService.findMemoryPointsWithoutEmbedding(BATCH_SIZE)
        if (keys.isEmpty() && points.isEmpty()) return
        try {
            runBlocking {
                if (keys.isNotEmpty()) memoryService.embedKeys(keys)
                if (points.isNotEmpty()) memoryService.embedPoints(points)
            }
            log.info("Computed missing embeddings of {} memory keys and {} memory texts", keys.size, points.size)
        } catch (_: OpenaiEmbeddingService.ServiceDisabledException) {
            log.debug("Embedding service is disabled, some memories are not searchable by meaning")
        } catch (e: Exception) {
            log.warn("Failed to compute missing memory embeddings, will retry", e)
        }
    }
}
