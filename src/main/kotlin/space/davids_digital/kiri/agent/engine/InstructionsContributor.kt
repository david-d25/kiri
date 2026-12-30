package space.davids_digital.kiri.agent.engine

/**
 * A module that explains itself to the agent. Its text is added after the instructions set in the admin UI.
 */
interface InstructionsContributor {
    /** @return null if there is nothing to add */
    fun getAdditionalInstructions(): String?
}
