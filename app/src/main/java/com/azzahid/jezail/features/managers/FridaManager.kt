package com.azzahid.jezail.features.managers

import android.content.Context
import com.azzahid.jezail.core.api.serverBindHost
import com.azzahid.jezail.core.data.Audit
import com.azzahid.jezail.core.data.Preferences
import com.azzahid.jezail.core.services.withRootFS
import com.azzahid.jezail.core.utils.downloadFile
import com.azzahid.jezail.core.utils.extractXZFile
import com.topjohnwu.superuser.Shell
import org.json.JSONObject
import java.io.File
import java.net.URL
import javax.net.ssl.HttpsURLConnection

object FridaManager {
    private const val TAG = "FridaManager"
    private const val STOP_POLLS = 10
    private const val STOP_POLL_MILLIS = 200L
    val rootPath = File("/data/local/tmp/.jezail/frida")
    /** Validated: a configured name can neither escape [rootPath] nor carry shell syntax. */
    val fridaBinaryPath: File
        get() = File(rootPath, FridaCommands.requireValidBinaryName(Preferences.fridaBinaryName))

    private val supportedAbi = listOf("arm64", "arm", "x86", "x86_64")

    private val abi: String by lazy {
        val abiResult = Shell.cmd("getprop ro.product.cpu.abi").exec()
        supportedAbi.firstOrNull { abiResult.out.joinToString().contains(it) }
            ?: error("Unsupported ABI")
    }

    private fun getDownloadUrl(version: String) =
        "https://github.com/frida/frida/releases/download/$version/frida-server-$version-android-$abi.xz"

    private fun fetchLatestVersion(): String {
        val url = URL("https://api.github.com/repos/frida/frida/releases/latest")
        val connection = url.openConnection() as HttpsURLConnection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = 10000
            connection.readTimeout = 10000
            connection.setRequestProperty("Accept", "application/json")
            if (connection.responseCode != 200) {
                throw IllegalStateException("Github API returned: ${connection.responseMessage} code: ${connection.responseCode}")
            }
            return connection.inputStream.bufferedReader().use {
                JSONObject(it.readText()).getString("tag_name")
            }
        } finally {
            connection.disconnect()
        }
    }

    fun getCurrentVersion(): String? {
        return runCatching {
            val result = Shell.cmd("${FridaCommands.quote(fridaBinaryPath.absolutePath)} --version").exec()
            if (result.isSuccess) {
                result.out.firstOrNull()?.trim()
            } else {
                null
            }
        }.getOrNull()
    }

    private suspend fun downloadAndInstall(context: Context) {
        val latestVersion = fetchLatestVersion()

        val tmpDirPath = File(context.cacheDir, "frida")
        if (tmpDirPath.exists()) tmpDirPath.deleteRecursively()
        tmpDirPath.mkdirs()

        try {
            val xz = File(tmpDirPath, "frida-server.xz")
            downloadFile(getDownloadUrl(latestVersion), xz)
            val downloaded = File(tmpDirPath, "frida-server")
            extractXZFile(xz, downloaded)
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
        require(binary.exists())
        val chosenPort = FridaCommands.requireValidPort(port ?: Preferences.fridaPort)
        check(!isRunning()) { "Frida server is already running" }
        val result = Shell.cmd(
            "chmod +x ${FridaCommands.quote(binary.absolutePath)}",
            FridaCommands.startCommand(binary.absolutePath, chosenPort, serverBindHost(Preferences.exposeLan))
        ).exec()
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

    private fun isRunning(): Boolean =
        Shell.cmd(FridaCommands.isRunningCommand(fridaBinaryPath.absolutePath)).exec().isSuccess

    /** Terminates the server and reports whether it is actually gone. Returns true if it was not running. */
    fun stop(): Boolean {
        val path = fridaBinaryPath.absolutePath
        Shell.cmd(FridaCommands.terminateCommand(path)).exec()
        var stopped = false
        repeat(STOP_POLLS) {
            if (!stopped && !isRunning()) stopped = true
            if (!stopped) Thread.sleep(STOP_POLL_MILLIS)
        }
        if (!stopped) {
            Shell.cmd(FridaCommands.terminateCommand(path, force = true)).exec()
            Thread.sleep(STOP_POLL_MILLIS)
            stopped = !isRunning()
        }
        Audit.record("frida.stop", if (stopped) "success" else "failure")
        return stopped
    }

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

        runCatching {
            val latest = fetchLatestVersion()
            put("latestVersion", latest)
            put("needsUpdate", currentVersion != null && currentVersion != latest)
        }.getOrElse {
            put("latestVersion", it.message ?: "Failed to fetch latest version")
            put("needsUpdate", false)
        }

        put("port", Preferences.fridaPort)
        put("binaryName", Preferences.fridaBinaryName)
        put("abi", abi)
    }


}
