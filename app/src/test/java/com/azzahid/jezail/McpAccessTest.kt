package com.azzahid.jezail

import com.azzahid.jezail.core.api.routes.McpAccess
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** P4.4: MCP access is loopback-only, Bearer-only and origin-free, whatever the rest of the API allows. */
class McpAccessTest {

    @Test
    fun `bearer accepts only a well-formed Bearer header`() {
        assertEquals("abc", McpAccess.bearer("Bearer abc"))
        assertEquals("a".repeat(128), McpAccess.bearer("Bearer " + "a".repeat(128)))
    }

    @Test
    fun `bearer rejects other schemes, blank, oversized and spaced values`() {
        assertNull(McpAccess.bearer(null))
        assertNull(McpAccess.bearer(""))
        assertNull(McpAccess.bearer("Bearer "))
        assertNull(McpAccess.bearer("Bearer    "))
        assertNull(McpAccess.bearer("bearer abc"))
        assertNull(McpAccess.bearer("Basic abc"))
        assertNull(McpAccess.bearer("jezail_token=abc"))
        assertNull(McpAccess.bearer("Bearer a b"))
        assertNull(McpAccess.bearer("Bearer " + "a".repeat(129)))
        assertNull(McpAccess.bearer("Bearer abc\n"))
    }

    @Test
    fun `local requires a loopback peer and address, a loopback host and no origin`() {
        assertTrue(McpAccess.local("127.0.0.1", "127.0.0.1", "127.0.0.1:8080", null))
        assertTrue(McpAccess.local("::1", "::1", "[::1]:8080", null))
        assertTrue(McpAccess.local("127.0.0.1", "127.0.0.1", "localhost", null))
        assertFalse(McpAccess.local("192.168.1.5", "127.0.0.1", "127.0.0.1:8080", null))
        assertFalse(McpAccess.local("127.0.0.1", "192.168.1.9", "127.0.0.1:8080", null))
        assertFalse(McpAccess.local("127.0.0.1", "127.0.0.1", "192.168.1.9:8080", null))
        assertFalse(McpAccess.local("127.0.0.1", "127.0.0.1", "attacker.example", null))
        assertFalse(McpAccess.local("127.0.0.1", "127.0.0.1", "localhost.attacker.example", null))
        assertFalse(McpAccess.local("127.0.0.1", "127.0.0.1", null, null))
        assertFalse(McpAccess.local("127.0.0.1", "127.0.0.1", "127.0.0.1:8080", "http://127.0.0.1:8080"))
    }
}
