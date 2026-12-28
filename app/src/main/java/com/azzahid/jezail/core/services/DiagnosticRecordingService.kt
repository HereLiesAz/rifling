package com.azzahid.jezail.core.services

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.azzahid.jezail.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Visible, non-sticky foreground owner of an explicitly requested diagnostic session. */
class DiagnosticRecordingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val recorder by lazy { DiagnosticRecorder.get(application) }
    private var promoted = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            STOP -> {
                recorder.stop()
                if (!promoted) stopSelf(startId)
            }
            START -> {
                if (promoted) return START_NOT_STICKY
                try {
                    ensureChannel(this)
                    startForeground(ID, notification())
                    promoted = true
                    if (!recorder.servicePromoted() || !recorder.beginRequested()) {
                        stopSelf(startId)
                        return START_NOT_STICKY
                    }
                    // Keep the service alive until the final checkpoint attempt completes.
                    scope.launch {
                        combine(recorder.session, recorder.saving) { session, saving ->
                            session?.stopped == true && !saving
                        }.collect { finished ->
                            if (finished) stopSelf()
                        }
                    }
                } catch (_: Exception) {
                    recorder.cancelStart("Could not promote recording to foreground.")
                    recorder.stop()
                    stopSelf(startId)
                }
            }
            else -> stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun notification() = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(android.R.drawable.ic_dialog_info)
        .setContentTitle("Rifling recording")
        .setContentText("Local diagnostics active · Tap Stop to end")
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setContentIntent(PendingIntent.getActivity(
            this, ID, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        ))
        .addAction(android.R.drawable.ic_media_pause, "Stop", PendingIntent.getService(
            this, ID, Intent(this, DiagnosticRecordingService::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        ))
        .build()

    override fun onDestroy() {
        scope.cancel()
        recorder.serviceDestroyed()
        if (promoted) stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        private const val START = "rifling.diagnostics.START"
        private const val STOP = "rifling.diagnostics.STOP"
        private const val CHANNEL = "rifling_diagnostic_recording"
        private const val ID = 41

        private fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= 26) {
                val manager = context.getSystemService(NotificationManager::class.java) ?: return
                if (manager.getNotificationChannel(CHANNEL) == null) {
                    manager.createNotificationChannel(
                        NotificationChannel(CHANNEL, "Diagnostic recording", NotificationManager.IMPORTANCE_LOW)
                    )
                }
            }
        }

        /** Do not begin or continue capture without a visible notification channel. */
        internal fun notificationAvailable(context: Context): Boolean {
            ensureChannel(context)
            if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
            if (Build.VERSION.SDK_INT < 26) return true
            val channel = context.getSystemService(NotificationManager::class.java)
                ?.getNotificationChannel(CHANNEL) ?: return false
            return channel.importance != NotificationManager.IMPORTANCE_NONE
        }

        internal fun requestStart(context: Context) {
            ContextCompat.startForegroundService(context,
                Intent(context, DiagnosticRecordingService::class.java).setAction(START))
        }
    }
}
