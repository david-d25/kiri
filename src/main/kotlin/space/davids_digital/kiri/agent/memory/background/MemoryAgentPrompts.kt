package space.davids_digital.kiri.agent.memory.background

import org.springframework.stereotype.Component
import space.davids_digital.kiri.orm.service.SettingOrmService

/**
 * Prompts are editable in the admin UI. An empty setting means the built-in prompt, so that an update can improve it.
 */
@Component
class MemoryAgentPrompts(settings: SettingOrmService) {
    data class Prompts(val queries: String, val select: String, val core: String)

    private val queriesSetting by settings.declareString("agent.memoryAgent.prompts.queries", "")
    private val selectSetting by settings.declareString("agent.memoryAgent.prompts.select", "")
    private val coreSetting by settings.declareString("agent.memoryAgent.prompts.core", "")

    val builtIn = Prompts(load("queries"), load("select"), load("core"))

    /** Tells the memory agent how to write queries. */
    val queries get() = queriesSetting.ifBlank { builtIn.queries }

    /** Tells the memory agent how to choose from the found memories. */
    val select get() = selectSetting.ifBlank { builtIn.select }

    /** Tells the main agent where memories come from. */
    val core get() = coreSetting.ifBlank { builtIn.core }

    private fun load(name: String): String {
        val path = "/prompts/memory-agent/$name.md"
        return checkNotNull(javaClass.getResource(path)) { "$path not found" }.readText().trim()
    }
}
