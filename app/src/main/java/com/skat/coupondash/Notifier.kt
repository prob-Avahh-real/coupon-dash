package com.skat.coupondash

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build

object Notifier {

    const val CHANNEL_RUN = "run"
    const val CHANNEL_ALERT = "alert"
    const val NOTIF_ONGOING = 42
    const val NOTIF_RESULT = 43

    fun ensureChannels(ctx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_RUN, "准点待命", NotificationManager.IMPORTANCE_LOW).apply {
                description = "倒计时与开抢进度"
                setShowBadge(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ALERT, "抢券结果", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "成功、失败与需要人工处理的通知"
                enableVibration(true)
            }
        )
    }

    private fun openAppIntent(ctx: Context): PendingIntent {
        val intent = Intent(ctx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(ctx, 0, intent, pendingFlags())
    }

    private fun pendingFlags(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }

    fun ongoing(ctx: Context, title: String, text: String): Notification {
        ensureChannels(ctx)
        return Notification.Builder(ctx, CHANNEL_RUN)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent(ctx))
            .build()
    }

    fun update(ctx: Context, title: String, text: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.notify(NOTIF_ONGOING, ongoing(ctx, title, text))
    }

    fun result(ctx: Context, title: String, text: String, urgent: Boolean) {
        ensureChannels(ctx)
        val n = Notification.Builder(ctx, if (urgent) CHANNEL_ALERT else CHANNEL_RUN)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(openAppIntent(ctx))
            .build()
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.notify(NOTIF_RESULT, n)
    }

    fun clearOngoing(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.cancel(NOTIF_ONGOING)
    }
}
