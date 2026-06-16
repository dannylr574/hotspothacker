package com.hotspothacker.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.hotspothacker.MainActivity
import com.hotspothacker.R

class NotificationHelper(private val context: Context) {
    
    companion object {
        private const val CHANNEL_ID = "proxy_service_channel"
        private const val CHANNEL_NAME = "Proxy Service"
        private const val CHANNEL_DESCRIPTION = "Notification for proxy service"
        private const val NOTIFICATION_ID = 1001
    }
    
    private val notificationManager: NotificationManager by lazy {
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    }
    
    /**
     * Create notification channel (required for Android 8.0+)
     */
    fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = CHANNEL_DESCRIPTION
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
            
            notificationManager.createNotificationChannel(channel)
        }
    }
    
    /**
     * Create foreground service notification
     */
    fun createServiceNotification(
        isRunning: Boolean,
        hotspotIp: String,
        port: Int,
        activeConnections: Int
    ): Notification {
        // Create intent to open app when notification is tapped
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        
        val statusText = if (isRunning) {
            "Running on $hotspotIp:$port"
        } else {
            "Stopped"
        }
        
        val connectionText = "Active connections: $activeConnections"
        
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle("HotspotHacker Proxy")
            .setContentText(statusText)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setStyle(NotificationCompat.BigTextStyle()
                .bigText("$statusText\n$connectionText")
                .setBigContentTitle("HotspotHacker Proxy"))
            .build()
    }
    
    /**
     * Update the service notification
     */
    fun updateNotification(
        isRunning: Boolean,
        hotspotIp: String,
        port: Int,
        activeConnections: Int
    ) {
        val notification = createServiceNotification(isRunning, hotspotIp, port, activeConnections)
        notificationManager.notify(NOTIFICATION_ID, notification)
    }
    
    /**
     * Cancel the service notification
     */
    fun cancelNotification() {
        notificationManager.cancel(NOTIFICATION_ID)
    }
    
    /**
     * Get notification ID
     */
    fun getNotificationId(): Int {
        return NOTIFICATION_ID
    }
    
    /**
     * Get channel ID
     */
    fun getChannelId(): String {
        return CHANNEL_ID
    }
}
