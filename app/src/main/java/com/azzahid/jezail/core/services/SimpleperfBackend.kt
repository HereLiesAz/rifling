package com.azzahid.jezail.core.services

/**
 * Shell commands to drive a live `simpleperf record` of one process, as plain strings so the exact command built
 * for a given input is testable without a shell. Bounds on [pid]/[durationSeconds] exist because these values go
 * into a shell command line: a negative or absurd number is refused before it is ever built into one.
 */
internal object SimpleperfCommands {
    const val MAX_PID = 999_999
    const val MAX_DURATION_SECONDS = 600

    /** `test -x`, so [isPresent] on the output says whether the path is an executable file, without running it. */
    fun locate(binaryPath: String): String = "test -x '${escaped(binaryPath)}' && echo yes || echo no"

    fun isPresent(locateOutputLine: String?): Boolean = locateOutputLine?.trim() == "yes"

    fun record(binaryPath: String, pid: Int, durationSeconds: Int, outputPath: String): String {
        require(pid in 1..MAX_PID) { "Invalid pid" }
        require(durationSeconds in 1..MAX_DURATION_SECONDS) { "Invalid duration" }
        return "'${escaped(binaryPath)}' record -p $pid --duration $durationSeconds -o '${escaped(outputPath)}'"
    }

    /** `stat -c %s`, falling back to 0 (not an error) when the file does not exist. */
    fun readSize(path: String): String = "stat -c %s '${escaped(path)}' 2>/dev/null || echo 0"

    fun parseSize(sizeOutputLine: String?): Long = sizeOutputLine?.trim()?.toLongOrNull() ?: 0L

    fun cleanup(path: String): String = "rm -f '${escaped(path)}'"

    /** A single quote inside a single-quoted shell argument ends the quoting; this project only builds paths it
     * itself generated (never raw operator input), but the escape is here so that remains true even if that ever
     * changes. */
    private fun escaped(value: String): String {
        require(!value.contains('\n')) { "Invalid shell argument" }
        return value.replace("'", "'\\''")
    }
}

/**
 * Orchestrates a live `simpleperf record` against one target process, behind [DiagnosticBackend]. [shell] runs one
 * command as root and returns its stdout lines; the real implementation is `libsu`'s `Shell.cmd(...).exec().out`,
 * supplied by the caller so this class is testable with a fake.
 *
 * Deliberately stops at collecting raw `perf.data` bytes. Converting those bytes into the folded-stack format
 * [DiagnosticFoldedProfile] already parses needs either simpleperf's own Python report tooling or a binary
 * perf.data/protobuf decoder — getting that subtly wrong would mean showing fabricated-looking profiling data as
 * real, which this project will not do without a genuine simpleperf binary to test the conversion against. That
 * conversion is not attempted here.
 */
internal class SimpleperfBackend(
    private val shell: (String) -> List<String>,
    private val binaryPath: String,
    private val pid: Int,
    private val durationSeconds: Int,
    private val outputPath: String,
) : DiagnosticBackend {
    @Volatile private var ready = false

    override fun prepare() {
        ready = SimpleperfCommands.isPresent(shell(SimpleperfCommands.locate(binaryPath)).firstOrNull())
    }

    override fun isReady(): Boolean = ready

    override fun cancel() = cleanup()

    override fun cleanup() {
        shell(SimpleperfCommands.cleanup(outputPath))
        ready = false
    }

    /** Runs the capture and returns the captured `perf.data` size in bytes, or 0 if [prepare] was never called or found nothing. */
    fun record(): Long {
        if (!ready) return 0L
        shell(SimpleperfCommands.record(binaryPath, pid, durationSeconds, outputPath))
        return SimpleperfCommands.parseSize(shell(SimpleperfCommands.readSize(outputPath)).firstOrNull())
    }
}
