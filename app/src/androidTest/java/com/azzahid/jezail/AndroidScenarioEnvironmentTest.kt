package com.azzahid.jezail

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.azzahid.jezail.core.services.AndroidScenarioEnvironment
import com.azzahid.jezail.core.services.ScenarioOperation
import com.azzahid.jezail.core.services.StepOutcome
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the real Android intent dispatch path, not a fake ScenarioEnvironment. */
@RunWith(AndroidJUnit4::class)
class AndroidScenarioEnvironmentTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun launchUsesTheSelectedInstalledPackage() = runBlocking {
        val environment = AndroidScenarioEnvironment(
            context,
            context.packageName,
            context.applicationInfo.uid,
        ) { true }

        assertEquals(StepOutcome.PASSED, environment.perform(ScenarioOperation.Launch))
    }

    @Test
    fun packageScopedIntentIsDispatched() = runBlocking {
        val environment = AndroidScenarioEnvironment(
            context,
            context.packageName,
            context.applicationInfo.uid,
        ) { true }

        assertEquals(
            StepOutcome.PASSED,
            environment.perform(ScenarioOperation.SendIntent("com.hereliesaz.rifling.TEST_SCENARIO")),
        )
    }

    @Test
    fun inactiveRunRefusesToLaunch() = runBlocking {
        val environment = AndroidScenarioEnvironment(
            context,
            context.packageName,
            context.applicationInfo.uid,
        ) { false }

        assertEquals(StepOutcome.FAILED, environment.perform(ScenarioOperation.Launch))
    }

    @Test
    fun launchIntentAvailabilityIsCheckedWithoutLaunching() = runBlocking {
        val environment = AndroidScenarioEnvironment(
            context,
            context.packageName,
            context.applicationInfo.uid,
        ) { true }

        assertEquals(StepOutcome.PASSED, environment.perform(ScenarioOperation.Assert("launch_intent_available")))
    }

    @Test
    fun unknownAssertionsFailClosed() = runBlocking {
        val environment = AndroidScenarioEnvironment(
            context,
            context.packageName,
            context.applicationInfo.uid,
        ) { true }

        assertEquals(StepOutcome.FAILED, environment.perform(ScenarioOperation.Assert("process_not_running")))
    }
}
