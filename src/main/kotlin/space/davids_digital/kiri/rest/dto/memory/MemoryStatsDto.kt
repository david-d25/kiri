package space.davids_digital.kiri.rest.dto.memory

data class MemoryStatsDto(
    val totalPoints: Long,
    val totalKeys: Long,
    val totalLinks: Long,
    /** Points and keys waiting for their embeddings to be computed. */
    val pendingPoints: Long,
    val pendingKeys: Long,
)
