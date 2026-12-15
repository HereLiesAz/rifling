package com.azzahid.jezail.ui.viewmodels

import android.app.Application
import android.os.Handler
import android.os.Looper
import com.azzahid.jezail.core.data.Preferences
import com.azzahid.jezail.core.services.BridgeDevice
import com.azzahid.jezail.core.services.BridgeServiceControl
import com.azzahid.jezail.core.services.BridgeSettings
import com.azzahid.jezail.core.services.HttpServerService
import com.azzahid.jezail.core.services.RootFSService
import com.azzahid.jezail.features.managers.AdbManager
import com.azzahid.jezail.features.managers.AuthManager
import com.azzahid.jezail.features.managers.FridaManager
import com.azzahid.jezail.features.managers.FridaPin
import com.azzahid.jezail.ui.model.FridaUi
import com.topjohnwu.superuser.Shell

/** The saved settings, read and written through [Preferences]. */
internal object PreferencesBridgeSettings : BridgeSettings {
    override var serverPort: Int
        get() = Preferences.serverPort
        set(value) { Preferences.serverPort = value }
    override var exposeLan: Boolean
        get() = Preferences.exposeLan
        set(value) { Preferences.exposeLan = value }
    override var startOnBoot: Boolean
        get() = Preferences.serverStartOnBoot
        set(value) { Preferences.serverStartOnBoot = value }
    override var adbPort: Int
        get() = Preferences.adbPort
        set(value) { Preferences.adbPort = value }
    override val authPin: String get() = Preferences.authPin
}

/** The device, through libsu and the managers. Everything here blocks: [com.azzahid.jezail.core.services.BridgeRepository] calls it on IO. */
internal class AndroidBridgeDevice(private val application: Application) : BridgeDevice {
    override fun detectRoot(fresh: Boolean): Boolean {
        // libsu caches the first shell it builds, a refused one included, so asking again means closing a cached shell that has no root.
        if (fresh) runCatching { Shell.getCachedShell()?.takeIf { !it.isRoot }?.close() }
        val root = Shell.getShell().isRoot
        // Root that arrives late still needs the file-system service JezailApp binds at launch; binding is a main-thread call.
        if (root) Handler(Looper.getMainLooper()).post { RootFSService.bind(application) }
        return root
    }

    override fun ensureProvisioned() = AuthManager.ensureProvisioned()

    override fun regeneratePin() = AuthManager.regeneratePin()

    override fun adbRunning(): Boolean = AdbManager.getStatus()["isRunning"] as? Boolean ?: false

    override suspend fun adbStart(port: Int) = AdbManager.start(port)

    override fun adbStop() = AdbManager.stop()

    override fun frida(): FridaUi {
        val running = FridaManager.getStatus()["isRunning"] as? Boolean ?: false
        return FridaUi(running, Preferences.fridaPort.takeIf { running }, FridaPin.VERSION)
    }

    override val pinnedFridaVersion: String get() = FridaPin.VERSION
}

/** Start and stop requests to the foreground service. The answer arrives on [HttpServerService.reports]. */
internal class ServiceControl(private val application: Application) : BridgeServiceControl {
    override fun start(port: Int) = HttpServerService.start(application, port)

    override fun stop() = HttpServerService.stop(application)
}
