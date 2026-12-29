package space.davids_digital.kiri.service

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import space.davids_digital.kiri.model.EmbeddingModel
import space.davids_digital.kiri.model.MemoryKey
import space.davids_digital.kiri.model.MemoryLink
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
    fun `order of links, keys and query embeddings does not affect scores`() {
        val expected = score(listOf(cat, date), links)
        repeat(20) {
            val actual = MemoryScoring.score(
                listOf(cat, date).shuffled().map { it.embedding },
                listOf(cat, date, unrelated).shuffled(),
                links.shuffled(),
                totalPoints,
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
        val scores = score(listOf(cat), listOf(link(date, dateOnly)))
        assertEquals(setOf(dateOnly), scores.keys)
        assertTrue(score(listOf(cat), emptyList()).isEmpty())
    }

    private fun score(query: List<MemoryKey>, links: List<MemoryLink>) =
        MemoryScoring.score(query.map { it.embedding }, listOf(cat, date, unrelated), links, totalPoints)

    private fun key(text: String, vararg embedding: Float) =
        MemoryKey(UUID.randomUUID(), text, EMBEDDING_MODEL, embedding)

    private fun link(key: MemoryKey, pointId: UUID, weight: Double = 0.05) =
        MemoryLink(key.id, pointId, weight, NOW)

    private companion object {
        val NOW: ZonedDateTime = ZonedDateTime.parse("2026-01-02T00:00:00Z")
        val EMBEDDING_MODEL = EmbeddingModel(1, "test", "test", 3)
    }
}
