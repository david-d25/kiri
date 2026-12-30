package space.davids_digital.kiri.agent.memory.background

import jakarta.annotation.PostConstruct
import jakarta.annotation.PreDestroy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import space.davids_digital.kiri.agent.engine.InstructionsContributor
import space.davids_digital.kiri.agent.engine.lifecycle.BeforeTick
import space.davids_digital.kiri.agent.engine.lifecycle.LifecycleHookProvider
import space.davids_digital.kiri.agent.frame.DataFrame
import space.davids_digital.kiri.agent.frame.Frame
import space.davids_digital.kiri.agent.frame.FrameBuffer
import space.davids_digital.kiri.agent.frame.ToolCallFrame
import space.davids_digital.kiri.agent.frame.dsl.dataFrameContent
import space.davids_digital.kiri.agent.memory.MemoryRenderer
import space.davids_digital.kiri.model.MemoryPoint
import space.davids_digital.kiri.orm.service.SettingOrmService
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * Reads frames along with the main agent and recalls memories for it.
 *
 * The two agents don't know about each other and share only the [FrameBuffer]. Recalling runs in parallel; the main
 * agent waits for it a limited time and only when it is about to react to something new. With the feature flag off,
 * this module does nothing.
 */
@Component
class MemoryAgent(
    private val frames: FrameBuffer,
    private val frameTextRenderer: FrameTextRenderer,
    private val memoryRenderer: MemoryRenderer,
    private val recall: MemoryRecall,
    private val prompts: MemoryAgentPrompts,
    settings: SettingOrmService,
) : LifecycleHookProvider, InstructionsContributor {
    private class Pass(val memories: Deferred<List<MemoryPoint>>) {
        val startedAt = TimeSource.Monotonic.markNow()
    }

    private companion object {
        const val FRAME_TAG = "memories"
        const val MEMORY_TOOL_PREFIX = "memory_"

        /** Frames of the engine itself. */
        val SERVICE_TAGS = setOf("system", "sleep", "current_time", "assistant", FRAME_TAG)

        /** Confirmations like "ok" and "sent" are not worth a pass, they wait for something bigger to come. */
        const val MIN_NEWS_LENGTH = 20

        /** Memories that come later than that are about something the agent has already dealt with. */
        val PASS_LIFETIME = 60.seconds
    }

    private val log = LoggerFactory.getLogger(javaClass)
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val enabled by settings.declareBoolean("agent.memoryAgent.enabled", false)
    private val maxWaitMs by settings.declareLong("agent.memoryAgent.maxWaitMs", 2500)

    private val lock = Any()
    private val processedFrameIds = mutableSetOf<String>()
    private val passes = mutableListOf<Pass>()

    @PostConstruct
    private fun init() {
        scope.launch {
            frames.updates.conflate().collect {
                try {
                    // Tool calls appear in the buffer before they are finished, so they wait for the next tick
                    if (enabled) startPass { it is DataFrame }
                } catch (e: Exception) {
                    log.error("Failed to start recalling", e)
                }
            }
        }
    }

    @PreDestroy
    private fun shutdown() {
        scope.cancel()
    }

    override fun getAdditionalInstructions(): String? = if (enabled) prompts.core else null

    @BeforeTick
    suspend fun remind() {
        if (!enabled) {
            reset()
            return
        }
        val pass = startPass { true }
        if (pass != null) {
            withTimeoutOrNull(maxWaitMs.milliseconds) { pass.memories.join() }
        }
        deliver()
    }

    /**
     * Starts recalling for the frames that nobody has looked at yet.
     *
     * @return null if there is nothing new
     */
    private fun startPass(filter: (Frame) -> Boolean): Pass? = synchronized(lock) {
        val all = frames.snapshot().frames
        processedFrameIds.retainAll(all.map { it.id }.toSet())
        val news = all.filter { it.id !in processedFrameIds && isInformative(it) && filter(it) }
        if (news.sumOf { frameTextRenderer.contentOf(it).trim().length } < MIN_NEWS_LENGTH) return null
        val context = all.filter { it.id in processedFrameIds }
        processedFrameIds += news.map { it.id }

        val contextText = frameTextRenderer.render(context)
        val newsText = frameTextRenderer.render(news)
        val pass = Pass(scope.async { recall(contextText, newsText) })
        passes += pass
        pass
    }

    private fun isInformative(frame: Frame) = when (frame) {
        is DataFrame -> frame.tag !in SERVICE_TAGS
        is ToolCallFrame -> !frame.toolUse.name.startsWith(MEMORY_TOOL_PREFIX)
        else -> false
    }

    private suspend fun recall(context: String, news: String): List<MemoryPoint> {
        val startedAt = TimeSource.Monotonic.markNow()
        return try {
            val result = recall.recall(context, news, isKnown = { isInBuffer(it) })
            log.info(
                "Recalled {} of {} memories by {} queries in {} ms",
                result.picked.size, result.candidates.size, result.queries.size, startedAt.elapsedNow().inWholeMilliseconds
            )
            result.picked
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("Failed to recall memories", e)
            emptyList()
        }
    }

    /**
     * Shows finished results to the main agent.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun deliver() {
        val finished = synchronized(lock) {
            passes.filter { it.startedAt.elapsedNow() > PASS_LIFETIME }.forEach { it.memories.cancel() }
            passes.removeAll { it.memories.isCancelled }
            passes.filter { it.memories.isCompleted }.also(passes::removeAll)
        }
        // Another pass may have already shown the same memory
        val memories = finished.flatMap { it.memories.getCompleted() }.distinctBy { it.id }.filterNot(::isInBuffer)
        if (memories.isEmpty()) return
        val text = memoryRenderer.render(memories)
        frames.addStatic {
            tag = FRAME_TAG
            content = dataFrameContent { text(text) }
        }
    }

    private fun isInBuffer(point: MemoryPoint) = frames.snapshot().frames.any { frame ->
        val mayContainMemories = (frame is DataFrame && frame.tag == FRAME_TAG) ||
                (frame is ToolCallFrame && frame.toolUse.name.startsWith(MEMORY_TOOL_PREFIX))
        mayContainMemories && memoryRenderer.isRenderedIn(frameTextRenderer.contentOf(frame), point.id)
    }

    private fun reset() = synchronized(lock) {
        passes.forEach { it.memories.cancel() }
        passes.clear()
        processedFrameIds.clear()
    }
}
