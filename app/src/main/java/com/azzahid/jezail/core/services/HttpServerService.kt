package com.azzahid.jezail.core.services

import android.R
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build.VERSION.SDK_INT
import android.os.Build.VERSION_CODES.O
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.azzahid.jezail.MainActivity
import com.azzahid.jezail.core.api.ALL_INTERFACES_HOST
import com.azzahid.jezail.core.api.BridgeTls
import com.azzahid.jezail.core.api.LOOPBACK_HOST
import com.azzahid.jezail.core.api.buildServer
import com.azzahid.jezail.core.api.serverBindHost
import com.azzahid.jezail.core.data.Audit
import com.azzahid.jezail.core.data.Preferences
import java.io.File
import com.azzahid.jezail.core.utils.getLocalIpAddress
import com.azzahid.jezail.features.managers.AuthManager
import com.azzahid.jezail.features.managers.FridaManager
import kotlinx.coroutines.flow.StateFlow

internal fun stopFridaForServerShutdown(stop: () -> Boolean = FridaManager::stop): Thread =
    FridaManager.stopInBackground(stop)

class HttpServerService : Service() {

    companion object {
        private const val TAG = "HttpServerService"
        private const val NOTIFICATION_ID = 1
        private const val CHANNEL_ID = "http_server_channel"
        private const val ACTION_START_SERVER = "start_server"
        private const val ACTION_STOP_SERVER = "stop_server"
        private const val EXTRA_PORT = "port"
        private const val DEFAULT_PORT = 8080

        private val board = ServerReportBoard()

        /**
         * What the service says about itself, for the UI. In-process, so it needs no binding: the UI used to bind and read a status
         * that answered with the default port when stopped, which overwrote the saved port.
         */
        val reports: StateFlow<ServerReport> get() = board.report

        private fun startService(context: Context, action: String, port: Int) {
            val intent = Intent(context, HttpServerService::class.java).apply {
                this.action = action
                putExtra(EXTRA_PORT, port)
            }
            try {
                if (SDK_INT >= O) context.startForegroundService(intent)
                else context.startService(intent)
                Log.d(TAG, "Requested to $action")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to $action service", e)
                if (action == ACTION_START_SERVER) {
                    board.publish(ServerState.Failed("Android would not start the bridge service: ${e.message ?: e::class.simpleName}."))
                }
            }
        }

        fun start(context: Context, port: Int) = startService(context, ACTION_START_SERVER, port)

        fun stop(context: Context) = startService(context, ACTION_STOP_SERVER, DEFAULT_PORT)
    }

    private var port = DEFAULT_PORT
    private var httpServer = buildServer(port)
    private var isServerRunning = false
    private var bindHost = LOOPBACK_HOST

    override fun onBind(intent: Intent): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "Service created")
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            // The notification's Restart carries no port: the saved one is the truth, not whatever this instance last used.
            ACTION_START_SERVER -> startHttpServer(intent.getIntExtra(EXTRA_PORT, Preferences.serverPort))
            ACTION_STOP_SERVER -> stopHttpServer()
        }
        return START_STICKY
    }

    private fun startHttpServer(port: Int) {
        this.port = port
        board.publish(ServerState.Starting)
        httpServer.stop()
        val host = serverBindHost(Preferences.exposeLan)
        AuthManager.ensureProvisioned()
        try {
            // Off the device itself the server is HTTPS, with a certificate made on this device for this installation.
            val tls = if (host == ALL_INTERFACES_HOST) {
                if (Preferences.bridgeTlsPassword.isEmpty()) Preferences.bridgeTlsPassword = String(BridgeTls.newPassword())
                BridgeTls.ensure(File(filesDir, "tls"), Preferences.bridgeTlsPassword.toCharArray()).also { Preferences.bridgeTlsSha256 = it.sha256 }
            } else null
            httpServer = buildServer(port, host, tls).apply { start() }
            bindHost = host
            Audit.record("server.start", "success", mapOf("host" to host, "port" to port.toString()))
            isServerRunning = true
            startForeground(NOTIFICATION_ID, createNotification(port))
            board.publish(ServerState.Running(host, port))
            Log.i(TAG, "Server started on $host:$port")
        } catch (e: Exception) {
            isServerRunning = false
            Audit.record("server.start", "failure", mapOf("host" to host, "port" to port.toString()))
            Log.e(TAG, "Failed to start server on port $port", e)
            board.publish(ServerState.Failed(StartFailure.reason(e, port)))
            startForeground(NOTIFICATION_ID, createNotification(port))
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    /** The Frida server has no authentication of its own: it must not outlive the server that gates it. */
    private fun stopFridaOffMainThread() {
        stopFridaForServerShutdown()
    }

    private fun stopHttpServer() {
        stopFridaOffMainThread()
        try {
            httpServer.stop(gracePeriodMillis = 1000, timeoutMillis = 5000)
            isServerRunning = false
            Audit.record("server.stop", "success")
            Log.i(TAG, "Server stopped")
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping server", e)
        } finally {
            board.publish(ServerState.Stopped)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun createNotificationChannel() {
        if (SDK_INT >= O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "HTTP Server Service", NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Rifling HTTP Server Status"
                setSound(null, null)
                enableVibration(false)
            }
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(
                channel
            )
        }
    }

    private fun createNotification(port: Int): Notification {
        val statusText = ServerAddress.notificationText(isServerRunning, bindHost, port, ::getLocalIpAddress)

        fun pendingServiceIntent(action: String, requestCode: Int) = PendingIntent.getService(
            this,
            requestCode,
            Intent(this, HttpServerService::class.java).apply { this.action = action },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val mainPendingIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            }, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID).setContentTitle("Rifling Server")
            .setContentText(statusText).setSmallIcon(R.drawable.ic_dialog_info).setColor(
                ContextCompat.getColor(
                    this, if (isServerRunning) R.color.holo_green_dark else R.color.holo_red_dark
                )
            ).setContentIntent(mainPendingIntent).setOngoing(true).addAction(
                R.drawable.ic_media_pause, "Stop", pendingServiceIntent(ACTION_STOP_SERVER, 1)
            ).addAction(
                R.drawable.ic_popup_sync, "Restart", pendingServiceIntent(ACTION_START_SERVER, 2)
            ).setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText("Server Status: $statusText\nTap to open app, use buttons to control server")
            ).build()
    }

    private fun updateNotification() {
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(
            NOTIFICATION_ID, createNotification(port)
        )
    }


    override fun onDestroy() {
        Log.d(TAG, "Service destroyed")
        stopFridaOffMainThread()
        httpServer.stop(gracePeriodMillis = 1000, timeoutMillis = 5000)
        // A failure stays on the board until the next start: it is the reason the user is looking at a stopped bridge.
        if (board.report.value.state !is ServerState.Failed) board.publish(ServerState.Stopped)
        super.onDestroy()
    }
}