// NEWDAYS: the pos foreground notification (spec PHASE5 s7.1): channel importance MIN, silent, no badge, title
// "Newdays Support", no text, no actions (no stop), no per-connection notifications. POST_NOTIFICATIONS stays
// declared and is never requested (s14.2 P4); without it Android hides the notice and the service still runs.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import com.carriez.flutter_hbb.MainActivity
import com.carriez.flutter_hbb.R

object PosNotification {
    fun startForeground(service: Service) {
        val manager = service.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                PosPolicy.NOTIFICATION_CHANNEL_ID, PosPolicy.APP_NAME, NotificationManager.IMPORTANCE_MIN
            ).apply {
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
                lockscreenVisibility = Notification.VISIBILITY_SECRET
            }
            manager.createNotificationChannel(channel)
        }
        // Tapping the notice opens the Support screen (not an action button).
        val open = Intent(service, MainActivity::class.java).apply {
            action = Intent.ACTION_MAIN
            addCategory(Intent.CATEGORY_LAUNCHER)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
        }
        val piFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val notification = NotificationCompat.Builder(service, PosPolicy.NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.newdays_stat)
            .setContentTitle(PosPolicy.APP_NAME)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setContentIntent(PendingIntent.getActivity(service, 0, open, piFlags))
            .build()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                // specialUse only: never mediaProjection or microphone in pos (s7.1).
                service.startForeground(PosPolicy.NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                service.startForeground(PosPolicy.NOTIFICATION_ID, notification)
            }
        } catch (e: RuntimeException) {
            // E.g. ForegroundServiceStartNotAllowedException when Android restarts the START_STICKY service from the
            // background (Android 12+). Never crash the process; the service then runs as a background service until
            // Android stops it, and boot, update or opening the app starts it again. Class name only, no details.
            Log.w(TAG, "startForeground refused: ${e.javaClass.simpleName}")
        }
    }

    private const val TAG = "NewdaysPos"
}
