package com.azzahid.jezail.features.managers

import com.azzahid.jezail.core.data.Audit
import com.azzahid.jezail.core.data.Preferences
import java.security.MessageDigest
import java.util.UUID
import kotlin.random.Random

/**
 * Pairing-PIN and token authentication for the privileged API.
 *
 * Authentication is mandatory: there is no unauthenticated mode. A stored legacy `auth_enabled=false`
 * preference is ignored. Wrong PINs are throttled: [MAX_PIN_FAILURES] consecutive failures lock pairing
 * for [LOCKOUT_MILLIS].
 */
object AuthManager {

    const val MAX_PIN_FAILURES = 5
    const val LOCKOUT_MILLIS = 60_000L
    private const val MAX_TRACKED_PEERS = 256

    /** Replaceable in tests. */
    internal var clock: () -> Long = System::currentTimeMillis

    /**
     * Run after every revocation: the Frida server is not token-gated, so revoking access must also end it. Runs on its
     * own thread because stopping polls the process. Replaceable in tests.
     */
    internal var onRevoked: () -> Unit = { FridaManager.stopInBackground() }

    /** Wrong-PIN counts and lockouts are kept per peer address, so one noisy client cannot lock every other one out of pairing. */
    private class Throttle(var failures: Int = 0, var lockedUntil: Long = 0L)
    private val throttles = object : LinkedHashMap<String, Throttle>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Throttle>?) = size > MAX_TRACKED_PEERS
    }
    private fun throttle(peer: String) = throttles.getOrPut(peer) { Throttle() }

    private fun constantTimeEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

    fun generatePin(): String {
        val pin = (100000 + java.security.SecureRandom().nextInt(900000)).toString()
        Preferences.authPin = pin
        return pin
    }

    fun generateToken(): String {
        val token = UUID.randomUUID().toString()
        Preferences.authToken = token
        return token
    }

    /** True while pairing is locked out after repeated wrong PINs. */
    @Synchronized
    fun isLockedOut(peer: String = ""): Boolean = clock() < (throttles[peer]?.lockedUntil ?: 0L)

    @Synchronized
    fun pair(pin: String, peer: String = ""): String? {
        val now = clock()
        val t = throttle(peer)
        if (now < t.lockedUntil) {
            Audit.record("auth.pair", "denied-locked-out")
            return null
        }
        val expected = Preferences.authPin
        if (expected.isEmpty() || !constantTimeEquals(pin, expected)) {
            if (++t.failures >= MAX_PIN_FAILURES) {
                t.lockedUntil = now + LOCKOUT_MILLIS
                t.failures = 0
                Audit.record("auth.pair", "lockout-started", mapOf("seconds" to (LOCKOUT_MILLIS / 1000).toString()))
            } else {
                Audit.record("auth.pair", "denied-wrong-pin")
            }
            return null
        }
        t.failures = 0
        // One token is shared by every paired client (decided 2026-12-15): pairing again must not silently end another
        // client's session. Only regeneratePin() revokes it.
        val existing = Preferences.authToken
        Audit.record("auth.pair", "granted", mapOf("session" to if (existing.isEmpty()) "issued" else "shared"))
        return existing.ifEmpty { generateToken() }
    }

    fun validateToken(token: String): Boolean {
        val expected = Preferences.authToken
        return token.isNotEmpty() && expected.isNotEmpty() && constantTimeEquals(token, expected)
    }

    /** Always true: authentication cannot be disabled. */
    fun isEnabled(): Boolean = true

    /** Guarantee a pairing PIN exists before the server accepts requests. */
    fun ensureProvisioned() {
        if (Preferences.authPin.isEmpty()) generatePin()
    }

    @Synchronized
    fun regeneratePin() {
        generatePin()
        Preferences.authToken = ""
        throttles.clear()
        Audit.record("auth.revoke", "success", mapOf("reason" to "pin regenerated"))
        onRevoked()
    }
}
