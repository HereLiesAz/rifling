package com.azzahid.jezail.features.managers

import android.content.Context
import com.azzahid.jezail.core.api.serverBindHost
import com.azzahid.jezail.core.data.Audit
import com.azzahid.jezail.core.data.Preferences
import com.azzahid.jezail.core.services.withRootFS
import com.azzahid.jezail.core.utils.downloadFile
import com.azzahid.jezail.core.utils.extractXZFile
import java.io.File

object FridaManager {
    private const val TAG = "FridaManager"
    private const val STOP_POLLS = 10
    private const val STOP_POLL_MILLIS = 200L
    val rootPath = File("/data/local/tmp/.jezail/frida")
    /** Validated: a configured name can neither escape [rootPath] nor carry shell syntax. */
    val fridaBinaryPath: File
        get() = File(rootPath, FridaCommands.requireValidBinaryName(Preferences.fridaBinaryName))

    /** Replaceable in tests; production always runs commands in the root shell. */
    internal var shell: ShellRunner = LibsuShellRunner
    internal var sleeper: (Long) -> Unit = { Thread.sleep(it) }
    internal var binaryExists: (File) -> Boolean = { it.exists() }

    /** The pinned Frida ABI for this device; devices without a pinned build are refused. */
    private fun abi(): String =
        FridaPin.abiFor(shell.run("getprop ro.product.cpu.abi").out.joinToString(" "))
            ?: error("No pinned Frida build for this device's ABI")

    fun getCurrentVersion(): String? {
        return runCatching {
            val result = shell.run("${FridaCommands.quote(fridaBinaryPath.absolutePath)} --version")
            if (result.isSuccess) {
                result.out.firstOrNull()?.trim()
            } else {
                null
            }
        }.getOrNull()
    }

    private suspend fun downloadAndInstall(context: Context) {
        val pinnedAbi = abi()
        val tmpDirPath = File(context.cacheDir, "frida")
        if (tmpDirPath.exists()) tmpDirPath.deleteRecursively()
        tmpDirPath.mkdirs()

        try {
            val xz = File(tmpDirPath, "frida-server.xz")
            downloadFile(FridaPin.downloadUrl(pinnedAbi), xz, FridaPin.MAX_DOWNLOAD_BYTES)
            if (!FridaPin.verifyArchive(pinnedAbi, xz)) {
                throw SecurityException("Frida download failed its integrity check; nothing was installed")
            }
            val downloaded = File(tmpDirPath, "frida-server")
            extractXZFile(xz, downloaded)
            if (!FridaPin.verifyBinary(pinnedAbi, downloaded)) {
                throw SecurityException("Extracted Frida binary failed its integrity check; nothing was installed")
            }
            withRootFS { rootfs ->
                val targetFile = rootfs.getFile(fridaBinaryPath.absolutePath)
                targetFile.parentFile?.mkdirs()
                downloaded.inputStream().use { input ->
                    targetFile.newOutputStream().use { output ->
                        input.copyTo(output)
                    }
                }
                targetFile.setExecutable(true, false)
            }
        } finally {
            tmpDirPath.deleteRecursively()
        }
    }

    suspend fun install(context: Context) {
        auditedInstall("frida.install") { downloadAndInstall(context) }
    }

    suspend fun updateToLatest(context: Context) {
        auditedInstall("frida.update") { downloadAndInstall(context) }
    }

    private suspend fun auditedInstall(event: String, block: suspend () -> Unit) {
        try {
            block()
            Audit.record(event, "success")
        } catch (t: Throwable) {
            Audit.record(event, "failure", mapOf("error" to (t::class.simpleName ?: "error")))
            throw t
        }
    }

