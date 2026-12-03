package com.kimicode.pocket

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

class TaskNotifier(context: Context) {
    private val appContext = context.applicationContext

    fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Kimi Code 任务通知",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "任务完成和等待处理提醒"
        }
        appContext.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    fun show(title: String, body: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        if (!NotificationManagerCompat.from(appContext).areNotificationsEnabled()) return

        val contentTitle = title.trim().take(MAX_TEXT_LENGTH).ifBlank { "Kimi Code 任务完成" }
        val contentBody = body.trim().take(MAX_TEXT_LENGTH).ifBlank { "点击返回 KimiCode 查看结果" }
        val openApp = PendingIntent.getActivity(
            appContext,
            0,
            Intent(appContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(contentTitle)
            .setContentText(contentBody)
            .setStyle(NotificationCompat.BigTextStyle().bigText(contentBody))
            .setContentIntent(openApp)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(appContext).notify(NOTIFICATION_ID, notification)
    }

    private companion object {
        const val CHANNEL_ID = "kimi_task_updates"
        const val NOTIFICATION_ID = 1001
        const val MAX_TEXT_LENGTH = 2000
    }
}
