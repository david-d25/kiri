package space.davids_digital.kiri.service

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import space.davids_digital.kiri.model.EmbeddingModel
import space.davids_digital.kiri.model.MemoryKey
import space.davids_digital.kiri.model.MemoryLink
import space.davids_digital.kiri.model.MemoryPointMatch
import java.time.ZonedDateTime
import java.util.UUID

class MemoryScoringTest {
    private val totalPoints = 1000L

    private val cat = key("Ginger the cat", 1f, 0.2f, 0f)
    private val date = key("January 2nd", 0f, 0.2f, 1f)
    private val unrelated = key("Berlin", 0f, 1f, 0f)

    private val catAndDate = UUID.randomUUID()
    private val catOnly = UUID.randomUUID()
    private val dateOnly = UUID.randomUUID()

    /** The date is a common key: many other memories are linked to it as well. */
    private val links = listOf(
        link(cat, catAndDate),
        link(date, catAndDate),
        link(cat, catOnly),
        link(date, dateOnly),
    ) + List(50) { link(date, UUID.randomUUID()) }

    @Test
    fun `points sharing keys with the seen ones are lowered, but not more than by half`() {
        val (seenKey, newKey) = List(2) { UUID.randomUUID() }
        val points = List(4) { UUID.randomUUID() }
        val keysByPoint = mapOf(
            points[0] to setOf(newKey),
            points[1] to setOf(newKey, seenKey),
            points[2] to setOf(seenKey),
        )
        val scores = MemoryScoring.preferUnseen(points.associateWith { 1.0 }, keysByPoint, setOf(seenKey))
        assertEquals(listOf(1.0, 0.75, 0.5, 1.0), points.map(scores::getValue))
    }

    @Nested
    inner class ByKeys {
        @Test
        fun `order of links, keys and query embeddings does not affect scores`() {
            val expected = score(listOf(cat, date), links)
            repeat(20) {
                val actual = score(
                    listOf(cat, date).shuffled(),
                    links.shuffled(),
                    listOf(cat, date, unrelated).shuffled(),
                )
                assertEquals(expected.keys, actual.keys)
                expected.forEach { (id, score) -> assertEquals(score, actual.getValue(id), 1e-9) }
            }
        }

        @Test
        fun `matching both terms beats matching one, and a rare term beats a common one`() {
            val scores = score(listOf(cat, date), links)
            assertTrue(scores.getValue(catAndDate) > scores.getValue(catOnly))
            assertTrue(scores.getValue(catOnly) > scores.getValue(dateOnly))
        }

        @Test
        fun `an additional unrelated key does not lower the score`() {
            val before = score(listOf(cat, date), links).getValue(catAndDate)
            val after = score(listOf(cat, date), links + link(unrelated, catAndDate)).getValue(catAndDate)
            assertEquals(before, after, 1e-9)
        }

        @Test
        fun `an exact match on a common key beats a distant match on a rare one`() {
            val scores = score(listOf(date), links)
            assertTrue(scores.getValue(dateOnly) > scores.getValue(catOnly))
        }

        @Test
        fun `score is proportional to link weight`() {
            val strong = UUID.randomUUID()
            val weak = UUID.randomUUID()
            val scores = score(listOf(cat), listOf(link(cat, strong, 1.0), link(cat, weak, 0.5)))
            assertEquals(scores.getValue(strong) / 2, scores.getValue(weak), 1e-9)
        }

        @Test
        fun `keys without links are ignored`() {
            assertEquals(setOf(dateOnly), score(listOf(cat), listOf(link(date, dateOnly))).keys)
            assertTrue(score(listOf(cat), emptyList()).isEmpty())
        }
    }

    @Nested
    inner class ByText {
        @Test
        fun `matches of all query terms are added up and scaled by rarity and weight`() {
            val scores = MemoryScoring.scoreByText(
                rarities = listOf(2.0, 3.0),
                matches = listOf(
                    listOf(MemoryPointMatch(catAndDate, 0.5), MemoryPointMatch(catOnly, 0.6)),
                    listOf(MemoryPointMatch(catAndDate, 0.4)),
                ),
                weights = mapOf(catAndDate to 1.0, catOnly to 0.5),
            )
            assertEquals(2.0 * 0.5 + 3.0 * 0.4, scores.getValue(catAndDate), 1e-9)
            assertEquals(2.0 * 0.6 * 0.5, scores.getValue(catOnly), 1e-9)
        }

        @Test
        fun `terms have equal rarity when nothing is linked to any key`() {
            val rarities = MemoryScoring.rarities(listOfNotNull(cat.embedding, date.embedding), listOf(cat), emptyList(), 10)
            assertEquals(listOf(1.0, 1.0), rarities)
        }
    }

    @Nested
    inner class Merge {
        @Test
        fun `takes equally from both rankings`() {
            assertEquals(listOf("k1", "t1", "k2", "t2"), merge(listOf("k1", "k2", "k3"), listOf("t1", "t2", "t3"), 4))
        }

        @Test
        fun `an item found both ways takes one place`() {
            assertEquals(listOf("a", "k2", "t2", "k3"), merge(listOf("a", "k2", "k3"), listOf("a", "t2", "t3"), 4))
        }

        @Test
        fun `one ranking fills the places the other one could not`() {
            assertEquals(listOf("t1", "t2", "t3"), merge(emptyList(), listOf("t1", "t2", "t3", "t4"), 3))
            assertEquals(listOf("k1", "t1", "k2"), merge(listOf("k1", "k2"), listOf("t1"), 6))
        }

        private fun merge(first: List<String>, second: List<String>, limit: Int) =
            MemoryScoring.merge(first, second, limit)
    }

    private fun score(
        query: List<MemoryKey>,
        links: List<MemoryLink>,
        keys: List<MemoryKey> = listOf(cat, date, unrelated),
    ): Map<UUID, Double> {
        val embeddings = query.mapNotNull { it.embedding }
        return MemoryScoring.scoreByKeys(
            embeddings,
            MemoryScoring.rarities(embeddings, keys, links, totalPoints),
            keys,
            links,
        )
    }

    private fun key(text: String, vararg embedding: Float) =
        MemoryKey(UUID.randomUUID(), text, EMBEDDING_MODEL, embedding)

    private fun link(key: MemoryKey, pointId: UUID, weight: Double = 0.05) =
        MemoryLink(key.id, pointId, weight, NOW)

    private companion object {
        val NOW: ZonedDateTime = ZonedDateTime.parse("2026-01-02T00:00:00Z")
        val EMBEDDING_MODEL = EmbeddingModel(1, "test", "test", 3)
    }
}
