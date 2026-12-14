package com.azzahid.jezail.features.managers

import com.topjohnwu.superuser.Shell

/** The part of a root-shell result that callers use. */
internal class ShellResult(val isSuccess: Boolean, val out: List<String>, val err: List<String>, val code: Int)

/** Runs commands in the root shell. A seam so command construction and ordering can be tested without a device. */
internal fun interface ShellRunner {
    fun run(vararg commands: String): ShellResult
}

internal object LibsuShellRunner : ShellRunner {
    override fun run(vararg commands: String): ShellResult {
        val result = Shell.cmd(*commands).exec()
        return ShellResult(result.isSuccess, result.out, result.err, result.code)
    }
}
