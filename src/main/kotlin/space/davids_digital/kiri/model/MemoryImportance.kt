package space.davids_digital.kiri.model

/**
 * How much a memory matters. The names are what the agent sees and picks from.
 *
 * @property weight link weight for memories of this importance. The differences are deliberately small: with a wider
 * spread, memories of low importance almost stop being found, and important ones push out ordinary ones that match
 * the query better. Memories created before importance was introduced have a weight of 0.05.
 */
enum class MemoryImportance(val weight: Double) {
    HIGH(0.6),
    NORMAL(0.5),
    LOW(0.4),
}
