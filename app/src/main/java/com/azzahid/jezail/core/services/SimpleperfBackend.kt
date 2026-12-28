package com.azzahid.jezail.core.services

import com.azzahid.jezail.core.data.models.SimpleperfReportSample

/**
 * Shell commands to drive a live `simpleperf record` of one process, as plain strings so the exact command built
 * for a given input is testable without a shell. Bounds on [pid]/[durationSeconds] exist because these values go
 * into a shell command line: a negative or absurd number is refused before it is ever built into one.
 */
internal object SimpleperfCommands {
    const val MAX_PID = 999_999
    const val MAX_DURATION_SECONDS = 600

    const val DEFAULT_BINARY_PATH = "/system/bin/simpleperf"
    const val CAPTURE_DURATION_SECONDS = 10
    fun prepare(binaryPath: String, directory: String): String =
        "mkdir -p '${escaped(directory)}' && chmod 700 '${escaped(directory)}' && test -x '${escaped(binaryPath)}' && echo yes || echo no"

    /** `test -x`, so [isPresent] on the output says whether the path is an executable file, without running it. */
    fun locate(binaryPath: String): String = "test -x '${escaped(binaryPath)}' && echo yes || echo no"

    fun isPresent(locateOutputLine: String?): Boolean = locateOutputLine?.trim() == "yes"

    fun record(binaryPath: String, pid: Int, durationSeconds: Int, outputPath: String): String {
        require(pid in 1..MAX_PID) { "Invalid pid" }
        require(durationSeconds in 1..MAX_DURATION_SECONDS) { "Invalid duration" }
        return "'${escaped(binaryPath)}' record -p $pid --duration $durationSeconds -o '${escaped(outputPath)}'"
    }

    /** `simpleperf report-sample --protobuf`, converting a recorded file into the format [SimpleperfReportSample] decodes. */
    fun reportSample(binaryPath: String, recordPath: String, reportPath: String): String =
        "'${escaped(binaryPath)}' report-sample --protobuf -i '${escaped(recordPath)}' -o '${escaped(reportPath)}'"

    /** `stat -c %s`, falling back to 0 (not an error) when the file does not exist. */
    fun readSize(path: String): String = "stat -c %s '${escaped(path)}' 2>/dev/null || echo 0"

    fun parseSize(sizeOutputLine: String?): Long = sizeOutputLine?.trim()?.toLongOrNull() ?: 0L

    /** `base64`, the standard way to pull arbitrary binary bytes back through a shell that only returns text lines. */
    fun readBase64(path: String): String = "base64 '${escaped(path)}' 2>/dev/null"

    /**
     * `java.util.Base64` needs API 26; this project's minSdk is 24, and `android.util.Base64` cannot be exercised
     * in a plain JVM unit test. So this is a small, hand-written RFC 4648 decoder instead: lenient about embedded
     * whitespace/newlines (a shell's `base64` output is wrapped across many lines), strict about everything else.
     */
    fun decodeBase64(lines: List<String>): ByteArray? = runCatching {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val cleaned = lines.joinToString("").filterNot { it.isWhitespace() }
        require(cleaned.isNotEmpty() && cleaned.length % 4 == 0) { "Invalid base64 length" }
        val padding = cleaned.takeLastWhile { it == '=' }.length
        require(padding <= 2) { "Invalid base64 padding" }
        val data = cleaned.dropLast(padding)
        require(data.all { it in alphabet }) { "Invalid base64 character" }
        val out = java.io.ByteArrayOutputStream()
        var buffer = 0
        var bits = 0
        for (c in data) {
            buffer = (buffer shl 6) or alphabet.indexOf(c)
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.write((buffer shr bits) and 0xFF)
            }
        }
        out.toByteArray()
    }.getOrNull()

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
 * [captureFoldedProfile] completes the pipeline P2.5 originally stopped short of: record, convert with simpleperf's
 * own `report-sample --protobuf` (never this project's own guess at the raw perf.data format), pull the converted
 * file back through the shell as base64 (the standard way to move binary bytes through a text-only shell channel),
 * and decode it with [SimpleperfReportSample] -- a from-scratch but schema-verified decoder of simpleperf's own
 * documented, versioned report-sample format (see that class's doc comment for the exact sources read). This still
 * cannot be run here: no device, no real simpleperf binary, no real captured data exist in this session.
 */
internal class SimpleperfBackend(
    private val shell: (String) -> List<String>,
    private val binaryPath: String,
    private val pid: Int,
    private val durationSeconds: Int,
    private val outputPath: String,
    private val reportPath: String = "$outputPath.report",
) : DiagnosticBackend {
    @Volatile private var ready = false

    override fun prepare() {
        val directory = outputPath.substringBeforeLast('/', ".")
        ready = SimpleperfCommands.isPresent(shell(SimpleperfCommands.prepare(binaryPath, directory)).firstOrNull())
    }

    override fun isReady(): Boolean = ready

    override fun cancel() = cleanup()

    override fun cleanup() {
        try { shell(SimpleperfCommands.cleanup(outputPath)) } catch (_: Exception) { }
        try { shell(SimpleperfCommands.cleanup(reportPath)) } catch (_: Exception) { }
        ready = false
    }

    /** Runs the capture and returns the captured `perf.data` size in bytes, or 0 if [prepare] was never called or found nothing. */
    fun record(): Long {
        if (!ready) return 0L
        shell(SimpleperfCommands.record(binaryPath, pid, durationSeconds, outputPath))
        return SimpleperfCommands.parseSize(shell(SimpleperfCommands.readSize(outputPath)).firstOrNull())
    }

    /**
     * Runs [record], converts the result with simpleperf's own `report-sample --protobuf`, and returns it already
     * folded (the same text [com.azzahid.jezail.core.data.models.DiagnosticFoldedProfileReader] parses), or null if
     * nothing was captured or the conversion failed. Never throws: a malformed or empty capture is reported as no
     * profile, not a crash.
     */
    fun captureFoldedProfile(): String? = try {
        if (record() <= 0L) return null
        shell(SimpleperfCommands.reportSample(binaryPath, outputPath, reportPath))
        val bytes = SimpleperfCommands.decodeBase64(shell(SimpleperfCommands.readBase64(reportPath))) ?: return null
        if (bytes.isEmpty()) null
        else runCatching { SimpleperfReportSample.toFoldedText(bytes) }.getOrNull()?.takeIf { it.isNotBlank() }
    } catch (_: Exception) {
        null
    } finally {
        // perf.data and the protobuf conversion may contain process-level profiling details.
        // They are temporary transport artifacts, not retained evidence.
        runCatching { cleanup() }
    }
}
