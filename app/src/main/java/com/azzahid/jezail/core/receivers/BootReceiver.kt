package com.azzahid.jezail.core.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.azzahid.jezail.core.data.Preferences
import com.azzahid.jezail.core.services.DebugModeNotifier
import com.azzahid.jezail.core.services.HttpServerService

/** The server starts at boot only when the user explicitly enabled it. */
internal fun shouldStartOnBoot(action: String?, startOnBoot: Boolean): Boolean =
    startOnBoot && Intent.ACTION_BOOT_COMPLETED == action

class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (shouldStartOnBoot(intent.action, Preferences.serverStartOnBoot)) {
            HttpServerService.start(context, Preferences.serverPort)
        }
        // The debuggable-mode reminder must come back after a restart, which is exactly when the mode takes effect.
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            val pending = goAsync()
            Thread {
                try {
                    DebugModeNotifier.sync(context)
                } finally {
                    pending.finish()
                }
            }.start()
        }
    }
}
