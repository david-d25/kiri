package space.davids_digital.kiri.service

import space.davids_digital.kiri.model.MemoryKey
import space.davids_digital.kiri.model.MemoryLink
import java.util.UUID
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Ranks memory points against a query of one or more embeddings.
 *
 * Every query embedding contributes its single best match among the keys of a point, scaled by how rare the
 * matched term is, and the contributions are added up. So one more matching key can only raise a point, never
 * lower it, and a rare term ("Ginger the cat") counts for more than a common one ("January 2nd").
 *
 * Only `max` and `+` are used to combine scores: links come from the database in no particular order, and a
 * running pairwise mean would make the ranking depend on it.
 */
object MemoryScoring {
    /**
     * @param keys candidate keys; the ones that have no [links] are ignored
     * @param links all links of the candidate [keys]
     * @param totalPoints number of memory points in the whole storage
     * @return score by memory point id
     */
    fun score(
        queryEmbeddings: List<FloatArray>,
        keys: Collection<MemoryKey>,
        links: Collection<MemoryLink>,
        totalPoints: Long,
    ): Map<UUID, Double> {
        val linksByKey = links.groupBy { it.memoryKeyId }
        val linkedKeys = keys.filter { it.id in linksByKey }
        val scores = mutableMapOf<UUID, Double>()
        if (linkedKeys.isEmpty()) return scores

        for (query in queryEmbeddings) {
            val similarities = linkedKeys.associate { it.id to max(0.0, cosineSimilarity(query, it.embedding)) }
            // Rarity belongs to the query term, not to each key: otherwise a distant key that happens to be rare
            // would outrank an exact match on a common one.
            val nearestKeyId = similarities.maxBy { it.value }.key
            val rarity = ln(1.0 + totalPoints.toDouble() / linksByKey.getValue(nearestKeyId).size)

            val bestMatches = mutableMapOf<UUID, Double>()
            for ((keyId, similarity) in similarities) {
                for (link in linksByKey.getValue(keyId)) {
                    bestMatches.merge(link.memoryPointId, similarity * link.weight, ::maxOf)
                }
            }
            bestMatches.forEach { (pointId, match) -> scores.merge(pointId, rarity * match, Double::plus) }
        }
        return scores
    }

    private fun cosineSimilarity(a: FloatArray, b: FloatArray): Double {
        require(a.size == b.size) { "Embedding dimensions differ: ${a.size} and ${b.size}" }
        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in a.indices) {
            dot += a[i].toDouble() * b[i]
            normA += a[i].toDouble() * a[i]
            normB += b[i].toDouble() * b[i]
        }
        return dot / (sqrt(normA * normB) + 1e-9)
    }
}
