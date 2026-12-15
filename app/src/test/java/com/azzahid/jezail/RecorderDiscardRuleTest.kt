package com.azzahid.jezail

import com.azzahid.jezail.core.services.RecorderFlags
import com.azzahid.jezail.core.services.RecorderRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Discarding a stopped recording ends the one-way trap without loosening any other admission rule. */
class RecorderDiscardRuleTest {
    private val stopped = RecordFixtures.stopped()
    private val active = RecordFixtures.active()
    private val quiet = RecorderFlags(hasSession = true)

    @Test fun `a stopped, unexported recording in a quiet recorder may be discarded`() {
        assertTrue(RecorderRules.mayDiscard(stopped, quiet))
        assertNull(RecorderRules.discardRefusal(stopped, quiet))
    }

    @Test fun `a failed checkpoint does not block it, because discarding is the way out of an unsaveable session`() {
        assertTrue(RecorderRules.mayDiscard(stopped, quiet.copy(checkpointFailed = true)))
    }

    @Test fun `nothing, a running session and an exported one cannot be discarded`() {
        assertEquals("There is no recording to discard.", RecorderRules.discardRefusal(null, RecorderFlags()))
        assertEquals("Stop the recording before discarding it.", RecorderRules.discardRefusal(active, quiet.copy(recordingActive = true)))
        assertEquals("This recording was exported. Clear it from the screen.", RecorderRules.discardRefusal(stopped, quiet.copy(exported = true)))
    }

    @Test fun `each thing in flight blocks it and says what to wait for`() {
        val blockers = mapOf(
            "restoring" to (quiet.copy(restoring = true) to "recovered"),
            "restoreFailed" to (quiet.copy(restoreFailed = true) to "recovered"),
            "exporting" to (quiet.copy(exporting = true) to "export"),
            "importing" to (quiet.copy(importing = true) to "import"),
            "starting" to (quiet.copy(starting = true) to "saved"),
            "serviceActive" to (quiet.copy(serviceActive = true) to "saved"),
            "recordingActive" to (quiet.copy(recordingActive = true) to "saved"),
            "saving" to (quiet.copy(saving = true) to "saved"),
        )
        for ((name, pair) in blockers) {
            val reason = RecorderRules.discardRefusal(stopped, pair.first)
            assertTrue("$name: $reason", reason != null && reason.contains(pair.second))
            assertFalse(name, RecorderRules.mayDiscard(stopped, pair.first))
        }
    }

    @Test fun `over every combination of flags, discarding is allowed only when nothing is in flight`() {
        for (bits in 0 until (1 shl 11)) {
            fun bit(n: Int) = bits shr n and 1 == 1
            val f = RecorderFlags(bit(0), bit(1), bit(2), bit(3), bit(4), bit(5), bit(6), bit(7), bit(8), bit(9), bit(10))
            for (session in listOf(null, active, stopped)) {
                if (!RecorderRules.mayDiscard(session, f)) continue
                val why = "session=${session?.stopped} flags=$f"
                assertTrue(why, session != null && session.stopped)
                assertFalse(why, f.exported)
                assertFalse(why, f.starting || f.serviceActive || f.restoring || f.restoreFailed || f.saving)
                assertFalse(why, f.exporting || f.importing || f.recordingActive)
            }
        }
    }

    @Test fun `the start rule itself is unchanged by it, and its reason matches it for every combination`() {
        for (bits in 0 until (1 shl 11)) {
            fun bit(n: Int) = bits shr n and 1 == 1
            val f = RecorderFlags(bit(0), bit(1), bit(2), bit(3), bit(4), bit(5), bit(6), bit(7), bit(8), bit(9), bit(10))
            assertEquals(f.toString(), RecorderRules.mayRequestStart(f), RecorderRules.startRefusal(f) == null)
        }
    }

    @Test fun `once a session is gone and the recorder is quiet, a new recording may start`() {
        // The state after a successful discard: no session, nothing exported, nothing in flight.
        assertTrue(RecorderRules.mayRequestStart(RecorderFlags(hasSession = false, exported = false)))
        // And before it, the unexported session blocked the start, with a reason that points at the way out.
        assertEquals(
            "The last recording has not been exported. Export it or discard it first.",
            RecorderRules.startRefusal(RecorderFlags(hasSession = true, exported = false)),
        )
    }
}
