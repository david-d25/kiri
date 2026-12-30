package space.davids_digital.kiri.service

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.Mockito.anyInt
import org.mockito.Mockito.eq
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import space.davids_digital.kiri.integration.openai.OpenaiEmbeddingService
import space.davids_digital.kiri.model.MemoryKey
import space.davids_digital.kiri.model.MemoryPoint
import space.davids_digital.kiri.orm.service.EmbeddingModelOrmService
import space.davids_digital.kiri.orm.service.MemoryOrmService
import java.time.ZonedDateTime
import java.util.UUID

/** Memory has to keep working while the embedding service is unavailable. */
class MemoryServiceTest {
    private val orm = mock(MemoryOrmService::class.java)
    private val unavailableEmbeddingService = mock(OpenaiEmbeddingService::class.java) {
        throw OpenaiEmbeddingService.ServiceDisabledException()
    }
    private val service = MemoryService(orm, unavailableEmbeddingService, mock(EmbeddingModelOrmService::class.java))

    @Test
    fun `keys are stored without embeddings`(): Unit = runBlocking {
        val key = MemoryKey(UUID.randomUUID(), "Eva", embeddingModel = null, embedding = null)
        `when`(orm.saveMemoryKey("Eva", null, null)).thenReturn(key)
        assertEquals(listOf(key), service.getOrCreateKeys(listOf("Eva", "Eva")))
    }

    @Test
    fun `search falls back to literal matches, the ones with more terms first`(): Unit = runBlocking {
        val old = point(year = 2025)
        val new = point(year = 2026)
        val both = point(year = 2024)
        `when`(orm.findMemoryPointIdsByTextOrKeyContaining(eq("Eva") ?: "", anyInt()))
            .thenReturn(listOf(new.id, old.id, both.id))
        `when`(orm.findMemoryPointIdsByTextOrKeyContaining(eq("cat") ?: "", anyInt())).thenReturn(listOf(both.id))
        `when`(orm.getMemoryPointsByIds(setOf(new.id, old.id, both.id))).thenReturn(listOf(old, new, both))

        val result = service.search(listOf("Eva", "cat"), 2)

        assertTrue(result.literal)
        assertEquals(listOf(both, new), result.memories.map { it.point })
    }

    @Test
    fun `literal search leaves out negative keys`(): Unit = runBlocking {
        val aboutEva = point(year = 2026)
        val other = point(year = 2025)
        `when`(orm.findMemoryPointIdsByTextOrKeyContaining(eq("chat") ?: "", anyInt()))
            .thenReturn(listOf(aboutEva.id, other.id))
        `when`(orm.findMemoryPointIdsByTextOrKeyContaining(eq("Eva") ?: "", anyInt())).thenReturn(listOf(aboutEva.id))
        `when`(orm.getMemoryPointsByIds(setOf(other.id))).thenReturn(listOf(other))

        val result = service.search(listOf("chat"), 2, negativeKeys = listOf("Eva"))

        assertEquals(listOf(other), result.memories.map { it.point })
    }

    @Test
    fun `ids that are not hexadecimal match nothing`() {
        listOf("", "%", "_", "zzz").forEach { assertEquals(emptyList<UUID>(), service.resolveMemoryPointIdFromHex(it)) }
        verifyNoInteractions(orm)
    }

    private fun point(year: Int) =
        MemoryPoint(UUID.randomUUID(), "Memory of $year", ZonedDateTime.parse("$year-01-01T00:00:00Z"))
}
