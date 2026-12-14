package com.azzahid.jezail.core.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.azzahid.jezail.core.data.Preferences
import com.azzahid.jezail.core.services.HttpServerService

/** The server starts at boot only when the user explicitly enabled it. */
internal fun shouldStartOnBoot(action: String?, startOnBoot: Boolean): Boolean =
    startOnBoot && Intent.ACTION_BOOT_COMPLETED == action

class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (shouldStartOnBoot(intent.action, Preferences.serverStartOnBoot)) {
            HttpServerService.start(context, Preferences.serverPort)
        }
    }
}
