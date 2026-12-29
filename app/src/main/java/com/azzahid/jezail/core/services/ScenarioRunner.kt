package com.azzahid.jezail.core.services

import kotlinx.coroutines.withTimeoutOrNull

/**
 * One step of a scenario: an operation to perform against the target, with how long to wait for it to finish before
 * the step is recorded as timed out. An assertion step performs no action; it only checks something already true.
 */
internal sealed class ScenarioOperation {
    /** Launch, or bring to the foreground, the scenario's target app. */
    data object Launch : ScenarioOperation()
    /** Send an explicit intent by action name, with no further routing: what it does is the environment's own. */
    data class SendIntent(val action: String) : ScenarioOperation()
    /** Wait, doing nothing, for its own sake (letting a UI settle) rather than for a result. */
    data class Wait(val millis: Long) : ScenarioOperation()
    /** Check a named condition the environment can evaluate (e.g. "process running", "notification posted"). */
    data class Assert(val condition: String) : ScenarioOperation()
}

internal data class ScenarioStep(val operation: ScenarioOperation, val timeoutMillis: Long = 5_000) {
    init {
        require(timeoutMillis > 0) { "Step timeout must be positive" }
    }
}

internal data class Scenario(val name: String, val steps: List<ScenarioStep>)

/** A named, pre-reviewed live scenario. The native UI exposes only this finite operation catalog. */
internal data class LiveScenarioDefinition(
    val id: String,
    val title: String,
    val description: String,
    val scenario: Scenario,
)

/**
 * Safe live scenarios for the currently recorded target. They only launch the selected package, wait and check
 * whether Android exposes its process. No arbitrary intents, shell commands, input injection or settings changes.
 */
internal object LiveScenarioCatalog {
    val all = listOf(
        LiveScenarioDefinition(
            "launch_visibility", "Launch visibility",
            "Launch the selected app, allow it to settle, then check whether its process is visible.",
            Scenario("Launch visibility", listOf(
                ScenarioStep(ScenarioOperation.Assert("launch_intent_available"), 2_000),
                ScenarioStep(ScenarioOperation.Launch, 10_000),
                ScenarioStep(ScenarioOperation.Wait(1_500), 2_500),
                ScenarioStep(ScenarioOperation.Assert("process_visible"), 5_000),
            )),
        ),
        LiveScenarioDefinition(
            "relaunch_visibility", "Repeated launch",
            "Launch the selected app twice with a short pause, then check process visibility.",
            Scenario("Repeated launch", listOf(
                ScenarioStep(ScenarioOperation.Launch, 10_000),
                ScenarioStep(ScenarioOperation.Wait(1_000), 2_000),
                ScenarioStep(ScenarioOperation.Launch, 10_000),
                ScenarioStep(ScenarioOperation.Wait(1_500), 2_500),
                ScenarioStep(ScenarioOperation.Assert("process_visible"), 5_000),
            )),
        ),
        LiveScenarioDefinition(
            "settled_launch", "Settled launch",
            "Launch the selected app, wait five seconds, then check process visibility.",
            Scenario("Settled launch", listOf(
                ScenarioStep(ScenarioOperation.Launch, 10_000),
                ScenarioStep(ScenarioOperation.Wait(5_000), 6_000),
                ScenarioStep(ScenarioOperation.Assert("process_visible"), 5_000),
            )),
        ),
    )

    fun find(id: String): LiveScenarioDefinition? = all.firstOrNull { it.id == id }
}

internal enum class StepOutcome { PASSED, FAILED, TIMED_OUT }

internal data class StepResult(val step: ScenarioStep, val outcome: StepOutcome, val detail: String? = null)

/** Why a [ScenarioRunner] stopped before every step ran. */
internal enum class ScenarioEnd { COMPLETED, CANCELLED, STEP_FAILED }

internal data class ScenarioResult(val scenario: Scenario, val steps: List<StepResult>, val end: ScenarioEnd) {
    val passed: Boolean get() = end == ScenarioEnd.COMPLETED && steps.all { it.outcome == StepOutcome.PASSED }
}

/**
 * What a [ScenarioRunner] needs from its surroundings, as plain operations so it can be driven by a fake in a JVM
 * test. A real environment (not written yet: it needs a fixture app to drive, see P5.1) would wrap intent sending,
 * process/UI queries and a clock.
 */
internal interface ScenarioEnvironment {
    /** True while the run should continue; checked between steps so cancellation takes effect promptly. */
    fun active(): Boolean
    suspend fun perform(operation: ScenarioOperation): StepOutcome
    suspend fun pause(millis: Long)
}

/**
 * Runs a [Scenario]'s steps in order against an [ScenarioEnvironment], stopping at the first failure or the moment
 * [ScenarioEnvironment.active] turns false. Each step's timeout bounds the complete operation, including waits.
 * Parent coroutine cancellation is allowed to propagate; only this step's own timeout becomes [StepOutcome.TIMED_OUT].
 */
internal class ScenarioRunner(private val env: ScenarioEnvironment) {
    suspend fun run(scenario: Scenario): ScenarioResult {
        val results = mutableListOf<StepResult>()
        for (step in scenario.steps) {
            if (!env.active()) return ScenarioResult(scenario, results, ScenarioEnd.CANCELLED)
            val outcome = withTimeoutOrNull(step.timeoutMillis) {
                if (step.operation is ScenarioOperation.Wait) {
                    env.pause(step.operation.millis)
                    StepOutcome.PASSED
                } else {
                    env.perform(step.operation)
                }
            } ?: StepOutcome.TIMED_OUT
            results += StepResult(step, outcome)
            if (outcome != StepOutcome.PASSED) return ScenarioResult(scenario, results, ScenarioEnd.STEP_FAILED)
        }
        return ScenarioResult(scenario, results, ScenarioEnd.COMPLETED)
    }
}
