package space.davids_digital.kiri.orm.repository

import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Repository
import space.davids_digital.kiri.orm.entity.MemoryKeyEntity
import java.sql.ResultSet
import java.util.*

@Repository
class MemoryKeyRepository(
    private val jdbcTemplate: NamedParameterJdbcTemplate,
    private val embeddingModelRepository: EmbeddingModelRepository,
) {
    private companion object {
        const val INDEX_SCAN_SIZE = 200

        /** Blank keys can't be embedded, so they never wait for it. */
        const val PENDING = "embedding is null and trim(key_text) <> ''"
    }

    /**
     * A key without an embedding doesn't erase the embedding of an existing one.
     */
    fun save(memoryKey: MemoryKeyEntity): MemoryKeyEntity {
        val sql = """
            insert into main.memory_keys(id, key_text, embedding_model_id, embedding)
            values (:id, :keyText, :embeddingModelId, :embedding)
            on conflict (key_text) do update
                set embedding_model_id = coalesce(EXCLUDED.embedding_model_id, memory_keys.embedding_model_id),
                    embedding = coalesce(EXCLUDED.embedding, memory_keys.embedding)
            returning id, key_text, embedding_model_id, embedding
        """.trimIndent()
        val params = mapOf(
            "id" to memoryKey.id,
            "keyText" to memoryKey.keyText,
            "embeddingModelId" to memoryKey.embeddingModel?.id,
            "embedding" to memoryKey.embedding?.let(PgVectors::toPgObject)
        )
        return jdbcTemplate.query(sql, params) { rs, _ ->
            mapRowToEntity(rs)
        }.first()
    }

    fun findByKeyText(keyText: String): MemoryKeyEntity? {
        val sql = """
            SELECT 
                id, 
                key_text, 
                embedding_model_id,
                embedding
            FROM main.memory_keys
            WHERE key_text = :keyText
        """.trimIndent()
        val params = mapOf("keyText" to keyText)
        return jdbcTemplate.query(sql, params) { rs, _ ->
            mapRowToEntity(rs)
        }.firstOrNull()
    }

    fun findByIdIn(ids: Collection<UUID>): List<MemoryKeyEntity> {
        if (ids.isEmpty()) return emptyList()
        val sql = """
            SELECT 
                id, 
                key_text, 
                embedding_model_id,
                embedding
            FROM main.memory_keys
            WHERE id IN (:ids)
        """.trimIndent()
        val params = mapOf("ids" to ids)
        return jdbcTemplate.query(sql, params) { rs, _ ->
            mapRowToEntity(rs)
        }
    }

    fun findAll(offset: Int, limit: Int): List<MemoryKeyEntity> {
        val sql = """
            SELECT id, key_text, embedding_model_id, embedding
            FROM main.memory_keys
            ORDER BY key_text
            LIMIT :limit OFFSET :offset
        """.trimIndent()
        val params = mapOf("offset" to offset, "limit" to limit)
        return jdbcTemplate.query(sql, params) { rs, _ -> mapRowToEntity(rs) }
    }

    fun count(): Long {
        val sql = "SELECT count(*) FROM main.memory_keys"
        return jdbcTemplate.queryForObject(sql, emptyMap<String, Any>(), Long::class.java) ?: 0
    }

    fun findByKeyTextContainingIgnoreCase(query: String, offset: Int, limit: Int): List<MemoryKeyEntity> {
        val sql = """
            SELECT id, key_text, embedding_model_id, embedding
            FROM main.memory_keys
            WHERE LOWER(key_text) LIKE LOWER(:query)
            ORDER BY key_text
            LIMIT :limit OFFSET :offset
        """.trimIndent()
        val params = mapOf("query" to "%$query%", "offset" to offset, "limit" to limit)
        return jdbcTemplate.query(sql, params) { rs, _ -> mapRowToEntity(rs) }
    }

    fun countByKeyTextContainingIgnoreCase(query: String): Long {
        val sql = """
            SELECT count(*) FROM main.memory_keys
            WHERE LOWER(key_text) LIKE LOWER(:query)
        """.trimIndent()
        val params = mapOf("query" to "%$query%")
        return jdbcTemplate.queryForObject(sql, params, Long::class.java) ?: 0
    }

    fun deleteById(id: UUID) {
        jdbcTemplate.update(
            "DELETE FROM main.memory_links WHERE memory_key_id = :id",
            mapOf("id" to id)
        )
        jdbcTemplate.update(
            "DELETE FROM main.memory_keys WHERE id = :id",
            mapOf("id" to id)
        )
    }

    /**
     * Finds the keys closest to [embedding] among the ones linked to at least one memory.
     * Keys without links are leftovers of past queries, stored only to reuse their embeddings.
     */
    fun findNearestLinked(embedding: FloatArray, limit: Int): List<MemoryKeyEntity> {
        // The index is approximate and rows are filtered after it is scanned, so by default there may be fewer
        // rows than requested. Lasts until the end of the transaction.
        jdbcTemplate.queryForObject(
            "select set_config('hnsw.ef_search', :efSearch, true)",
            mapOf("efSearch" to INDEX_SCAN_SIZE.toString()),
            String::class.java
        )
        val sql = """
            select id, key_text, embedding_model_id, embedding
            from main.memory_keys k
            where embedding is not null
                and exists (select 1 from main.memory_links l where l.memory_key_id = k.id)
            order by embedding <=> :embedding
            limit :limit
        """.trimIndent()
        val params = mapOf(
            "embedding" to PgVectors.toPgObject(embedding),
            "limit" to limit
        )
        return jdbcTemplate.query(sql, params) { rs, _ ->
            mapRowToEntity(rs)
        }
    }

    /**
     * Compares [embedding] with all keys of the given memories.
     *
     * @return similarity of the closest key by memory point id
     */
    fun findSimilaritiesByPoints(embedding: FloatArray, pointIds: Collection<UUID>): Map<UUID, Double> {
        if (pointIds.isEmpty()) return emptyMap()
        val sql = """
            select l.memory_point_id, 1 - min(k.embedding <=> :embedding) as similarity
            from main.memory_links l
            join main.memory_keys k on k.id = l.memory_key_id
            where l.memory_point_id in (:pointIds) and k.embedding is not null
            group by l.memory_point_id
        """.trimIndent()
        val params = mapOf("embedding" to PgVectors.toPgObject(embedding), "pointIds" to pointIds)
        return jdbcTemplate.query(sql, params) { rs, _ ->
            rs.getObject("memory_point_id", UUID::class.java) to rs.getDouble("similarity")
        }.toMap()
    }

    fun findWithoutEmbedding(limit: Int): List<MemoryKeyEntity> {
        val sql = """
            select id, key_text, embedding_model_id, embedding
            from main.memory_keys
            where $PENDING
            limit :limit
        """.trimIndent()
        return jdbcTemplate.query(sql, mapOf("limit" to limit)) { rs, _ -> mapRowToEntity(rs) }
    }

    fun countWithoutEmbedding(): Long = jdbcTemplate.queryForObject(
        "select count(*) from main.memory_keys where $PENDING",
        emptyMap<String, Any>(),
        Long::class.java
    ) ?: 0

    private fun mapRowToEntity(rs: ResultSet): MemoryKeyEntity {
        val id = rs.getObject("id", UUID::class.java)
        val keyText = rs.getString("key_text")
        val embeddingModelId = rs.getLong("embedding_model_id").takeUnless { rs.wasNull() }
        val embeddingString = rs.getString("embedding")

        return MemoryKeyEntity().also {
            it.id = id
            it.keyText = keyText
            it.embeddingModel = embeddingModelId?.let { modelId ->
                embeddingModelRepository.findById(modelId).orElseThrow()
            }
            it.embedding = embeddingString?.let(PgVectors::parse)
        }
    }
}
