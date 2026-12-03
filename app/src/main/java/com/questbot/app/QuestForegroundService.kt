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
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.questbot.app.core.AccountStore
import com.questbot.app.core.BotStatus
import com.questbot.app.core.ClientQuest
import com.questbot.app.core.DiscordRestClient
import com.questbot.app.core.LogBus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class QuestForegroundService : Service() {

    companion object {
        const val ACTION_START = "com.questbot.app.ACTION_START"
        const val ACTION_STOP = "com.questbot.app.ACTION_STOP"

        private const val CHANNEL_ID = "quest_bot_channel"
        private const val NOTIFICATION_ID = 1001
        private const val WAKE_LOCK_TIMEOUT_MS = 4 * 60 * 60 * 1000L // 4 hours safety cap

        fun start(context: Context) {
            val intent = Intent(context, QuestForegroundService::class.java).apply {
                action = ACTION_START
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
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopBotAndService()
                return START_NOT_STICKY
            }

            ACTION_START -> {
                val store = AccountStore(this)
                val accounts = store.getAccounts().filter { it.enabled }
                val webhook = store.getWebhook()

                if (accounts.isEmpty()) {
                    LogBus.error("No enabled accounts saved. Add at least one account first.")
                    LogBus.setStatus(BotStatus.ERROR)
                    stopSelf()
                    return START_NOT_STICKY
                }

                ensureNotificationChannel()
                val notification = buildNotification("Starting ${accounts.size} account(s)...")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                    )
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }

                acquireWakeLock()
                startSequentialRun(accounts, webhook)
            }
        }
        return START_NOT_STICKY
    }

    private fun acquireWakeLock() {
        releaseWakeLock()
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "DiscordQuestBot::QuestRunnerWakeLock"
            ).apply {
                setReferenceCounted(false)
                acquire(WAKE_LOCK_TIMEOUT_MS)
            }
        } catch (e: Exception) {
            LogBus.warn("Could not acquire wake lock: ${e.message}")
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (_: Exception) {
        }
        wakeLock = null
    }

    private fun startSequentialRun(
        accounts: List<com.questbot.app.core.SavedAccount>,
        rawWebhookUrl: String
    ) {
        activeJob?.cancel()
        activeClient?.destroy()

        LogBus.setStatus(BotStatus.RUNNING)
        LogBus.info("Starting batch run for ${accounts.size} saved account(s)...")

        activeJob = serviceScope.launch {
            var completedAccounts = 0
            var failedAccounts = 0

            val sharedHttpClient = OkHttpClient.Builder()
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .pingInterval(25, TimeUnit.SECONDS)
                .build()

            try {
                val bootstrapClient = DiscordRestClient("", sharedHttpClient)
                val validatedWebhook = coroutineScope {
                    val buildJob = async { bootstrapClient.updateLatestBuildVersion() }
                    val webhookJob = async { bootstrapClient.validateWebhook(rawWebhookUrl) }
                    buildJob.await()
                    webhookJob.await()
                }

                accounts.forEachIndexed { index, account ->
                    val step = "${index + 1}/${accounts.size}"
                    LogBus.info("━━━ [$step] Starting account: ${account.label} ━━━")
                    updateNotification("Account $step: ${account.label}")

                    val client = ClientQuest(
                        accountLabel = account.label,
                        token = account.token,
                        validatedWebhookUrl = validatedWebhook,
                        httpClient = sharedHttpClient,
                        scope = serviceScope
                    )
                    activeClient = client

                    try {
                        client.runAllQuestsForAccount()
                        completedAccounts++
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Exception) {
                        failedAccounts++
                        LogBus.warn("[$step] Moving on to next account...")
                    } finally {
                        client.destroy()
                        activeClient = null
                    }

                    if (index < accounts.lastIndex) {
                        LogBus.info("Waiting 3s before next account...")
                        delay(3_000L)
                    }
                }

                LogBus.success(
                    "Finished all ${accounts.size} account(s) ($completedAccounts succeeded, $failedAccounts failed)."
                )
                LogBus.setStatus(if (failedAccounts == accounts.size) BotStatus.ERROR else BotStatus.COMPLETED)
            } catch (_: CancellationException) {
                LogBus.warn("Bot stopped by user.")
                LogBus.setStatus(BotStatus.IDLE)
            } catch (e: Exception) {
                LogBus.error("Fatal runner error: ${e.message}")
                LogBus.setStatus(BotStatus.ERROR)
            } finally {
                activeClient?.destroy()
                activeClient = null
                releaseWakeLock()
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
        releaseWakeLock()
        LogBus.setStatus(BotStatus.IDLE)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        activeJob?.cancel()
        activeClient?.destroy()
        releaseWakeLock()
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

    private fun updateNotification(contentText: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification(contentText))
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
