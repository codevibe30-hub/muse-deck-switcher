package com.musedeck.app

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
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/**
 * Layanan latar pemantau pesan/approval: menjaga proses + WebView
 * akun tetap hidup saat aplikasi di belakang layar, supaya bridge
 * halaman tetap bisa melaporkan kartu approval menunggu dan agent
 * selesai menjawab. Tanpa ini Android membekukan/membunuh proses
 * dan notifikasi tidak pernah keluar.
 *
 * Hanya jalan saat aplikasi di latar (dimatikan saat aplikasi
 * dibuka lagi). Notifikasi persistennya senyap dan jujur.
 * Sistem tetap bisa membunuh proses di HP hemat baterai agresif;
 * petunjuk baterai tanpa batasan ada di dialog Notifikasi.
 */
class WatchService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?, flags: Int, startId: Int
    ): Int {
        val channel = NotificationChannel(
            CHANNEL_ID, "Pemantau latar",
            NotificationManager.IMPORTANCE_LOW
        )
        channel.setSound(null, null)
        NotificationManagerCompat.from(this)
            .createNotificationChannel(channel)
        val openIntent = Intent(this, MainActivity::class.java).apply {
            this.flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pending = PendingIntent.getActivity(
            this, ID_WATCH, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or
                PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("Muse Deck memantau di latar")
            .setContentText(
                "Menunggu pesan baru & kartu approval akunmu."
            )
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pending)
            .build()
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(
                    ID_WATCH, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(ID_WATCH, notification)
            }
        } catch (e: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Batas waktu FGS dataSync Android 15: berhenti jujur,
        // jalan lagi saat aplikasi berikutnya ke latar.
        stopSelf()
    }

    companion object {
        private const val CHANNEL_ID = "watch"
        private const val ID_WATCH = 3003

        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(
                    context, Intent(context, WatchService::class.java)
                )
            } catch (e: Exception) {
                // Latar dibatasi sistem: notif tetap dicoba dari
                // proses yang masih hidup, tanpa crash.
            }
        }

        fun stop(context: Context) {
            try {
                context.stopService(
                    Intent(context, WatchService::class.java)
                )
            } catch (e: Exception) { }
        }
    }
}
