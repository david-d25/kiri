package space.davids_digital.kiri.orm.service

import org.springframework.data.domain.Page
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException
import space.davids_digital.kiri.model.MemoryKey
import space.davids_digital.kiri.model.MemoryLink
import space.davids_digital.kiri.model.MemoryPoint
import space.davids_digital.kiri.model.MemoryPointMatch
import space.davids_digital.kiri.orm.entity.MemoryKeyEntity
import space.davids_digital.kiri.orm.entity.MemoryLinkEntity
import space.davids_digital.kiri.orm.entity.MemoryPointEntity
import space.davids_digital.kiri.orm.entity.id.MemoryLinkEntityId
import space.davids_digital.kiri.orm.mapper.MemoryKeyEntityMapper
import space.davids_digital.kiri.orm.mapper.MemoryLinkEntityMapper
import space.davids_digital.kiri.orm.mapper.MemoryPointEntityMapper
import space.davids_digital.kiri.orm.repository.EmbeddingModelRepository
import space.davids_digital.kiri.orm.repository.MemoryKeyRepository
import space.davids_digital.kiri.orm.repository.MemoryLinkRepository
import space.davids_digital.kiri.orm.repository.MemoryPointEmbeddingRepository
import space.davids_digital.kiri.orm.repository.MemoryPointRepository
import java.time.ZonedDateTime
import java.util.*

