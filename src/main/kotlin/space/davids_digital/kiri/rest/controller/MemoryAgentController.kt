package space.davids_digital.kiri.rest.controller

import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import space.davids_digital.kiri.agent.memory.background.MemoryAgentPrompts

@RestController
@RequestMapping("/memory-agent")
class MemoryAgentController(private val prompts: MemoryAgentPrompts) {
    /**
     * Prompts used while the corresponding settings are empty.
     */
    @GetMapping("/built-in-prompts")
    fun getBuiltInPrompts(): MemoryAgentPrompts.Prompts = prompts.builtIn
}