    fun start(port: Int? = null) {
        val binary = fridaBinaryPath
        require(binaryExists(binary)) { "Frida server is not installed" }
        val chosenPort = FridaCommands.requireValidPort(port ?: Preferences.fridaPort)
        check(!isRunning()) { "Frida server is already running" }
        // Best effort: a failure leaves the digest check as the control, and is not a reason to refuse to start.
        runCatching { shell.run(FridaCommands.restrictInstallDirCommand(binary.absolutePath)) }
        verifyInstalledBinary(binary)
        val result = shell.run(
            "chmod +x ${FridaCommands.quote(binary.absolutePath)}",
            FridaCommands.startCommand(binary.absolutePath, chosenPort, serverBindHost(Preferences.exposeLan))
        )
        Audit.record(
            "frida.start", if (result.isSuccess) "success" else "failure",
            mapOf("port" to chosenPort.toString(), "host" to serverBindHost(Preferences.exposeLan))
        )
        if (!result.isSuccess) {
            val msg = buildString {
                appendLine(result.err.joinToString())
                appendLine(result.out.joinToString())
                appendLine("Failed to start Frida server")
                appendLine("Exit code: ${result.code}")
                appendLine("port: $chosenPort")
                appendLine("binary: ${fridaBinaryPath.absolutePath}")
                appendLine("exists ${fridaBinaryPath.exists()}")
                appendLine("canExecute ${fridaBinaryPath.canExecute()}")
                appendLine("canRead ${fridaBinaryPath.canRead()}")
            }
            error(msg)
        }
    }

    /** Refuses to run a binary that is not the pinned build (an unverified or replaced install). */
    private fun verifyInstalledBinary(binary: File) {
        val result = shell.run("sha256sum ${FridaCommands.quote(binary.absolutePath)}")
        val actual = FridaPin.parseSha256Sum(result.out.joinToString(" "))
        val expected = FridaPin.builds[abi()]?.binarySha256
        if (actual == null || expected == null || !FridaPin.matches(actual, expected)) {
            Audit.record("frida.start", "refused-integrity")
            throw SecurityException("Installed Frida server is not the pinned ${FridaPin.VERSION} build; reinstall it")
        }
    }

    private fun isRunning(): Boolean =
        shell.run(FridaCommands.isRunningCommand(fridaBinaryPath.absolutePath)).isSuccess

    /** Terminates the server and reports whether it is actually gone. Returns true if it was not running. */
    fun stop(): Boolean {
        val path = fridaBinaryPath.absolutePath
        shell.run(FridaCommands.terminateCommand(path))
        var stopped = false
        repeat(STOP_POLLS) {
            if (!stopped && !isRunning()) stopped = true
            if (!stopped) sleeper(STOP_POLL_MILLIS)
        }
        if (!stopped) {
            shell.run(FridaCommands.terminateCommand(path, force = true))
            sleeper(STOP_POLL_MILLIS)
            stopped = !isRunning()
        }
        Audit.record("frida.stop", if (stopped) "success" else "failure")
        return stopped
    }

    /**
     * Stop the server on its own thread (stopping polls the process, so never on the main thread). Used on server
     * shutdown and on token revocation, since the Frida server has no authentication of its own. Failures are
     * swallowed here and audited by [stop]; the returned thread lets a caller or test wait for it.
     */
    fun stopInBackground(stopper: () -> Boolean = ::stop): Thread =
        Thread { runCatching { stopper() } }.also { it.start() }

    fun getStatus(): Map<String, Any> {
        return mapOf(
            "isRunning" to isRunning(),
            "port" to Preferences.fridaPort,
            "version" to (getCurrentVersion() ?: "not installed")
        )
    }

    fun getInfo(): Map<String, Any> = buildMap {
        val currentVersion = getCurrentVersion()

        if (currentVersion != null) {
            put("currentVersion", currentVersion)
            put("installPath", fridaBinaryPath.absolutePath)
        } else {
            put("currentVersion", "not installed")
            put("installPath", "not installed")
        }

        put("latestVersion", FridaPin.VERSION)
        put("pinnedVersion", FridaPin.VERSION)
        put("needsUpdate", currentVersion != null && currentVersion != FridaPin.VERSION)

        put("port", Preferences.fridaPort)
        put("binaryName", Preferences.fridaBinaryName)
        put("abi", runCatching { abi() }.getOrElse { "unsupported" })
    }


}
