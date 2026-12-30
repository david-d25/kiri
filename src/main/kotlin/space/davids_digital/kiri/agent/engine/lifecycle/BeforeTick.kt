package space.davids_digital.kiri.agent.engine.lifecycle

/**
 * Marks a method to be called before every request to the model. It is the right moment to add frames in the
 * background: frames added while the model is responding end up before its reasoning, which some providers reject.
 *
 * The request waits for the method, so it has to limit its own time.
 *
 * Methods may declare a [space.davids_digital.kiri.agent.frame.FrameBuffer] parameter, the same as for [OnAgentWake].
 */
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.FUNCTION)
annotation class BeforeTick
