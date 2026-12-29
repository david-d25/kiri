package space.davids_digital.kiri.orm.repository

import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Repository
import space.davids_digital.kiri.model.MemoryPoint
import space.davids_digital.kiri.model.MemoryPointMatch
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.UUID

/** Embeddings of memory texts. Kept apart from the JPA entity so that listing memories doesn't load the vectors. */
@Repository
class MemoryPointEmbeddingRepository(
    private val jdbcTemplate: NamedParameterJdbcTemplate,
) {
    private companion object {
        /** Blank texts can't be embedded, so they never wait for it. */
        const val PENDING = "embedding is null and trim(value) <> ''"
    }

    /**
     * Does nothing if the text has changed since it was read: the embedding would describe the old one.
     */
    fun save(point: MemoryPoint, embeddingModelId: Long, embedding: FloatArray) {
        jdbcTemplate.update(
            """
                update main.memory_points
                set embedding_model_id = :modelId, embedding = :embedding
                where id = :id and value = :value
            """.trimIndent(),
            mapOf(
                "id" to point.id,
                "value" to point.value,
                "modelId" to embeddingModelId,
                "embedding" to PgVectors.toPgObject(embedding),
            )
        )
    }

    fun clear(pointId: UUID) {
        jdbcTemplate.update(
            "update main.memory_points set embedding_model_id = null, embedding = null where id = :id",
            mapOf("id" to pointId)
        )
    }

    fun findWithoutEmbedding(limit: Int): List<MemoryPoint> {
        val sql = """
            select id, value, created_at
            from main.memory_points
            where $PENDING
            order by created_at desc
            limit :limit
        """.trimIndent()
        return jdbcTemplate.query(sql, mapOf("limit" to limit)) { rs, _ ->
            MemoryPoint(
                id = rs.getObject("id", UUID::class.java),
                value = rs.getString("value"),
                createdAt = rs.getObject("created_at", OffsetDateTime::class.java)
                    .atZoneSameInstant(ZoneId.systemDefault()),
            )
        }
    }

    fun countWithoutEmbedding(): Long = jdbcTemplate.queryForObject(
        "select count(*) from main.memory_points where $PENDING",
        emptyMap<String, Any>(),
        Long::class.java
    ) ?: 0

    fun findNearest(embedding: FloatArray, limit: Int): List<MemoryPointMatch> {
        val sql = """
            select id, 1 - (embedding <=> :embedding) as similarity
            from main.memory_points
            where embedding is not null
            order by embedding <=> :embedding
            limit :limit
        """.trimIndent()
        val params = mapOf("embedding" to PgVectors.toPgObject(embedding), "limit" to limit)
        return jdbcTemplate.query(sql, params) { rs, _ ->
            MemoryPointMatch(rs.getObject("id", UUID::class.java), rs.getDouble("similarity"))
        }
    }
}
