package com.azzahid.jezail.core.services

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.azzahid.jezail.MainActivity
import com.azzahid.jezail.core.data.Audit
import com.azzahid.jezail.core.data.Preferences
import com.azzahid.jezail.core.receivers.DebugModeReceiver
import com.azzahid.jezail.features.managers.DebugMode
import com.azzahid.jezail.features.managers.DebugModeStore
import com.azzahid.jezail.features.managers.LibsuShellRunner
import com.azzahid.jezail.features.managers.reminder

/** [DebugModeStore] over the app's preferences. */
internal object PreferencesDebugModeStore : DebugModeStore {
    override var requested: Boolean
        get() = Preferences.debugModeRequested
        set(value) { Preferences.debugModeRequested = value }
    override var pendingDisable: Boolean
        get() = Preferences.debugModePendingDisable
        set(value) { Preferences.debugModePendingDisable = value }
}

/**
 * The persistent reminder for debuggable device mode. One ongoing notification, shown whenever the mode is on or a restart is owed;
 * removed only when the mode is off and the phone has been restarted since. Because Android 14 lets the user swipe away an ongoing
 * notification, dismissing it fires a broadcast that puts it straight back. It is re-evaluated at launch, at boot and after every
 * change, from the system property itself, so it cannot go stale.
 */
internal object DebugModeNotifier {
    private const val CHANNEL = "rifling_debug_mode"
    private const val ID = 43
    const val RESYNC = "rifling.debugmode.RESYNC"

    /** The mode, wired to the root shell, the preferences and this notifier. */
    fun mode(context: Context): DebugMode = DebugMode(
        shell = LibsuShellRunner,
        store = PreferencesDebugModeStore,
        propertyOn = DebugMode.Companion::readProperty,
        notificationsAvailable = { available(context) },
        audit = { event, outcome, detail -> Audit.record(event, outcome, detail) },
    )

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(CHANNEL) == null) {
                manager.createNotificationChannel(NotificationChannel(CHANNEL, "Debuggable device mode", NotificationManager.IMPORTANCE_LOW))
            }
        }
    }

    /** Whether the reminder can actually be seen: notifications allowed for the app, and the channel not switched off. */
    fun available(context: Context): Boolean {
        ensureChannel(context)
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT < 26) return true
        val channel = context.getSystemService(NotificationManager::class.java)?.getNotificationChannel(CHANNEL) ?: return false
        return channel.importance != NotificationManager.IMPORTANCE_NONE
    }

    /** Show, update or remove the reminder to match the mode's state now. Blocking (it reads a property); call off the main thread. */
    @Suppress("MissingPermission") // POST_NOTIFICATIONS is declared; areNotificationsEnabled is checked first.
    fun sync(context: Context) {
        val app = context.applicationContext
        val manager = NotificationManagerCompat.from(app)
        val reminder = mode(app).state().reminder()
        if (reminder == null) {
            manager.cancel(ID)
            return
        }
        ensureChannel(app)
        if (!manager.areNotificationsEnabled()) return
        val open = PendingIntent.getActivity(app, ID, Intent(app, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val dismissed = PendingIntent.getBroadcast(
            app, ID, Intent(app, DebugModeReceiver::class.java).setAction(RESYNC),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        manager.notify(
            ID,
            NotificationCompat.Builder(app, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle(reminder.title)
                .setContentText(reminder.text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(reminder.text))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setContentIntent(open)
                .setDeleteIntent(dismissed)
                .build(),
        )
    }
}
