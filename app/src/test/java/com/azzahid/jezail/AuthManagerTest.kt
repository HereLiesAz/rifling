package com.azzahid.jezail

import com.azzahid.jezail.core.data.Preferences
import com.azzahid.jezail.features.managers.AuthManager
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AuthManagerTest {

    private var storedPin = ""
    private var storedToken = ""

    @Before
    fun setup() {
        storedPin = ""
        storedToken = ""

        mockkObject(Preferences)
        every { Preferences.authPin = any() } answers { storedPin = firstArg() }
        every { Preferences.authPin } answers { storedPin }
        every { Preferences.authToken = any() } answers { storedToken = firstArg() }
        every { Preferences.authToken } answers { storedToken }
    }

    @After
    fun teardown() {
        unmockkObject(Preferences)
    }

    @Test
    fun `generatePin returns 6 digit string`() {
        val pin = AuthManager.generatePin()
        assertEquals(6, pin.length)
        assertTrue(pin.all { it.isDigit() })
    }

    @Test
    fun `generateToken returns non-empty string`() {
        val token = AuthManager.generateToken()
        assertTrue(token.isNotEmpty())
    }

    @Test
    fun `pair with correct pin returns token`() {
        AuthManager.generatePin()
        val pin = storedPin
        val token = AuthManager.pair(pin)
        assertNotNull(token)
        assertTrue(token!!.isNotEmpty())
    }

    @Test
    fun `pair with wrong pin returns null`() {
        AuthManager.generatePin()
        assertNull(AuthManager.pair("000000"))
    }

    @Test
    fun `validateToken with correct token returns true`() {
        AuthManager.generateToken()
        assertTrue(AuthManager.validateToken(storedToken))
    }

    @Test
    fun `validateToken with wrong token returns false`() {
        AuthManager.generateToken()
        assertFalse(AuthManager.validateToken("wrong-token"))
    }

    @Test
    fun `validateToken with empty token returns false`() {
        assertFalse(AuthManager.validateToken(""))
    }

    @Test
    fun `authentication is always enabled`() {
        assertTrue(AuthManager.isEnabled())
    }

    @Test
    fun `ensureProvisioned creates a pin only when none exists`() {
        AuthManager.ensureProvisioned()
        val first = storedPin
        assertEquals(6, first.length)
        AuthManager.ensureProvisioned()
        assertEquals(first, storedPin)
    }

    @Test
    fun `pair with an empty stored pin never succeeds`() {
        assertNull(AuthManager.pair(""))
    }

    @Test
    fun `pairing locks out after repeated wrong pins and recovers after the lockout`() {
        var now = 1_000L
        AuthManager.clock = { now }
        try {
            AuthManager.generatePin()
            val pin = storedPin
            repeat(AuthManager.MAX_PIN_FAILURES) { assertNull(AuthManager.pair("bad$it")) }
            assertTrue(AuthManager.isLockedOut())
            assertNull("correct PIN is refused while locked out", AuthManager.pair(pin))
            now += AuthManager.LOCKOUT_MILLIS
            assertNotNull(AuthManager.pair(pin))
        } finally {
            AuthManager.clock = System::currentTimeMillis
            AuthManager.regeneratePin()
        }
    }

    @Test
    fun `regeneratePin clears a lockout`() {
        var now = 1_000L
        AuthManager.clock = { now }
        try {
            AuthManager.generatePin()
            repeat(AuthManager.MAX_PIN_FAILURES) { AuthManager.pair("bad$it") }
            assertTrue(AuthManager.isLockedOut())
            AuthManager.regeneratePin()
            assertFalse(AuthManager.isLockedOut())
        } finally {
            AuthManager.clock = System::currentTimeMillis
        }
    }

    @Test
    fun `validateToken rejects any token while none is stored`() {
        assertFalse(AuthManager.validateToken("anything"))
    }

    @Test
    fun `regeneratePin clears old token`() {
        AuthManager.generateToken()
        assertTrue(storedToken.isNotEmpty())
        AuthManager.regeneratePin()
        assertTrue(storedPin.isNotEmpty())
        assertEquals("", storedToken)
    }

    @Test
    fun `regenerating the pin revokes the token first and then runs the revocation hook once`() {
        storedToken = "old-token"
        var tokenWhenHookRan: String? = null
        var calls = 0
        val previous = AuthManager.onRevoked
        AuthManager.onRevoked = { calls++; tokenWhenHookRan = storedToken }
        try {
            AuthManager.regeneratePin()
        } finally {
            AuthManager.onRevoked = previous
        }
        assertEquals(1, calls)
        assertEquals("", tokenWhenHookRan)
        assertEquals("", storedToken)
        assertEquals(6, storedPin.length)
    }

    @Test
    fun `pairing and token checks never run the revocation hook`() {
        var calls = 0
        val previous = AuthManager.onRevoked
        AuthManager.onRevoked = { calls++ }
        try {
            AuthManager.generatePin()
            AuthManager.pair("000000")
            AuthManager.validateToken("nothing")
        } finally {
            AuthManager.onRevoked = previous
        }
        assertEquals(0, calls)
    }

    @Test
    fun `pairing again shares the existing token instead of ending the other client's session`() {
        val pin = AuthManager.generatePin()
        val first = AuthManager.pair(pin)!!
        val second = AuthManager.pair(pin)!!
        assertEquals(first, second)
        assertTrue("the first client stays authorised", AuthManager.validateToken(first))
        assertEquals(first, storedToken)
    }

    @Test
    fun `a wrong pin never reveals the shared token`() {
        val pin = AuthManager.generatePin()
        val token = AuthManager.pair(pin)!!
        assertNull(AuthManager.pair("000000"))
        assertTrue(AuthManager.validateToken(token))
    }

    @Test
    fun `after the pin is regenerated the old token is dead and the next pairing issues a new one`() {
        val previous = AuthManager.onRevoked
        AuthManager.onRevoked = { }
        try {
            val oldToken = AuthManager.pair(AuthManager.generatePin())!!
            AuthManager.regeneratePin()
            assertFalse(AuthManager.validateToken(oldToken))
            val newToken = AuthManager.pair(storedPin)!!
            assertTrue(newToken != oldToken)
            assertTrue(AuthManager.validateToken(newToken))
        } finally {
            AuthManager.onRevoked = previous
        }
    }

    @Test
    fun oneClientsLockoutDoesNotLockOthers() {
        val pin = AuthManager.generatePin()
        repeat(AuthManager.MAX_PIN_FAILURES) { AuthManager.pair("bad$it", peer = "10.0.0.9") }
        assertTrue(AuthManager.isLockedOut("10.0.0.9"))
        assertFalse(AuthManager.isLockedOut("10.0.0.10"))
        assertNotNull(AuthManager.pair(pin, peer = "10.0.0.10"))
        assertNull("the locked peer is refused even with the right PIN", AuthManager.pair(pin, peer = "10.0.0.9"))
    }
}
