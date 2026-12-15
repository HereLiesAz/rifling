package com.azzahid.jezail

import com.azzahid.jezail.core.assistant.InferenceGuard
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** P4.1: local inference is refused on a severely throttled or memory-starved device, with a reason. */
class InferenceGuardTest {
    @Test fun `a cool device with enough memory may run`() {
        assertNull(InferenceGuard.refusal(thermalStatus = 0, lowMemory = false))
        assertNull(InferenceGuard.refusal(thermalStatus = 2, lowMemory = false))
        assertNull(InferenceGuard.refusal(thermalStatus = null, lowMemory = false))
    }

    @Test fun `severe throttling or worse is refused`() {
        for (status in 3..6) assertTrue("status $status", InferenceGuard.refusal(status, false)!!.contains("too hot"))
    }

    @Test fun `low memory is refused`() {
        assertTrue(InferenceGuard.refusal(0, true)!!.contains("low on memory"))
        assertTrue(InferenceGuard.refusal(null, true)!!.contains("low on memory"))
    }

    @Test fun `heat is reported before memory when both apply`() {
        assertTrue(InferenceGuard.refusal(4, true)!!.contains("too hot"))
    }
}
