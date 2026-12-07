package app.mobilemoe.chat.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.mobilemoe.chat.MainActivity
import app.mobilemoe.chat.MoEApp
import app.mobilemoe.chat.R
import java.util.concurrent.atomic.AtomicInteger

/**
 * Does no work itself. While a reply is generated (or a model is imported) the heavy lifting runs
 * in this process or in a child process of it; being a foreground service stops Android from
 * freezing/killing the app the moment the user switches to another app.
 */
class KeepAliveService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildNotification(DEFAULT_TEXT),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
            )
            foregroundStarted = true
            // stop() never stops a service that has not reached startForeground() yet (see there), so a
            // user that already called stop() (e.g. an import that failed at once) is handled here.
            if (users.get() <= 0) stopSelf()
        } catch (e: Exception) {
            // e.g. started while the app is not allowed to run a foreground service; the work still
            // runs, it just is not protected from being frozen in the background.
            stopSelf()
        }
    }

    override fun onDestroy() {
        foregroundStarted = false
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val text = intent?.getStringExtra(EXTRA_TEXT)
        // users == 0: the work already finished and the service is going down; a notification posted now
        // (it is ongoing) could outlive the service.
        if (text != null && users.get() > 0) {
            try {
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(text))
            } catch (e: Exception) {
                // cosmetic only
            }
        }
        return START_NOT_STICKY
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, MoEApp.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_moe)
            .setContentTitle("MobileMoE")
            .setContentText(text)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(open)
            .build()
    }

    companion object {
        private const val NOTIFICATION_ID = 1001
        private const val EXTRA_TEXT = "text"
        private const val DEFAULT_TEXT = "正在本机生成回复…"

        private val users = AtomicInteger(0)

        /** True from the moment the service called startForeground() until it is destroyed. */
        @Volatile
        private var foregroundStarted = false

        /** Every call must be balanced by one [stop] call. */
        fun start(context: Context, text: String = DEFAULT_TEXT) {
            users.incrementAndGet()
            try {
                val intent = Intent(context, KeepAliveService::class.java)
                intent.putExtra(EXTRA_TEXT, text)
                ContextCompat.startForegroundService(context, intent)
            } catch (e: Exception) {
                // best effort
            }
        }

        fun stop(context: Context) {
            if (users.updateAndGet { if (it > 0) it - 1 else 0 } == 0) {
                // Stopping a service that was started with startForegroundService() before it called
                // startForeground() makes Android kill the app ("Context.startForegroundService() did not
                // then call Service.startForeground()"). That happens when the work fails within
                // milliseconds, so in that case onCreate() stops the service right after startForeground().
                if (!foregroundStarted) return
                try {
                    context.stopService(Intent(context, KeepAliveService::class.java))
                } catch (e: Exception) {
                    // best effort
                }
            }
        }
    }
}
