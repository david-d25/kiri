package space.davids_digital.kiri.orm.repository

import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository
import space.davids_digital.kiri.orm.entity.MemoryPointEntity
import java.util.UUID

@Repository
interface MemoryPointRepository: JpaRepository<MemoryPointEntity, UUID> {
    fun findByValue(value: String): MemoryPointEntity?
    fun findByIdIn(ids: Collection<UUID>): List<MemoryPointEntity>
    fun findByValueContainingIgnoreCase(query: String, pageable: Pageable): Page<MemoryPointEntity>

    /**
     * Finds the newest memories that contain [text] in their own text or in one of the keys, ignoring case.
     */
    @Query(
        value = """
            select p.id from main.memory_points p
            where position(lower(:text) in lower(p.value)) > 0
                or exists (
                    select 1 from main.memory_links l
                    join main.memory_keys k on k.id = l.memory_key_id
                    where l.memory_point_id = p.id and position(lower(:text) in lower(k.key_text)) > 0
                )
            order by p.created_at desc
            limit :limit
        """,
        nativeQuery = true
    )
    fun findIdsByTextOrKeyContaining(@Param("text") text: String, @Param("limit") limit: Int): List<UUID>

    @Query(
        value = "SELECT id FROM main.memory_points WHERE replace(id::text, '-', '') LIKE :prefix || '%'",
        nativeQuery = true
    )
    fun findIdsByHexPrefix(@Param("prefix") prefix: String): List<UUID>
}