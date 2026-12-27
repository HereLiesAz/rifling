package com.azzahid.jezail

import com.azzahid.jezail.core.services.DiagnosticBackend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A fake backend recording each call, to test the lifecycle contract without a real capture source. */
private class FakeBackend : DiagnosticBackend {
    val calls = mutableListOf<String>()
    private var ready = false

    override fun prepare() {
        calls += "prepare"
        ready = true
    }

    override fun isReady(): Boolean = ready

    override fun cancel() {
        calls += "cancel"
        ready = false
    }

    override fun cleanup() {
        calls += "cleanup"
        ready = false
    }
}

class DiagnosticBackendTest {
    @Test fun `is not ready before prepare and ready after it`() {
        val backend = FakeBackend()
        assertFalse(backend.isReady())
        backend.prepare()
        assertTrue(backend.isReady())
    }

    @Test fun `cancel ends readiness without a cleanup call`() {
        val backend = FakeBackend()
        backend.prepare()
        backend.cancel()
        assertFalse(backend.isReady())
        assertEquals(listOf("prepare", "cancel"), backend.calls)
    }

    @Test fun `cleanup ends readiness and is safe to call again`() {
        val backend = FakeBackend()
        backend.prepare()
        backend.cleanup()
        assertFalse(backend.isReady())
        backend.cleanup()
        assertEquals(listOf("prepare", "cleanup", "cleanup"), backend.calls)
    }
}
