package com.hooker

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

/** Durable outcome notifications. Permission prompts are owned by the foreground Activity. */
internal object HookerNotifications {
    private const val CHANNEL_ID = "hooker_transfer_outcomes"
    private const val CHANNEL_NAME = "Transfer outcomes"
    private const val NOTIFICATION_ID = 226

    fun hasPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** True only when the app can currently publish a durable outcome notification. */
    fun canReportOutcomes(context: Context): Boolean {
        ensureChannel(context)
        if (!hasPermission(context)) return false
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (!manager.areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = manager.getNotificationChannel(CHANNEL_ID) ?: return false
            if (channel.importance == NotificationManager.IMPORTANCE_NONE) return false
        }
        return true
    }

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "Persistent status for Hooker diagnostics and transfer outcomes."
                }
            )
        }
    }

    fun postOutcome(context: Context, title: String, result: String): Boolean {
        if (!canReportOutcomes(context)) {
            DiagnosticLogger.w("Hooker", "Outcome notification unavailable: POST_NOTIFICATIONS permission not granted")
            return false
        }
        return try {
            val intent = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                NOTIFICATION_ID,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle(title)
                .setContentText(result.take(180))
                .setStyle(Notification.BigTextStyle().bigText(result.take(180)))
                .setContentIntent(pendingIntent)
                .setCategory(Notification.CATEGORY_STATUS)
                .setAutoCancel(true)
                .build()
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.notify(NOTIFICATION_ID, notification)
            true
        } catch (error: Exception) {
            DiagnosticLogger.e("Hooker", "Outcome notification failed: " + error.javaClass.simpleName)
            false
        }
    }
}
