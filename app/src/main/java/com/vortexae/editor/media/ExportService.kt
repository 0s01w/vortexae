package com.vortexae.editor.media

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.vortexae.editor.MainActivity
import com.vortexae.editor.storage.LocalProjectStore
import java.io.File
import kotlin.concurrent.thread

/**
 * Foreground service for background export. Notification carries
 * pause/resume/cancel actions; progress is mirrored to [ExportState]
 * for the UI and to the notification for when the app is backgrounded.
 */
class ExportService : Service() {

    @Volatile private var engine: ExportEngine? = null
    @Volatile private var worker: Thread? = null
    @Volatile private var lastNotifyAt = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE -> engine?.paused = true
            ACTION_RESUME -> engine?.paused = false
            ACTION_CANCEL -> engine?.cancelled = true
            ACTION_START -> startExport(intent)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        engine?.cancelled = true
        super.onDestroy()
    }

    private fun startExport(intent: Intent) {
        // startForeground MUST be called promptly after
        // startForegroundService, even on error paths, or Android kills
        // the app with a foreground-service timeout crash.
        createChannel()
        startForegroundCompat(buildNotification(0f, "Export shuru ho raha hai…"))
        if (worker?.isAlive == true) return
        val projectId = intent.getStringExtra(EXTRA_PROJECT_ID)
        if (projectId == null) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        val resolution = intent.getStringExtra(EXTRA_RESOLUTION) ?: "1080p"
        val safeMode = intent.getBooleanExtra(EXTRA_SAFE_MODE, false)

        val store = LocalProjectStore.fromContext(this)
        val project = store.manager.load(projectId)
        if (project == null) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        val settings = ExportSettings.forResolution(
            resolution, project, store.exportsDir,
        )
        startForegroundCompat(
            buildNotification(0f, "Exporting ${project.name}…")
        )

        val exportEngine = ExportEngine(this, project, settings, safeMode) { progress, phase, message ->
            val now = System.currentTimeMillis()
            val terminal = phase == ExportPhase.DONE ||
                phase == ExportPhase.FAILED || phase == ExportPhase.CANCELLED
            if (terminal || now - lastNotifyAt > 500) {
                lastNotifyAt = now
                val manager = getSystemService(NotificationManager::class.java)
                manager.notify(
                    NOTIFICATION_ID,
                    buildNotification(
                        progress, "$message • ${(progress * 100).toInt()}%",
                    ),
                )
            }
            if (phase == ExportPhase.DONE || phase == ExportPhase.FAILED ||
                phase == ExportPhase.CANCELLED
            ) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        engine = exportEngine
        worker = thread(name = "VortexAE-Export", isDaemon = true) {
            exportEngine.run()
        }
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                NOTIFICATION_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(progress: Float, text: String): Notification {
        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        fun actionIntent(action: String, requestCode: Int): PendingIntent =
            PendingIntent.getService(
                this, requestCode,
                Intent(this, ExportService::class.java).setAction(action),
                PendingIntent.FLAG_IMMUTABLE,
            )
        val paused = engine?.paused == true
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("VortexAE Export")
            .setContentText(text)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, (progress * 100).toInt(), progress <= 0f)
            .addAction(
                0, if (paused) "Resume" else "Pause",
                actionIntent(if (paused) ACTION_RESUME else ACTION_PAUSE, 1),
            )
            .addAction(0, "Cancel", actionIntent(ACTION_CANCEL, 2))
            .build()
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID, "Export", NotificationManager.IMPORTANCE_LOW,
                ).apply { description = "Video export progress" }
            )
        }
    }

    companion object {
        private const val CHANNEL_ID = "vortexae_export"
        private const val NOTIFICATION_ID = 42
        const val ACTION_START = "com.vortexae.editor.EXPORT_START"
        const val ACTION_PAUSE = "com.vortexae.editor.EXPORT_PAUSE"
        const val ACTION_RESUME = "com.vortexae.editor.EXPORT_RESUME"
        const val ACTION_CANCEL = "com.vortexae.editor.EXPORT_CANCEL"
        const val EXTRA_PROJECT_ID = "project_id"
        const val EXTRA_RESOLUTION = "resolution"
        const val EXTRA_SAFE_MODE = "safe_mode"

        fun start(context: Context, projectId: String, resolution: String, safeMode: Boolean) {
            val intent = Intent(context, ExportService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_PROJECT_ID, projectId)
                putExtra(EXTRA_RESOLUTION, resolution)
                putExtra(EXTRA_SAFE_MODE, safeMode)
            }
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun pause(context: Context) = send(context, ACTION_PAUSE)
        fun resume(context: Context) = send(context, ACTION_RESUME)
        fun cancel(context: Context) = send(context, ACTION_CANCEL)

        private fun send(context: Context, action: String) {
            context.startService(Intent(context, ExportService::class.java).setAction(action))
        }
    }
}
