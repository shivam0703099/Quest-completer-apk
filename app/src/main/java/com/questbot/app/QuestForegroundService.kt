package com.questbot.app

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
import com.questbot.app.core.BotStatus
import com.questbot.app.core.ClientQuest
import com.questbot.app.core.LogBus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class QuestForegroundService : Service() {

    companion object {
        const val ACTION_START = "com.questbot.app.ACTION_START"
        const val ACTION_STOP = "com.questbot.app.ACTION_STOP"
        const val EXTRA_TOKEN = "extra_token"
        const val EXTRA_WEBHOOK = "extra_webhook"

        private const val CHANNEL_ID = "quest_bot_channel"
        private const val NOTIFICATION_ID = 1001

        fun start(context: Context, token: String, webhook: String) {
            val intent = Intent(context, QuestForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_TOKEN, token)
                putExtra(EXTRA_WEBHOOK, webhook)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, QuestForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeJob: Job? = null
    private var activeClient: ClientQuest? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopBotAndService()
                return START_NOT_STICKY
            }

            ACTION_START -> {
                val token = intent.getStringExtra(EXTRA_TOKEN).orEmpty().trim()
                val webhook = intent.getStringExtra(EXTRA_WEBHOOK).orEmpty().trim()
                if (token.isBlank()) {
                    LogBus.error("Token is required to start the bot.")
                    LogBus.setStatus(BotStatus.ERROR)
                    stopSelf()
                    return START_NOT_STICKY
                }

                ensureNotificationChannel()
                val notification = buildNotification("Completing Discord quests...")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                    )
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }

                startBot(token, webhook)
            }
        }
        return START_NOT_STICKY
    }

    private fun startBot(token: String, webhook: String) {
        activeJob?.cancel()
        activeClient?.destroy()

        LogBus.setStatus(BotStatus.RUNNING)
        LogBus.info("Starting Discord Quest Bot...")

        val client = ClientQuest(token, webhook, serviceScope)
        activeClient = client

        activeJob = serviceScope.launch {
            try {
                client.runAllQuests()
                LogBus.setStatus(BotStatus.COMPLETED)
            } catch (_: CancellationException) {
                LogBus.setStatus(BotStatus.IDLE)
            } catch (_: Exception) {
                LogBus.setStatus(BotStatus.ERROR)
            } finally {
                activeClient = null
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun stopBotAndService() {
        activeJob?.cancel()
        activeJob = null
        activeClient?.destroy()
        activeClient = null
        LogBus.setStatus(BotStatus.IDLE)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        activeJob?.cancel()
        activeClient?.destroy()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Discord Quest Bot",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps the quest runner active in the background"
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(contentText: String): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingOpen = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, QuestForegroundService::class.java).apply {
            action = ACTION_STOP
        }
        val pendingStop = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(contentText)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setContentIntent(pendingOpen)
            .addAction(android.R.drawable.ic_media_pause, "Stop", pendingStop)
            .build()
    }
}
