package space.davids_digital.kiri.service

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import space.davids_digital.kiri.integration.openai.OpenaiEmbeddingService
import space.davids_digital.kiri.model.MemoryKey
import space.davids_digital.kiri.model.MemoryPoint
import space.davids_digital.kiri.model.ScoredMemoryPoint
import space.davids_digital.kiri.orm.service.EmbeddingModelOrmService
import space.davids_digital.kiri.orm.service.MemoryOrmService
import java.time.ZonedDateTime
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

@Service
class MemoryService(
    private val orm: MemoryOrmService,
    private val openAiEmbeddingService: OpenaiEmbeddingService,
    private val embeddingModelOrmService: EmbeddingModelOrmService
) {
    val decayRate: Double = 0.99
    val reinforcementFactor: Double = 0.05
    val minWeight: Double = 0.01
    val maxWeight: Double = 2.0

    /**
     * Creates embeddings for the given texts without persisting any keys in the database.
     * Use this for read-only operations like semantic search.
     */
    suspend fun createEmbeddings(texts: List<String>): List<FloatArray> {
        if (texts.isEmpty()) return emptyList()
        val modelName = "text-embedding-3-large"
        val dimensionality = 2000
        return openAiEmbeddingService.createEmbeddings(modelName, texts, dimensionality)
    }

    @Transactional
    suspend fun getOrCreateKeys(texts: List<String>): List<MemoryKey> {
        if (texts.isEmpty()) {
            return emptyList()
        }
        val modelName = "text-embedding-3-large"
        val dimensionality = 2000
        val model = embeddingModelOrmService.getOrCreate(modelName, "openai", dimensionality)
        val existingKeys = texts.associateWith { orm.getMemoryKeyByText(it) }.toMutableMap()
        val missingTexts = texts.filter { existingKeys[it] == null }
        val newKeys = openAiEmbeddingService.createEmbeddings(modelName, missingTexts, dimensionality)
        missingTexts.forEachIndexed { index, memoryKey ->
            val embedding = newKeys[index]
            val key = orm.getOrCreateMemoryKey(memoryKey, embedding, model.id)
            existingKeys[memoryKey] = key
        }
        if (existingKeys.values.any { it == null }) {
            error("Couldn't create some of the memory keys")
        }
        return texts.map { existingKeys[it]!! }
    }

    suspend fun getOrCreatePoint(text: String): MemoryPoint {
        return orm.getOrCreateMemoryPoint(text)
    }

    @Transactional
    fun remember(keys: List<MemoryKey>, point: MemoryPoint, timestamp: ZonedDateTime) {
        keys.forEach { key ->
            orm.upsertMemoryLink(
                memoryKeyId = key.id,
                memoryPointId = point.id,
                weight = reinforcementFactor,
                timestamp = timestamp
            )
        }
    }

    @Transactional(readOnly = true)
    fun retrieve(keys: List<MemoryKey>, limit: Int): List<ScoredMemoryPoint> {
        return retrieveByEmbeddings(keys.distinctBy { it.id }.map { it.embedding }, limit)
    }

    /**
     * Retrieves memory points by raw embeddings without persisting any keys.
     */
    @Transactional(readOnly = true)
    fun retrieveByEmbeddings(embeddings: List<FloatArray>, limit: Int): List<ScoredMemoryPoint> {
        // To avoid missing high-weight links that are slightly more distant.
        val expandedLimit = ceil(limit * maxWeight).toInt()

        val candidateKeys = embeddings
            .flatMap { orm.findNearestMemoryKeys(it, expandedLimit) }
            .distinctBy { it.id }
        if (candidateKeys.isEmpty()) return emptyList()

        val links = orm.getMemoryLinksByMemoryKeys(candidateKeys.map { it.id })
        val scores = MemoryScoring.score(embeddings, candidateKeys, links, orm.countMemoryPoints())
        // Points that share a key often tie, so recency decides instead of the order of rows in the database.
        return orm.getMemoryPointsByIds(scores.keys)
            .map { ScoredMemoryPoint(it, scores.getValue(it.id)) }
            .sortedWith(compareByDescending<ScoredMemoryPoint> { it.score }.thenByDescending { it.point.createdAt })
            .take(limit)
    }

    /**
     * For each id in [ids], returns the shortest hex-prefix (without dashes) that is globally unique
     * in the memory_points table, or the full 32-char hex (no dashes) if any collision exists.
     */
    @Transactional(readOnly = true)
    fun resolveShortIds(ids: Collection<java.util.UUID>, prefixLength: Int = 8): Map<java.util.UUID, String> {
        if (ids.isEmpty()) return emptyMap()
        val result = mutableMapOf<java.util.UUID, String>()
        val grouped = ids.groupBy { it.toString().replace("-", "").substring(0, prefixLength) }
        for ((prefix, group) in grouped) {
            val matches = orm.findMemoryPointIdsByHexPrefix(prefix)
            val unique = matches.size <= 1 && group.size == 1
            for (id in group) {
                result[id] = if (unique) prefix else id.toString().replace("-", "")
            }
        }
        return result
    }

    /**
     * Resolves a hex id (with or without dashes, prefix or full) to a single MemoryPoint id.
     * Returns either a single match, an empty list (not found), or a list of candidates (ambiguous).
     */
    @Transactional(readOnly = true)
    fun resolveMemoryPointIdFromHex(hex: String): List<java.util.UUID> {
        val normalized = hex.replace("-", "").lowercase()
        if (normalized.isEmpty()) return emptyList()
        if (normalized.length == 32) {
            val full = buildString {
                append(normalized, 0, 8); append('-')
                append(normalized, 8, 12); append('-')
                append(normalized, 12, 16); append('-')
                append(normalized, 16, 20); append('-')
                append(normalized, 20, 32)
            }
            val uuid = runCatching { java.util.UUID.fromString(full) }.getOrNull() ?: return emptyList()
            return if (orm.getMemoryPoint(uuid) != null) listOf(uuid) else emptyList()
        }
        return orm.findMemoryPointIdsByHexPrefix(normalized)
    }

    @Transactional
    fun forget(id: java.util.UUID) {
        orm.deleteMemoryPoint(id)
    }

    @Transactional
    fun decayMemory() {
        val links = orm.getAllMemoryLinks()
        val now = ZonedDateTime.now()

        for (link in links) {
            val maxElapsed = 60 * 60 // 1 hour
            val elapsedSeconds = max(1L, now.toEpochSecond() - link.lastUpdatedAt.toEpochSecond())
            val effectiveElapsed = min(elapsedSeconds, maxElapsed.toLong())
            val decayed = link.weight * decayRate.pow(effectiveElapsed.toDouble())
            val clamped = clamp(decayed)

            orm.upsertMemoryLink(
                memoryKeyId = link.memoryKeyId,
                memoryPointId = link.memoryPointId,
                weight = clamped,
                timestamp = now
            )
        }
    }

    private fun clamp(weight: Double): Double {
        return min(maxWeight, max(minWeight, weight))
    }
}
