package com.otpapplication

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * Keeps the app process alive and unfrozen while it is in the background, so FCM
 * messages reach MyFirebaseMessagingService immediately.
 *
 * OEM skins such as Realme UI / ColorOS (NativeFreezeManager / Hans), MIUI and FuntouchOS
 * freeze background apps; a frozen app only gets its queued FCM messages once it is opened
 * again. Apps running a foreground service are not frozen.
 */
class GatewayService : Service() {

    override fun onCreate() {
        super.onCreate()
        createChannel(this)
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_otp)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("OTP gateway is running and ready to send SMS")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(
                PendingIntent.getActivity(
                    this,
                    0,
                    Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            .build()

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Unable to start foreground service: ${e.message}", e)
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "GatewayService"
        private const val CHANNEL_ID = "gateway_service"
        private const val NOTIFICATION_ID = 1001

        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, GatewayService::class.java))
            } catch (e: Exception) {
                // Starting from the background can be refused on Android 12+; it will be
                // started again the next time the app is opened or the device boots.
                Log.w(TAG, "Could not start GatewayService: ${e.message}")
            }
        }

        private fun createChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val manager = context.getSystemService(NotificationManager::class.java)
                if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                    manager.createNotificationChannel(
                        NotificationChannel(CHANNEL_ID, "Gateway service", NotificationManager.IMPORTANCE_LOW).apply {
                            description = "Keeps the OTP gateway running in the background"
                            setShowBadge(false)
                        }
                    )
                }
            }
        }
    }
}
