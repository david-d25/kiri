package space.davids_digital.kiri.model

import java.util.UUID

/** A memory point found by the similarity of its text to a query. */
data class MemoryPointMatch(
    val pointId: UUID,
    val similarity: Double
)
