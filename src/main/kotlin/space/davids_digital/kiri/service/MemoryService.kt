package space.davids_digital.kiri.service

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import space.davids_digital.kiri.integration.openai.OpenaiEmbeddingService
import space.davids_digital.kiri.model.EmbeddingModel
import space.davids_digital.kiri.model.MemoryImportance
import space.davids_digital.kiri.model.MemoryKey
import space.davids_digital.kiri.model.MemoryPoint
import space.davids_digital.kiri.model.MemoryPointMatch
import space.davids_digital.kiri.model.ScoredMemoryPoint
import space.davids_digital.kiri.orm.service.EmbeddingModelOrmService
import space.davids_digital.kiri.orm.service.MemoryOrmService
import java.time.ZonedDateTime
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

@Service
class MemoryService(
    private val orm: MemoryOrmService,
    private val openAiEmbeddingService: OpenaiEmbeddingService,
    private val embeddingModelOrmService: EmbeddingModelOrmService
) {
    private val log = LoggerFactory.getLogger(javaClass)

    val decayRate: Double = 0.99
    val minWeight: Double = 0.01
    val maxWeight: Double = 2.0

    companion object {
        private const val EMBEDDING_MODEL = "text-embedding-3-large"
        private const val EMBEDDING_DIMENSIONS = 2000

        /** Keeps the text within the input limit of the embedding model. */
        private const val MAX_EMBEDDED_TEXT_LENGTH = 8000

        /** Candidates per term, has to be enough to notice memories that contain several terms. */
        private const val LITERAL_SEARCH_SIZE = 200

        /** Candidates per term. The vector index doesn't return more, see `hnsw.ef_search` in MemoryKeyRepository. */
        private const val MAX_CANDIDATES = 200

        /** Enough to cover different spellings of the same topic. */
        private const val TOPIC_KEYS = 12

        /** For memories created in the admin UI without any keys. */
        private val NO_LINKS_WEIGHT = MemoryImportance.NORMAL.weight
    }

    private fun getEmbeddingModel(): EmbeddingModel =
        embeddingModelOrmService.getOrCreate(EMBEDDING_MODEL, "openai", EMBEDDING_DIMENSIONS)

    /**
     * Creates embeddings for the given texts without persisting any keys in the database.
     * Use this for read-only operations like semantic search.
     */
    suspend fun createEmbeddings(texts: List<String>): List<FloatArray> {
        if (texts.isEmpty()) return emptyList()
        return openAiEmbeddingService.createEmbeddings(EMBEDDING_MODEL, texts, EMBEDDING_DIMENSIONS)
    }

    /**
     * Returns keys to link a memory to. If the embedding service is unavailable, they are still created and
     * get their embeddings later from [MemoryEmbeddingBackfill].
     */
    suspend fun getOrCreateKeys(texts: List<String>): List<MemoryKey> {
        return try {
            getOrCreateEmbeddedKeys(texts)
        } catch (e: Exception) {
            log.warn("Failed to embed memory keys, storing them without embeddings", e)
            texts.distinct().map { orm.saveMemoryKey(it, embedding = null, embeddingModelId = null) }
        }
    }

    /**
     * Query terms are stored as keys too, without links, to not compute the embedding of the same term again.
     */
    private suspend fun getOrCreateEmbeddedKeys(texts: List<String>): List<MemoryKey> {
        val existing = texts.distinct().associateWith { orm.getMemoryKeyByText(it) }
        val embedded = embedKeyTexts(existing.filterValues { it?.embedding == null }.keys.toList())
        return existing.map { (text, key) -> embedded[text] ?: key!! }
    }

    private suspend fun embedKeyTexts(texts: List<String>): Map<String, MemoryKey> {
        if (texts.isEmpty()) return emptyMap()
        val embeddings = createEmbeddings(texts)
        val model = getEmbeddingModel()
        return texts.zip(embeddings).associate { (text, embedding) ->
            text to orm.saveMemoryKey(text, embedding, model.id)
        }
    }

    suspend fun embedKeys(keys: List<MemoryKey>) {
        embedKeyTexts(keys.map { it.keyText })
    }

    suspend fun getOrCreatePoint(text: String): MemoryPoint {
        val point = orm.getOrCreateMemoryPoint(text)
        try {
            embedPoints(listOf(point))
        } catch (e: Exception) {
            // Picked up later by MemoryEmbeddingBackfill
            log.warn("Failed to embed the text of memory {}", point.id, e)
        }
        return point
    }

    /**
     * Makes the given points searchable by their text.
     */
    suspend fun embedPoints(points: List<MemoryPoint>) {
        val embeddings = createEmbeddings(points.map { it.value.take(MAX_EMBEDDED_TEXT_LENGTH) })
        val model = getEmbeddingModel()
        points.zip(embeddings).forEach { (point, embedding) ->
            orm.saveMemoryPointEmbedding(point, model.id, embedding)
        }
    }

    @Transactional
    fun remember(
        keys: List<MemoryKey>,
        point: MemoryPoint,
        timestamp: ZonedDateTime,
        importance: MemoryImportance = MemoryImportance.NORMAL,
    ) {
        keys.forEach { key ->
            orm.upsertMemoryLink(
                memoryKeyId = key.id,
                memoryPointId = point.id,
                weight = importance.weight,
                timestamp = timestamp
            )
        }
    }

    /**
     * @property literal true if the embedding service was unavailable and memories were matched literally
     */
    data class SearchResult(val memories: List<ScoredMemoryPoint>, val literal: Boolean)

    /**
     * @param seen memories to skip. The ones similar to them are ranked lower.
     */
    suspend fun search(terms: List<String>, limit: Int, seen: Set<java.util.UUID> = emptySet()): SearchResult {
        val keys = try {
            getOrCreateEmbeddedKeys(terms)
        } catch (e: Exception) {
            log.warn("Failed to embed the query, falling back to literal search", e)
            return SearchResult(searchLiterally(terms, limit, seen), literal = true)
        }
        return SearchResult(retrieveByEmbeddings(keys.map { it.embedding!! }, limit, seen), literal = false)
    }

    /**
     * Finds memories that contain the terms as they are written. The ones with more terms come first, then newer ones.
     */
    private fun searchLiterally(
        terms: List<String>,
        limit: Int,
        seen: Set<java.util.UUID>,
    ): List<ScoredMemoryPoint> {
        val matchedTerms = terms.distinct()
            .flatMap { orm.findMemoryPointIdsByTextOrKeyContaining(it, LITERAL_SEARCH_SIZE) }
            .filter { it !in seen }
            .groupingBy { it }
            .eachCount()
        return orm.getMemoryPointsByIds(matchedTerms.keys)
            .map { ScoredMemoryPoint(it, matchedTerms.getValue(it.id).toDouble()) }
            .sortedWith(compareByDescending<ScoredMemoryPoint> { it.score }.thenByDescending { it.point.createdAt })
            .take(limit)
    }

    /**
     * Retrieves memory points by raw embeddings without persisting any keys.
     * The result is a mix of the best matches by keys and by text, see [MemoryScoring].
     *
     * @param seen memories to skip. The ones similar to them are ranked lower.
     */
    @Transactional(readOnly = true)
    fun retrieveByEmbeddings(
        embeddings: List<FloatArray>,
        limit: Int,
        seen: Set<java.util.UUID> = emptySet(),
    ): List<ScoredMemoryPoint> {
        // To avoid missing high-weight links that are slightly more distant.
        val expandedLimit = (ceil(limit * maxWeight).toInt() + seen.size).coerceAtMost(max(limit, MAX_CANDIDATES))

        val candidateKeys = embeddings
            .flatMap { orm.findNearestLinkedMemoryKeys(it, expandedLimit) }
            .distinctBy { it.id }
        val keyLinks = orm.getMemoryLinksByMemoryKeys(candidateKeys.map { it.id })
        val rarities = MemoryScoring.rarities(embeddings, candidateKeys, keyLinks, orm.countMemoryPoints())
        val allScoresByKeys = MemoryScoring.scoreByKeys(embeddings, rarities, candidateKeys, keyLinks)

        val textMatches = embeddings.map { orm.findNearestMemoryPoints(it, expandedLimit) }
        val allScoresByText = MemoryScoring.scoreByText(rarities, textMatches, getPointWeights(textMatches))

        val topicKeyIds = MemoryScoring.nearestKeys(embeddings, candidateKeys, keyLinks).mapNotNull { it?.id }.toSet()
        val scoresByKeys = skipSeen(allScoresByKeys, seen, topicKeyIds)
        val scoresByText = skipSeen(allScoresByText, seen, topicKeyIds)

        val points = orm.getMemoryPointsByIds(scoresByKeys.keys + scoresByText.keys).associateBy { it.id }
        fun rank(scores: Map<java.util.UUID, Double>) = scores.keys
            .mapNotNull(points::get)
            // Points that share a key often tie, so recency decides instead of the order of rows in the database.
            .sortedWith(compareByDescending<MemoryPoint> { scores[it.id] }.thenByDescending { it.createdAt })

        return MemoryScoring.merge(rank(scoresByKeys), rank(scoresByText), limit).map {
            ScoredMemoryPoint(it, max(scoresByKeys[it.id] ?: 0.0, scoresByText[it.id] ?: 0.0))
        }
    }

    /**
     * @param topicKeyIds keys the query is about. Sharing them with a seen memory doesn't make a memory similar to it.
     */
    private fun skipSeen(
        scores: Map<java.util.UUID, Double>,
        seen: Set<java.util.UUID>,
        topicKeyIds: Set<java.util.UUID>,
    ): Map<java.util.UUID, Double> {
        if (seen.isEmpty()) return scores
        val keysByPoint = orm.getMemoryLinksByMemoryPoints(scores.keys + seen)
            .groupBy({ it.memoryPointId }, { it.memoryKeyId })
            .mapValues { it.value.toSet() }
        val seenKeys = seen.flatMap { keysByPoint[it].orEmpty() }.toSet() - topicKeyIds
        return MemoryScoring.preferUnseen(scores - seen, keysByPoint, seenKeys)
    }

    /**
     * Finds keys of all memories on the [topic], the most frequent first.
     */
    suspend fun findRelatedKeys(topic: String, limit: Int): List<String> {
        val pointIds = try {
            val embedding = getOrCreateEmbeddedKeys(listOf(topic)).first().embedding!!
            val topicKeys = orm.findNearestLinkedMemoryKeys(embedding, TOPIC_KEYS)
            orm.getMemoryLinksByMemoryKeys(topicKeys.map { it.id }).map { it.memoryPointId }.toSet()
        } catch (e: Exception) {
            log.warn("Failed to embed the topic, falling back to literal search", e)
            orm.findMemoryPointIdsByTextOrKeyContaining(topic, LITERAL_SEARCH_SIZE).toSet()
        }
        val counts = orm.getMemoryLinksByMemoryPoints(pointIds).groupingBy { it.memoryKeyId }.eachCount()
        val keyIds = counts.entries.sortedByDescending { it.value }.take(limit).map { it.key }
        val keys = orm.getMemoryKeysByIds(keyIds).associateBy { it.id }
        return keyIds.mapNotNull { keys[it]?.keyText }
    }

    /** Weight is stored per link, and a text match has no link, so the strongest one of the point is used. */
    private fun getPointWeights(matches: List<List<MemoryPointMatch>>): Map<java.util.UUID, Double> {
        val pointIds = matches.flatten().map { it.pointId }.toSet()
        val weights = orm.getMemoryLinksByMemoryPoints(pointIds)
            .groupBy({ it.memoryPointId }, { it.weight })
            .mapValues { it.value.max() }
        return pointIds.associateWith { weights[it] ?: NO_LINKS_WEIGHT }
    }

    /**
     * For each id in [ids], returns the shortest hex-prefix (without dashes) that is globally unique
     * in the memory_points table, or the full 32-char hex (no dashes) if any collision exists.
     */
    @Transactional(readOnly = true)
    fun resolveShortIds(ids: Collection<java.util.UUID>, prefixLength: Int = 8): Map<java.util.UUID, String> {
        if (ids.isEmpty()) return emptyMap()
        val result = mutableMapOf<java.util.UUID, String>()
        val grouped = ids.groupBy { it.toString().replace("-", "").substring(0, prefixLength) }
        for ((prefix, group) in grouped) {
            val matches = orm.findMemoryPointIdsByHexPrefix(prefix)
            val unique = matches.size <= 1 && group.size == 1
            for (id in group) {
                result[id] = if (unique) prefix else id.toString().replace("-", "")
            }
        }
        return result
    }

    /**
     * Resolves a hex id (with or without dashes, prefix or full) to a single MemoryPoint id.
     * Returns either a single match, an empty list (not found), or a list of candidates (ambiguous).
     */
    @Transactional(readOnly = true)
    fun resolveMemoryPointIdFromHex(hex: String): List<java.util.UUID> {
        val normalized = hex.replace("-", "").lowercase()
        // Anything else could be a wildcard for the search by prefix
        if (normalized.isEmpty() || normalized.any { it !in '0'..'9' && it !in 'a'..'f' }) return emptyList()
        if (normalized.length == 32) {
            val full = buildString {
                append(normalized, 0, 8); append('-')
                append(normalized, 8, 12); append('-')
                append(normalized, 12, 16); append('-')
                append(normalized, 16, 20); append('-')
                append(normalized, 20, 32)
            }
            val uuid = runCatching { java.util.UUID.fromString(full) }.getOrNull() ?: return emptyList()
            return if (orm.getMemoryPoint(uuid) != null) listOf(uuid) else emptyList()
        }
        return orm.findMemoryPointIdsByHexPrefix(normalized)
    }

    @Transactional
    fun forget(id: java.util.UUID) {
        orm.deleteMemoryPoint(id)
    }

    @Transactional
    fun decayMemory() {
        val links = orm.getAllMemoryLinks()
        val now = ZonedDateTime.now()

        for (link in links) {
            val maxElapsed = 60 * 60 // 1 hour
            val elapsedSeconds = max(1L, now.toEpochSecond() - link.lastUpdatedAt.toEpochSecond())
            val effectiveElapsed = min(elapsedSeconds, maxElapsed.toLong())
            val decayed = link.weight * decayRate.pow(effectiveElapsed.toDouble())
            val clamped = clamp(decayed)

            orm.upsertMemoryLink(
                memoryKeyId = link.memoryKeyId,
                memoryPointId = link.memoryPointId,
                weight = clamped,
                timestamp = now
            )
        }
    }

    private fun clamp(weight: Double): Double {
        return min(maxWeight, max(minWeight, weight))
    }
}
