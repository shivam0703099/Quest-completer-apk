package com.questbot.app

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.questbot.app.core.BotStatus
import com.questbot.app.core.LogBus
import com.questbot.app.core.LogEntry
import com.questbot.app.core.LogLevel
import com.questbot.app.databinding.ActivityMainBinding
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    private val prefs by lazy {
        getSharedPreferences("quest_bot_prefs", Context.MODE_PRIVATE)
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Non-blocking: foreground service works regardless */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        requestNotificationPermissionIfNeeded()
        restoreSavedCredentials()
        setupListeners()
        observeBotState()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun restoreSavedCredentials() {
        val remember = prefs.getBoolean("remember", true)
        binding.switchRemember.isChecked = remember
        if (remember) {
            binding.etToken.setText(prefs.getString("token", ""))
            binding.etWebhook.setText(prefs.getString("webhook", ""))
        }
    }

    private fun saveCredentialsIfEnabled(token: String, webhook: String) {
        val remember = binding.switchRemember.isChecked
        prefs.edit().apply {
            putBoolean("remember", remember)
            if (remember) {
                putString("token", token)
                putString("webhook", webhook)
            } else {
                remove("token")
                remove("webhook")
            }
            apply()
        }
    }

    private fun setupListeners() {
        binding.btnStartStop.setOnClickListener {
            if (LogBus.status.value == BotStatus.RUNNING) {
                QuestForegroundService.stop(this)
            } else {
                val token = binding.etToken.text?.toString().orEmpty().trim()
                val webhook = binding.etWebhook.text?.toString().orEmpty().trim()
                if (token.isBlank()) {
                    binding.tilToken.error = "Please paste your Discord account token"
                    return@setOnClickListener
                }
                binding.tilToken.error = null
                saveCredentialsIfEnabled(token, webhook)
                QuestForegroundService.start(this, token, webhook)
            }
        }

        binding.btnCopyLogs.setOnClickListener {
            val text = LogBus.exportPlainText()
            if (text.isBlank()) {
                Toast.makeText(this, "No logs to copy yet", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Discord Quest Logs", text))
            Toast.makeText(this, "Logs copied to clipboard", Toast.LENGTH_SHORT).show()
        }

        binding.btnClearLogs.setOnClickListener {
            LogBus.clear()
        }
    }

    private fun observeBotState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    LogBus.logs.collect { entries ->
                        renderLogs(entries)
                    }
                }
                launch {
                    LogBus.status.collect { status ->
                        renderStatus(status)
                    }
                }
            }
        }
    }

    private fun renderStatus(status: BotStatus) {
        val isRunning = status == BotStatus.RUNNING
        binding.etToken.isEnabled = !isRunning
        binding.etWebhook.isEnabled = !isRunning

        when (status) {
            BotStatus.IDLE -> {
                binding.tvStatus.text = getString(R.string.status_idle)
                binding.tvStatus.backgroundTintList =
                    ColorStateList.valueOf(ContextCompat.getColor(this, R.color.status_idle))
                binding.btnStartStop.text = getString(R.string.btn_start)
                binding.btnStartStop.backgroundTintList =
                    ColorStateList.valueOf(ContextCompat.getColor(this, R.color.brand_blurple))
            }

            BotStatus.RUNNING -> {
                binding.tvStatus.text = getString(R.string.status_running)
                binding.tvStatus.backgroundTintList =
                    ColorStateList.valueOf(ContextCompat.getColor(this, R.color.brand_blurple))
                binding.btnStartStop.text = getString(R.string.btn_stop)
                binding.btnStartStop.backgroundTintList =
                    ColorStateList.valueOf(ContextCompat.getColor(this, R.color.status_danger))
            }

            BotStatus.COMPLETED -> {
                binding.tvStatus.text = getString(R.string.status_completed)
                binding.tvStatus.backgroundTintList =
                    ColorStateList.valueOf(ContextCompat.getColor(this, R.color.status_success))
                binding.btnStartStop.text = getString(R.string.btn_start)
                binding.btnStartStop.backgroundTintList =
                    ColorStateList.valueOf(ContextCompat.getColor(this, R.color.brand_blurple))
            }

            BotStatus.ERROR -> {
                binding.tvStatus.text = getString(R.string.status_error)
                binding.tvStatus.backgroundTintList =
                    ColorStateList.valueOf(ContextCompat.getColor(this, R.color.status_danger))
                binding.btnStartStop.text = getString(R.string.btn_start)
                binding.btnStartStop.backgroundTintList =
                    ColorStateList.valueOf(ContextCompat.getColor(this, R.color.brand_blurple))
            }
        }
    }

    private fun renderLogs(entries: List<LogEntry>) {
        if (entries.isEmpty()) {
            binding.tvLogs.text = getString(R.string.logs_placeholder)
            return
        }

        val ssb = SpannableStringBuilder()
        val timeColor = Color.parseColor("#80848E")
        val infoColor = Color.parseColor("#DBDEE1")
        val successColor = Color.parseColor("#23A55A")
        val warnColor = Color.parseColor("#F0B232")
        val errorColor = Color.parseColor("#F23F43")

        entries.forEachIndexed { index, entry ->
            val tsStart = ssb.length
            ssb.append("[${entry.timestamp}] ")
            ssb.setSpan(
                ForegroundColorSpan(timeColor),
                tsStart,
                ssb.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )

            val msgStart = ssb.length
            ssb.append(entry.message)
            val msgColor = when (entry.level) {
                LogLevel.INFO -> infoColor
                LogLevel.SUCCESS -> successColor
                LogLevel.WARN -> warnColor
                LogLevel.ERROR -> errorColor
            }
            ssb.setSpan(
                ForegroundColorSpan(msgColor),
                msgStart,
                ssb.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )

            if (index < entries.lastIndex) {
                ssb.append("\n")
            }
        }

        binding.tvLogs.text = ssb
        binding.scrollLogs.post {
            binding.scrollLogs.fullScroll(View.FOCUS_DOWN)
        }
    }
}
