package com.azzahid.jezail

import com.azzahid.jezail.core.services.LiveScenarioCatalog
import com.azzahid.jezail.core.services.ScenarioOperation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveScenarioCatalogTest {
    @Test fun exposesOnlyNamedBoundedLiveScenarios() {
        assertEquals(
            listOf("launch_visibility", "relaunch_visibility", "settled_launch"),
            LiveScenarioCatalog.all.map { it.id },
        )
        LiveScenarioCatalog.all.forEach { definition ->
            assertTrue(definition.title.isNotBlank())
            assertTrue(definition.description.isNotBlank())
            assertTrue(definition.scenario.steps.isNotEmpty())
            definition.scenario.steps.forEach { step ->
                assertTrue(step.timeoutMillis in 1..10_000)
                assertTrue(step.operation is ScenarioOperation.Launch ||
                    step.operation is ScenarioOperation.Wait ||
                    step.operation is ScenarioOperation.Assert)
                if (step.operation is ScenarioOperation.Assert) {
                    assertTrue(step.operation.condition in setOf("process_visible", "launch_intent_available"))
                }
            }
        }
    }

    @Test fun unknownScenarioIdsAreNotResolved() {
        assertNotNull(LiveScenarioCatalog.find("launch_visibility"))
        assertEquals(null, LiveScenarioCatalog.find("send_arbitrary_intent"))
    }
}
