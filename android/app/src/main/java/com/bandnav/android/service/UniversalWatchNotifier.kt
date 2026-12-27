package com.bandnav.android.service

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.bandnav.android.R

/**
 * Posts high-priority pure-ASCII notifications so legacy watches mirror turn
 * cues and buzz on every update without relying on the Mi Band 9 SPP protocol.
 */
class UniversalWatchNotifier(context: Context) {
    private val appContext = context.applicationContext

    fun post(title: String, body: String) {
        if (!canPostNotifications()) return
        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        ensureChannel(nm)
        val notification = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            // Legacy watches only buzz when the notification re-alerts on updates.
            .setOnlyAlertOnce(false)
            .setAutoCancel(true)
            .build()
        runCatching {
            nm.notify(NOTIFICATION_ID, notification)
        }
    }

    fun cancel() {
        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        runCatching {
            nm.cancel(NOTIFICATION_ID)
        }
    }

    private fun ensureChannel(nm: NotificationManager) {
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            CHANNEL_NAME,
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Pure-ASCII turn notifications forwarded to legacy watches."
            enableVibration(true)
        }
        nm.createNotificationChannel(channel)
    }

    private fun canPostNotifications(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    companion object {
        const val CHANNEL_ID = "navil_universal_watch"
        const val CHANNEL_NAME = "Universal Watch Alerts"
        const val NOTIFICATION_ID = 4102
    }
}
