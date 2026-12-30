package space.davids_digital.kiri.eval

import org.mockito.Mockito.mock
import space.davids_digital.kiri.model.MemoryKey
import space.davids_digital.kiri.model.MemoryLink
import space.davids_digital.kiri.model.MemoryPoint
import space.davids_digital.kiri.model.MemoryPointMatch
import space.davids_digital.kiri.orm.service.MemoryOrmService
import java.time.ZonedDateTime
import java.util.UUID
import kotlin.math.sqrt

/**
 * Memory without a database: the same as the real one from the outside, with an exact search instead of an index.
 */
class InMemoryMemoryOrmService : MemoryOrmService(
    mock(), mock(), mock(), mock(), mock(), mock(), mock(), mock(),
) {
    private val keys = linkedMapOf<String, MemoryKey>()
    private val points = linkedMapOf<UUID, MemoryPoint>()
    private val pointEmbeddings = mutableMapOf<UUID, FloatArray>()
    private val links = mutableListOf<MemoryLink>()

    fun addPoint(point: MemoryPoint, embedding: FloatArray) {
        points[point.id] = point
        pointEmbeddings[point.id] = embedding
    }

    override fun upsertMemoryLink(memoryKeyId: UUID, memoryPointId: UUID, weight: Double, timestamp: ZonedDateTime) {
        links += MemoryLink(memoryKeyId, memoryPointId, weight, timestamp)
    }

    override fun getMemoryKeyByText(keyText: String) = keys[keyText]

    override fun saveMemoryKey(keyText: String, embedding: FloatArray?, embeddingModelId: Long?) =
        MemoryKey(keys[keyText]?.id ?: UUID.randomUUID(), keyText, null, embedding).also { keys[keyText] = it }

    override fun findNearestLinkedMemoryKeys(embedding: FloatArray, limit: Int): List<MemoryKey> {
        val linkedIds = links.map { it.memoryKeyId }.toSet()
        return keys.values.filter { it.id in linkedIds }.sortedByDescending { similarity(embedding, it.embedding!!) }.take(limit)
    }

    override fun findNearestMemoryPoints(embedding: FloatArray, limit: Int) = pointEmbeddings
        .map { (id, pointEmbedding) -> MemoryPointMatch(id, similarity(embedding, pointEmbedding)) }
        .sortedByDescending { it.similarity }
        .take(limit)

    override fun getMemoryLinksByMemoryKeys(keys: Collection<UUID>) = links.filter { it.memoryKeyId in keys }
    override fun getMemoryLinksByMemoryPoints(pointIds: Collection<UUID>) = links.filter { it.memoryPointId in pointIds }
    override fun getMemoryKeysByIds(ids: Collection<UUID>) = keys.values.filter { it.id in ids }
    override fun getMemoryPointsByIds(ids: Collection<UUID>) = points.values.filter { it.id in ids }
    override fun countMemoryPoints() = points.size.toLong()

    private fun similarity(a: FloatArray, b: FloatArray): Double {
        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in a.indices) {
            dot += a[i] * b[i]
            normA += a[i] * a[i]
            normB += b[i] * b[i]
        }
        return dot / sqrt(normA * normB)
    }
}
