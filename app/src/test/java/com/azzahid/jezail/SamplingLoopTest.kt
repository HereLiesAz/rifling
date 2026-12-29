package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.DiagnosticProcess
import com.azzahid.jezail.core.data.models.DiagnosticProcessSnapshot
import com.azzahid.jezail.core.data.models.DiagnosticSample
import com.azzahid.jezail.core.data.models.ProcessObservation
import com.azzahid.jezail.core.services.SamplingEnd
import com.azzahid.jezail.core.services.SamplingEnvironment
import com.azzahid.jezail.core.services.SamplingLoop
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** P2.2: the recording loop's lifecycle, driven by a fake environment with a clock that only moves when told to. */
class SamplingLoopTest {

    /** A scripted environment. [activeFor] is how many `active()` checks answer true before the session ends. */
    private class Fake(var activeFor: Int = 3, val packageName: String = "example.app") : SamplingEnvironment {
        var clock = 1000L
        var notification = true
        var uiLost = false
        var changedTarget = false
        var snapshot: DiagnosticProcessSnapshot? = DiagnosticProcessSnapshot(emptyList(), 0)
        val samples = mutableListOf<DiagnosticSample>()
        val messages = mutableListOf<String>()
        val afterCalls = mutableListOf<DiagnosticProcessSnapshot?>()
        val pauses = mutableListOf<Long>()
        var queries = 0
        var onQuery: () -> Unit = {}

        override fun active() = activeFor-- > 0
        override fun notificationAvailable() = notification
        override fun uiObservationLost() = uiLost
        override fun targetChanged() = changedTarget
        override suspend fun queryProcesses(): DiagnosticProcessSnapshot? { queries++; clock += 30; onQuery(); return snapshot }
        override fun now() = clock
        override fun record(sample: DiagnosticSample) { samples += sample }
        override suspend fun afterSample(processes: DiagnosticProcessSnapshot?) { afterCalls += processes }
        override fun say(message: String) { messages += message }
        override suspend fun pause(millis: Long) { pauses += millis; clock += millis }
    }

    private fun process(name: String, pid: Int = 10) = DiagnosticProcess(pid, name, null, null, null)

    @Test fun `it samples once per interval until the session ends`() = runBlocking {
        val env = Fake(activeFor = 100)
        var checks = 0
        val counting = object : SamplingEnvironment by env {
            override fun active() = checks++ < 9 // four checks per completed sample, then stop during the third query
        }
        val end = SamplingLoop("example.app", startedAt = 1000, env = counting).run()
        assertEquals(SamplingEnd.SESSION_ENDED, end)
        assertEquals("two full rounds, then the session ends during the third query", 2, env.samples.size)
        assertEquals(3, env.queries)
        assertEquals(2, env.pauses.size)
        assertTrue(env.pauses.all { it == 1000L })
        assertEquals(env.samples.map { it.elapsedMillis }.sorted(), env.samples.map { it.elapsedMillis })
    }

    @Test fun `each sample carries the observation, the query duration and the snapshot`() = runBlocking {
        val env = Fake(activeFor = 100).apply {
            snapshot = DiagnosticProcessSnapshot(listOf(process("example.app"), process("example.app:push", 11)), 2)
        }
        var n = 0
        val oneRound = object : SamplingEnvironment by env { override fun active() = n++ < 3 }
        SamplingLoop("example.app", 1000, oneRound).run()
        val sample = env.samples.single()
        assertEquals(ProcessObservation.RUNNING, sample.observation)
        assertEquals(30L, sample.queryDurationMillis)
        assertEquals(2, sample.processSnapshot!!.totalCount)
        assertEquals(sample.processSnapshot, env.afterCalls.single())
    }

    @Test fun `no matching process is not observed and a failed query is unavailable`() = runBlocking {
        val none = Fake(activeFor = 100).apply { snapshot = DiagnosticProcessSnapshot(listOf(process("other.app")), 1) }
        var a = 0
        SamplingLoop("example.app", 1000, object : SamplingEnvironment by none { override fun active() = a++ < 3 }).run()
        assertEquals(ProcessObservation.NOT_OBSERVED, none.samples.single().observation)

        val failed = Fake(activeFor = 100).apply { snapshot = null }
        var b = 0
        SamplingLoop("example.app", 1000, object : SamplingEnvironment by failed { override fun active() = b++ < 3 }).run()
        assertEquals(ProcessObservation.UNAVAILABLE, failed.samples.single().observation)
    }

    @Test fun `losing the notification stops before any sample and says why`() = runBlocking {
        val env = Fake().apply { notification = false }
        assertEquals(SamplingEnd.NOTIFICATION_LOST, SamplingLoop("example.app", 1000, env).run())
        assertTrue(env.samples.isEmpty())
        assertEquals(0, env.queries)
        assertEquals(listOf("Recording stopped: notifications unavailable."), env.messages)
    }

    @Test fun `losing the accessibility connection stops a UI recording`() = runBlocking {
        val env = Fake().apply { uiLost = true }
        assertEquals(SamplingEnd.UI_OBSERVATION_LOST, SamplingLoop("example.app", 1000, env).run())
        assertTrue(env.samples.isEmpty())
        assertEquals(listOf("Recording stopped: UI observation unavailable."), env.messages)
    }

    @Test fun `a changed target is never sampled`() = runBlocking {
        val env = Fake().apply { changedTarget = true }
        assertEquals(SamplingEnd.TARGET_CHANGED, SamplingLoop("example.app", 1000, env).run())
        assertTrue("the sample after the change must not be recorded", env.samples.isEmpty())
        assertEquals(listOf("Recording stopped: installed target changed or became unavailable."), env.messages)
    }

    @Test fun `a session that ends during the query records nothing from that query`() = runBlocking {
        val env = Fake(activeFor = 100)
        var ended = false
        env.onQuery = { ended = true }
        val wrapper = object : SamplingEnvironment by env { override fun active() = !ended }
        assertEquals(SamplingEnd.SESSION_ENDED, SamplingLoop("example.app", 1000, wrapper).run())
        assertEquals(1, env.queries)
        assertTrue(env.samples.isEmpty())
        assertTrue(env.afterCalls.isEmpty())
        assertTrue(env.pauses.isEmpty())
    }

    @Test fun `an inactive session never queries at all`() = runBlocking {
        val env = Fake(activeFor = 0)
        assertEquals(SamplingEnd.SESSION_ENDED, SamplingLoop("example.app", 1000, env).run())
        assertEquals(0, env.queries)
        assertFalse(env.messages.isNotEmpty())
    }

    @Test fun `optional per-sample work is skipped when stop races with sample publication`() = runBlocking {
        val env = Fake(activeFor = 100)
        var checks = 0
        val wrapper = object : SamplingEnvironment by env {
            override fun active() = checks++ < 2 // active at loop head and after query; stopped after record()
        }
        assertEquals(SamplingEnd.SESSION_ENDED, SamplingLoop("example.app", 1000, wrapper).run())
        assertEquals(1, env.samples.size)
        assertTrue(env.afterCalls.isEmpty())
        assertTrue(env.pauses.isEmpty())
    }

    @Test fun `the pause is skipped once the session has ended`() = runBlocking {
        val env = Fake(activeFor = 100)
        var n = 0
        // active at the loop head and after the query, inactive before the pause
        val wrapper = object : SamplingEnvironment by env { override fun active() = n++ < 2 }
        SamplingLoop("example.app", 1000, wrapper).run()
        assertEquals(1, env.samples.size)
        assertTrue(env.pauses.isEmpty())
    }
}
