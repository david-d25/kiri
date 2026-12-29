package space.davids_digital.kiri.model

/**
 * How much a memory matters. The names are what the agent sees and picks from.
 *
 * @property weight link weight for memories of this importance; null means the memory is not worth storing.
 * The difference is deliberately small: at twice the weight important memories start to push out ordinary ones
 * that match the query better. Memories created before importance was introduced have a weight of 0.05.
 */
enum class MemoryImportance(val weight: Double?) {
    IMPORTANT(0.6),
    NORMAL(0.5),
    TRIVIAL(null),
}