@Service
class MemoryOrmService(
    private val memoryKeyRepository: MemoryKeyRepository,
    private val memoryPointRepository: MemoryPointRepository,
    private val memoryPointEmbeddingRepository: MemoryPointEmbeddingRepository,
    private val memoryLinkRepository: MemoryLinkRepository,
    private val embeddingModelRepository: EmbeddingModelRepository,
    private val memoryKeyMapper: MemoryKeyEntityMapper,
    private val memoryPointMapper: MemoryPointEntityMapper,
    private val memoryLinkMapper: MemoryLinkEntityMapper,
) {
    @Transactional
    fun getAllMemoryLinks(): List<MemoryLink> {
        return memoryLinkRepository.findAll().mapNotNull(memoryLinkMapper::toModel)
    }

    @Transactional
    fun getMemoryPoint(id: UUID): MemoryPoint? {
        return memoryPointMapper.toModel(memoryPointRepository.findById(id).orElse(null))
    }

    @Transactional
    fun getMemoryLinksByMemoryKeys(keys: Collection<UUID>): List<MemoryLink> {
        return memoryLinkRepository.findByMemoryKeyIdIn(keys).mapNotNull(memoryLinkMapper::toModel)
    }

    @Transactional
    fun getMemoryPointsByIds(ids: Collection<UUID>): List<MemoryPoint> {
        return memoryPointRepository.findByIdIn(ids).mapNotNull(memoryPointMapper::toModel)
    }

    @Transactional
    fun getMemoryKeysByIds(ids: Collection<UUID>): List<MemoryKey> {
        return memoryKeyRepository.findByIdIn(ids).mapNotNull(memoryKeyMapper::toModel)
    }

    @Transactional
    fun getOrCreateMemoryPoint(value: String): MemoryPoint {
        val entity = memoryPointRepository.findByValue(value)
            ?: memoryPointRepository.save(
                MemoryPointEntity().also {
                    it.value = value
                }
            )
        return memoryPointMapper.toModel(entity)!!
    }

    /**
     * Creates a key or fills in the embedding of the existing one if it has none.
     *
     * @param embedding null if it can't be computed now. The key is not searchable by meaning until it is set.
     */
    @Transactional
    fun saveMemoryKey(keyText: String, embedding: FloatArray?, embeddingModelId: Long?): MemoryKey {
        val saved = memoryKeyRepository.save(
            MemoryKeyEntity().also {
                it.keyText = keyText
                it.embedding = embedding
                it.embeddingModel = embeddingModelId?.let(embeddingModelRepository::getReferenceById)
            }
        )
        return memoryKeyMapper.toModel(saved)!!
    }

    @Transactional(readOnly = true)
    fun findMemoryKeysWithoutEmbedding(limit: Int): List<MemoryKey> =
        memoryKeyRepository.findWithoutEmbedding(limit).map { memoryKeyMapper.toModel(it)!! }

    @Transactional(readOnly = true)
    fun findMemoryPointIdsByTextOrKeyContaining(text: String, limit: Int): List<UUID> =
        memoryPointRepository.findIdsByTextOrKeyContaining(text, limit)

    @Transactional
    fun getMemoryKeyByText(keyText: String): MemoryKey? {
        return memoryKeyRepository.findByKeyText(keyText)?.let { memoryKeyMapper.toModel(it) }
    }

    @Transactional(readOnly = true)
    fun findNearestLinkedMemoryKeys(embedding: FloatArray, limit: Int): List<MemoryKey> {
        return memoryKeyRepository.findNearestLinked(embedding, limit).map { memoryKeyMapper.toModel(it)!! }
    }

    @Transactional(readOnly = true)
    fun findKeySimilaritiesByMemoryPoints(embedding: FloatArray, pointIds: Collection<UUID>): Map<UUID, Double> =
        memoryKeyRepository.findSimilaritiesByPoints(embedding, pointIds)

    @Transactional(readOnly = true)
    fun findNearestMemoryPoints(embedding: FloatArray, limit: Int): List<MemoryPointMatch> =
        memoryPointEmbeddingRepository.findNearest(embedding, limit)

    @Transactional(readOnly = true)
    fun findMemoryPointsWithoutEmbedding(limit: Int): List<MemoryPoint> =
        memoryPointEmbeddingRepository.findWithoutEmbedding(limit)

    @Transactional
    fun saveMemoryPointEmbedding(point: MemoryPoint, embeddingModelId: Long, embedding: FloatArray) =
        memoryPointEmbeddingRepository.save(point, embeddingModelId, embedding)

    @Transactional(readOnly = true)
    fun getMemoryLinksByMemoryPoints(pointIds: Collection<UUID>): List<MemoryLink> =
        memoryLinkRepository.findByMemoryPointIdIn(pointIds).map { memoryLinkMapper.toModel(it)!! }

    @Transactional(readOnly = true)
    fun getMemoryLinksByMemoryPoint(memoryPointId: UUID): List<MemoryLink> =
        memoryLinkRepository.findByMemoryPointId(memoryPointId).map { memoryLinkMapper.toModel(it)!! }

    @Transactional(readOnly = true)
    fun getMemoryLinksByMemoryKey(memoryKeyId: UUID): List<MemoryLink> =
        memoryLinkRepository.findByMemoryKeyId(memoryKeyId).map { memoryLinkMapper.toModel(it)!! }

    @Transactional
    fun upsertMemoryLink(memoryKeyId: UUID, memoryPointId: UUID, weight: Double, timestamp: ZonedDateTime) {
        val linkId = MemoryLinkEntityId(memoryKeyId, memoryPointId)
        val existing = memoryLinkRepository.findById(linkId)

        if (existing.isPresent) {
            memoryLinkRepository.updateWeightAndLastUpdatedAt(
                memoryKeyId,
                memoryPointId,
                weight,
                timestamp.toOffsetDateTime()
            )
        } else {
            memoryLinkRepository.save(
                MemoryLinkEntity().apply {
                    this.memoryKeyId = memoryKeyId
                    this.memoryPointId = memoryPointId
                    this.weight = weight
                    this.lastUpdatedAt = timestamp.toOffsetDateTime()
                }
            )
        }
    }

    @Transactional(readOnly = true)
    fun getMemoryPointsPaged(page: Int, size: Int): Page<MemoryPoint> {
        val pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt"))
        return memoryPointRepository.findAll(pageable).map { memoryPointMapper.toModel(it)!! }
    }

    @Transactional(readOnly = true)
    fun searchMemoryPointsByText(query: String, page: Int, size: Int): Page<MemoryPoint> {
        val pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt"))
        return memoryPointRepository.findByValueContainingIgnoreCase(query, pageable)
            .map { memoryPointMapper.toModel(it)!! }
    }

    @Transactional(readOnly = true)
    fun getMemoryKeysPaged(page: Int, size: Int): Pair<List<MemoryKey>, Long> {
        val keys = memoryKeyRepository.findAll(page * size, size).map { memoryKeyMapper.toModel(it)!! }
        val total = memoryKeyRepository.count()
        return keys to total
    }

    @Transactional(readOnly = true)
    fun searchMemoryKeysByText(query: String, page: Int, size: Int): Pair<List<MemoryKey>, Long> {
        val keys = memoryKeyRepository.findByKeyTextContainingIgnoreCase(query, page * size, size)
            .map { memoryKeyMapper.toModel(it)!! }
        val total = memoryKeyRepository.countByKeyTextContainingIgnoreCase(query)
        return keys to total
    }

    @Transactional
    fun deleteMemoryPoint(id: UUID) {
        memoryLinkRepository.deleteByMemoryPointId(id)
        memoryPointRepository.deleteById(id)
    }

    @Transactional(readOnly = true)
    fun findMemoryPointIdsByHexPrefix(prefix: String): List<UUID> {
        if (prefix.isBlank()) return emptyList()
        return memoryPointRepository.findIdsByHexPrefix(prefix.lowercase())
    }

    @Transactional
    fun deleteMemoryKey(id: UUID) {
        memoryKeyRepository.deleteById(id)
    }

    @Transactional
    fun deleteMemoryLink(keyId: UUID, pointId: UUID) {
        memoryLinkRepository.deleteByMemoryKeyIdAndMemoryPointId(keyId, pointId)
    }

    @Transactional
    fun updateMemoryPointValue(id: UUID, value: String): MemoryPoint {
        val entity = memoryPointRepository.findById(id).orElseThrow { ResponseStatusException(HttpStatus.NOT_FOUND, "Memory point not found: $id") }
        entity.value = value
        val updated = memoryPointRepository.save(entity)
        memoryPointEmbeddingRepository.clear(id) // It describes the old text
        return memoryPointMapper.toModel(updated)!!
    }

    @Transactional(readOnly = true)
    fun countMemoryPoints(): Long = memoryPointRepository.count()

    @Transactional(readOnly = true)
    fun countMemoryKeys(): Long = memoryKeyRepository.count()

    @Transactional(readOnly = true)
    fun countMemoryLinks(): Long = memoryLinkRepository.count()

    @Transactional(readOnly = true)
    fun countMemoryPointsWithoutEmbedding(): Long = memoryPointEmbeddingRepository.countWithoutEmbedding()

    @Transactional(readOnly = true)
    fun countMemoryKeysWithoutEmbedding(): Long = memoryKeyRepository.countWithoutEmbedding()

    @Transactional(readOnly = true)
    fun countLinksByMemoryPoints(pointIds: Collection<UUID>): Map<UUID, Int> {
        if (pointIds.isEmpty()) return emptyMap()
        return memoryLinkRepository.countByMemoryPointIds(pointIds)
            .associate { (it[0] as UUID) to (it[1] as Long).toInt() }
    }

    @Transactional(readOnly = true)
    fun countLinksByMemoryKeys(keyIds: Collection<UUID>): Map<UUID, Int> {
        if (keyIds.isEmpty()) return emptyMap()
        return memoryLinkRepository.countByMemoryKeyIds(keyIds)
            .associate { (it[0] as UUID) to (it[1] as Long).toInt() }
    }
}