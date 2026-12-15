package com.azzahid.jezail.core.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.azzahid.jezail.core.services.DebugModeNotifier

/** Puts the debuggable-mode reminder back when the user dismisses it; the notifier removes it itself once the mode is off and restarted. */
class DebugModeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != DebugModeNotifier.RESYNC) return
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
