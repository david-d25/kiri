package space.davids_digital.kiri.service

import space.davids_digital.kiri.model.MemoryKey
import space.davids_digital.kiri.model.MemoryLink
import space.davids_digital.kiri.model.MemoryPointMatch
import java.util.UUID
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Ranks memory points against a query of one or more embeddings.
 *
 * Points are ranked twice, by their keys ([scoreByKeys]) and by their own text ([scoreByText]), and the best of both
 * rankings are taken ([merge]). The scores must not be mixed: a short query is always more similar to a short key
 * than to a longer text, so keys would win even when they match worse.
 *
 * In both rankings every query embedding contributes its single best match for a point, scaled by how rare the
 * matched term is, and the contributions are added up. So one more matching term can only raise a point, never
 * lower it, and a rare term ("Ginger the cat") counts for more than a common one ("January 2nd").
 *
 * Only `max` and `+` are used to combine scores: rows come from the database in no particular order, and a
 * running pairwise mean would make the ranking depend on it.
 */
object MemoryScoring {
    /**
     * Tells how rare each query term is, judging by how many points are linked to the key nearest to it.
     *
     * Rarity belongs to the query term, not to each key: otherwise a distant key that happens to be rare would
     * outrank an exact match on a common one.
     *
     * @param totalPoints number of memory points in the whole storage
     */
    fun rarities(
        queryEmbeddings: List<FloatArray>,
        keys: Collection<MemoryKey>,
        links: Collection<MemoryLink>,
        totalPoints: Long,
    ): List<Double> {
        val linkCounts = links.groupingBy { it.memoryKeyId }.eachCount()
        return nearestKeys(queryEmbeddings, keys, links).map { nearest ->
            if (nearest == null) 1.0 else ln(1.0 + totalPoints.toDouble() / linkCounts.getValue(nearest.id))
        }
    }

    /**
     * @param rarities see [rarities]
     * @param links all links of the candidate [keys]
     * @return score by memory point id
     */
    fun scoreByKeys(
        queryEmbeddings: List<FloatArray>,
        rarities: List<Double>,
        keys: Collection<MemoryKey>,
        links: Collection<MemoryLink>,
    ): Map<UUID, Double> {
        val linksByKey = links.groupBy { it.memoryKeyId }
        return sumBestMatches(rarities, queryEmbeddings.map { query ->
            keys.flatMap { key ->
                val embedding = key.embedding ?: return@flatMap emptyList()
                val similarity = cosineSimilarity(query, embedding)
                linksByKey[key.id].orEmpty().map { it.memoryPointId to similarity * it.weight }
            }
        })
    }

    /**
     * @param rarities see [rarities]
     * @param matches points with a similar text for every query embedding
     * @param weights weight by memory point id
     * @return score by memory point id
     */
    fun scoreByText(
        rarities: List<Double>,
        matches: List<List<MemoryPointMatch>>,
        weights: Map<UUID, Double>,
    ): Map<UUID, Double> = sumBestMatches(rarities, matches.map { points ->
        points.map { it.pointId to it.similarity * weights.getValue(it.pointId) }
    })

    /**
     * Finds the closest linked key for every query embedding.
     */
    fun nearestKeys(
        queryEmbeddings: List<FloatArray>,
        keys: Collection<MemoryKey>,
        links: Collection<MemoryLink>,
    ): List<MemoryKey?> {
        val linkedKeyIds = links.map { it.memoryKeyId }.toSet()
        val linkedKeys = keys.filter { it.id in linkedKeyIds && it.embedding != null }
        return queryEmbeddings.map { query -> linkedKeys.maxByOrNull { cosineSimilarity(query, it.embedding!!) } }
    }

    /**
     * Lowers scores of points that share keys with the ones already seen, so that new names and topics come up.
     * A point loses half of its score at most: it can still be the best answer to the query.
     *
     * @param keysByPoint ids of linked keys by memory point id
     * @param seenKeys keys of the seen points, except for the ones the query is about
     */
    fun preferUnseen(
        scores: Map<UUID, Double>,
        keysByPoint: Map<UUID, Set<UUID>>,
        seenKeys: Set<UUID>,
    ): Map<UUID, Double> = scores.mapValues { (pointId, score) ->
        val keys = keysByPoint[pointId].orEmpty()
        if (keys.isEmpty()) score else score * (1 - 0.5 * keys.count { it in seenKeys } / keys.size)
    }

    /**
     * Takes items from both rankings in turn, starting with [first], until there are [limit] distinct ones.
     * When one ranking runs out, the rest comes from the other.
     */
    fun <T> merge(first: List<T>, second: List<T>, limit: Int): List<T> {
        val interleaved = (0 until max(first.size, second.size)).flatMap {
            listOfNotNull(first.getOrNull(it), second.getOrNull(it))
        }
        return interleaved.distinct().take(limit)
    }

    private fun sumBestMatches(rarities: List<Double>, matches: List<List<Pair<UUID, Double>>>): Map<UUID, Double> {
        val scores = mutableMapOf<UUID, Double>()
        rarities.zip(matches).forEach { (rarity, pointMatches) ->
            pointMatches
                .groupBy({ it.first }, { max(0.0, it.second) })
                .forEach { (pointId, values) -> scores.merge(pointId, rarity * values.max(), Double::plus) }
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
