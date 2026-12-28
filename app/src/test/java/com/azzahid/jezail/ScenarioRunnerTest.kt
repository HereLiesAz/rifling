package com.azzahid.jezail

import com.azzahid.jezail.core.services.Scenario
import com.azzahid.jezail.core.services.ScenarioEnd
import com.azzahid.jezail.core.services.ScenarioEnvironment
import com.azzahid.jezail.core.services.ScenarioOperation
import com.azzahid.jezail.core.services.ScenarioRunner
import com.azzahid.jezail.core.services.ScenarioStep
import com.azzahid.jezail.core.services.StepOutcome
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeEnvironment(
    private val outcomes: Map<ScenarioOperation, StepOutcome> = emptyMap(),
    private val cancelAfterStep: Int? = null,
    private val operationDelayMillis: Long = 0,
) : ScenarioEnvironment {
    val performed = mutableListOf<ScenarioOperation>()
    val waits = mutableListOf<Long>()
    private var active = true

    override fun active(): Boolean = active

    override suspend fun perform(operation: ScenarioOperation): StepOutcome {
        performed += operation
        if (operationDelayMillis > 0) delay(operationDelayMillis)
        if (cancelAfterStep != null && performed.size >= cancelAfterStep) active = false
        return outcomes[operation] ?: StepOutcome.PASSED
    }

    override suspend fun pause(millis: Long) {
        waits += millis
        if (millis > 0) delay(millis)
    }
}

class ScenarioRunnerTest {
    @Test fun `every step runs and completes when all pass`() = runBlocking {
        val scenario = Scenario(
            "launch and check",
            listOf(ScenarioStep(ScenarioOperation.Launch), ScenarioStep(ScenarioOperation.Assert("process running"))),
        )
        val env = FakeEnvironment()
        val result = ScenarioRunner(env).run(scenario)
        assertEquals(ScenarioEnd.COMPLETED, result.end)
        assertTrue(result.passed)
        assertEquals(listOf(ScenarioOperation.Launch, ScenarioOperation.Assert("process running")), env.performed)
    }

    @Test fun `a wait step pauses without being performed by the environment`() = runBlocking {
        val scenario = Scenario("wait", listOf(ScenarioStep(ScenarioOperation.Wait(1))))
        val env = FakeEnvironment()
        val result = ScenarioRunner(env).run(scenario)
        assertEquals(ScenarioEnd.COMPLETED, result.end)
        assertEquals(listOf(1L), env.waits)
        assertTrue(env.performed.isEmpty())
    }

    @Test fun `a failed step stops the run and later steps never run`() = runBlocking {
        val scenario = Scenario(
            "assert then launch",
            listOf(ScenarioStep(ScenarioOperation.Assert("never true")), ScenarioStep(ScenarioOperation.Launch)),
        )
        val env = FakeEnvironment(outcomes = mapOf(ScenarioOperation.Assert("never true") to StepOutcome.FAILED))
        val result = ScenarioRunner(env).run(scenario)
        assertEquals(ScenarioEnd.STEP_FAILED, result.end)
        assertEquals(1, result.steps.size)
        assertEquals(StepOutcome.FAILED, result.steps[0].outcome)
        assertEquals(listOf(ScenarioOperation.Assert("never true")), env.performed)
    }

    @Test fun `an environment timeout outcome stops the run`() = runBlocking {
        val operation = ScenarioOperation.SendIntent("com.example.ACTION")
        val scenario = Scenario("timeout", listOf(ScenarioStep(operation)))
        val env = FakeEnvironment(outcomes = mapOf(operation to StepOutcome.TIMED_OUT))
        val result = ScenarioRunner(env).run(scenario)
        assertEquals(ScenarioEnd.STEP_FAILED, result.end)
        assertEquals(StepOutcome.TIMED_OUT, result.steps[0].outcome)
    }

    @Test fun `runner enforces the step timeout against a slow operation`() = runBlocking {
        val scenario = Scenario(
            "bounded operation",
            listOf(ScenarioStep(ScenarioOperation.Launch, timeoutMillis = 10)),
        )
        val env = FakeEnvironment(operationDelayMillis = 100)
        val result = ScenarioRunner(env).run(scenario)
        assertEquals(ScenarioEnd.STEP_FAILED, result.end)
        assertEquals(StepOutcome.TIMED_OUT, result.steps.single().outcome)
        assertEquals(listOf(ScenarioOperation.Launch), env.performed)
    }

    @Test fun `runner enforces the step timeout against a wait`() = runBlocking {
        val scenario = Scenario(
            "bounded wait",
            listOf(ScenarioStep(ScenarioOperation.Wait(100), timeoutMillis = 10)),
        )
        val env = FakeEnvironment()
        val result = ScenarioRunner(env).run(scenario)
        assertEquals(ScenarioEnd.STEP_FAILED, result.end)
        assertEquals(StepOutcome.TIMED_OUT, result.steps.single().outcome)
    }

    @Test fun `parent coroutine cancellation propagates through a step timeout boundary`() {
        try {
            runBlocking {
                withTimeout(10) {
                    ScenarioRunner(FakeEnvironment(operationDelayMillis = 100)).run(
                        Scenario("parent cancellation", listOf(ScenarioStep(ScenarioOperation.Launch, timeoutMillis = 1_000))),
                    )
                }
            }
            throw AssertionError("Expected parent cancellation to propagate")
        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
            // The runner must not turn parent cancellation into a normal step failure.
        }
    }

    @Test fun `non-positive step timeouts are rejected`() {
        try {
            ScenarioStep(ScenarioOperation.Launch, timeoutMillis = 0)
            throw AssertionError("Expected invalid timeout to be rejected")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }
    }

    @Test fun `cancellation stops the run before the next step and is not reported as a failure`() = runBlocking {
        val scenario = Scenario(
            "two steps",
            listOf(ScenarioStep(ScenarioOperation.Launch), ScenarioStep(ScenarioOperation.Assert("process running"))),
        )
        val env = FakeEnvironment(cancelAfterStep = 1)
        val result = ScenarioRunner(env).run(scenario)
        assertEquals(ScenarioEnd.CANCELLED, result.end)
        assertEquals(1, result.steps.size)
        assertTrue(!result.passed)
    }
}
