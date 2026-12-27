package com.azzahid.jezail.features.managers

import android.content.Context
import com.azzahid.jezail.core.data.Audit
import com.azzahid.jezail.core.services.withRootFS
import com.topjohnwu.superuser.CallbackList
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.runBlocking
import java.util.concurrent.Executor

private val direct = Executor { it.run() }

/**
 * Runs the capture command in a root shell of its own, so the long-running injector never blocks the shared shell that every other
 * command uses. Output lines arrive on the shell's reader thread; closing the shell ends the job.
 */
internal object LibsuCaptureLauncher : CaptureLauncher {
    override fun launch(command: String, onLine: (String) -> Unit, onExit: () -> Unit): CaptureProcess {
        val shell = Shell.Builder.create().setFlags(Shell.FLAG_MOUNT_MASTER).setTimeout(10).build()
        val lines = object : CallbackList<String>(direct) {
            override fun onAddElement(e: String) = onLine(e)
        }
        shell.newJob().add(command).to(lines).submit(direct) { onExit() }
        return object : CaptureProcess {
            override fun close() {
                runCatching { shell.close() }
            }
        }
    }
}

/** The one [FridaCapture] of the app, wired to the root shell, the pinned injector, the bundled trace script and the audit log. */
internal object FridaCaptureHub {
    @Volatile
    private var instance: FridaCapture? = null

    fun get(context: Context): FridaCapture = instance ?: synchronized(this) {
        instance ?: build(context.applicationContext).also { instance = it }
    }

    private fun build(app: Context) = FridaCapture(
        shell = LibsuShellRunner,
        launcher = LibsuCaptureLauncher,
        binaryPath = FridaInjectManager.binaryPath.absolutePath,
        traceScript = {
            val bundle = app.assets.open("frida/trace.js").bufferedReader().use { it.readText() }
            com.azzahid.jezail.core.data.models.FridaExtension.compose(
                bundle, com.azzahid.jezail.core.data.Preferences.fridaExtension, com.azzahid.jezail.core.data.Preferences.fridaExtensionOn,
            )
        },
        writeScript = { path, text ->
            runBlocking {
                withRootFS { fs ->
                    val target = fs.getFile(path)
                    target.parentFile?.mkdirs()
                    target.newOutputStream().use { it.write(text.toByteArray(Charsets.UTF_8)) }
                }
            }
        },
        injectVerified = FridaInjectManager::isInstalledAndVerified,
        audit = { event, outcome, detail -> Audit.record(event, outcome, detail) },
    )
}
