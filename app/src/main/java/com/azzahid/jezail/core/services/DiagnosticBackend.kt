package com.azzahid.jezail.core.services

/**
 * The lifecycle a live-capture backend goes through, independent of what captures (today, only the in-app sampler).
 * [prepare] arms it, [isReady] reports whether it is armed and capturing, [cancel] abandons a request that never
 * started a session, and [cleanup] ends whatever is running. Each step is idempotent: calling it again when there
 * is nothing to do is a no-op, never an error.
 */
interface DiagnosticBackend {
    fun prepare()
    fun isReady(): Boolean
    fun cancel()
    fun cleanup()
}
