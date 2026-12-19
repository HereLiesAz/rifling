package com.azzahid.jezail.features.managers

import com.azzahid.jezail.core.api.ALL_INTERFACES_HOST
import com.azzahid.jezail.core.api.LOOPBACK_HOST

/**
 * Builds and validates the shell commands used to run the Frida server.
 *
 * Everything that reaches a root shell goes through here: values are validated against strict
 * allowlists and quoted, so a configured binary name or a request parameter can never inject shell
 * syntax or escape the install directory.
 */
internal object FridaCommands {

    const val MIN_PORT = 1024
    const val MAX_PORT = 65535

    private val safeName = Regex("^[A-Za-z0-9._-]{1,64}$")

    fun isValidBinaryName(name: String): Boolean =
        safeName.matches(name) && name != "." && name != ".." && !name.startsWith("-")

    fun requireValidBinaryName(name: String): String {
        require(isValidBinaryName(name)) { "Invalid Frida binary name" }
        return name
    }

    fun requireValidPort(port: Int): Int {
        require(port in MIN_PORT..MAX_PORT) { "Frida port must be between $MIN_PORT and $MAX_PORT" }
        return port
    }

    /** Single-quote [value] for a POSIX shell. */
    fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    /** The only address the Frida server is ever bound to: it has no authentication, so it is never put on the network. */
    const val LOOPBACK = LOOPBACK_HOST

    /** Listens on loopback unless the caller explicitly passes [ALL_INTERFACES_HOST]. */
    fun startCommand(binaryPath: String, port: Int, host: String = LOOPBACK_HOST): String {
        require(host == LOOPBACK_HOST || host == ALL_INTERFACES_HOST) { "Unsupported listen address" }
        return "nohup ${quote(binaryPath)} -l $host:${requireValidPort(port)} &"
    }

    /**
     * Owner-only permissions on the install directory and its parent, so another shell-user process cannot swap the
     * binary between verification and launch. [binaryPath] must be a validated path; only its two parents are touched.
     */
    fun restrictInstallDirCommand(binaryPath: String): String {
        require(".." !in binaryPath.split('/')) { "Unexpected install location" }
        val dir = binaryPath.substringBeforeLast('/')
        val parent = dir.substringBeforeLast('/')
        require(dir.startsWith("/data/local/tmp/") && parent.startsWith("/data/local/tmp/")) { "Unexpected install location" }
        // Root-owned as well as private: a directory the shell user created first would stay theirs under a bare chmod.
        return "chown 0:0 ${quote(parent)} ${quote(dir)} && chmod 700 ${quote(parent)} ${quote(dir)}"
    }

    /** Extended-regex matching only a process running exactly [binaryPath] (any arguments). */
    fun processPattern(binaryPath: String): String =
        "^" + binaryPath.replace(Regex("[^A-Za-z0-9/_-]")) { "\\" + it.value } + "( |$)"

    fun isRunningCommand(binaryPath: String): String = "pgrep -f ${quote(processPattern(binaryPath))}"

    const val MIN_PID = 2
    const val MAX_PID = 4_194_304

    /** Process ids from `pgrep` output: whole numbers in the kernel's range, distinct, in order of appearance. */
    fun parsePids(lines: List<String>): List<Int> =
        lines.mapNotNull { it.trim().toIntOrNull() }.filter { it in MIN_PID..MAX_PID }.distinct()

    private fun requireValidPid(pid: Int): Int {
        require(pid in MIN_PID..MAX_PID) { "Invalid process id" }
        return pid
    }

    /** The process's command line with its NUL separators shown as spaces; fails if the process is gone. */
    fun cmdlineCommand(pid: Int): String = "tr '\\0' ' ' < /proc/${requireValidPid(pid)}/cmdline"

    /** Whether a [cmdlineCommand] result is a process started from exactly [binaryPath]. */
    fun cmdlineMatches(binaryPath: String, text: String): Boolean =
        text.trimEnd().let { it == binaryPath || it.startsWith("$binaryPath ") }

    /** Ends one verified process by id, never by name pattern. */
    fun killCommand(pid: Int, force: Boolean = false): String = "kill ${if (force) "-9 " else ""}${requireValidPid(pid)}"
}
