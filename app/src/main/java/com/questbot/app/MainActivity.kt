package com.questbot.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.LayoutInflater
import android.view.View
import android.widget.CheckBox
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.questbot.app.core.AccountStore
import com.questbot.app.core.BotStatus
import com.questbot.app.core.LogBus
import com.questbot.app.core.LogEntry
import com.questbot.app.core.LogLevel
import com.questbot.app.databinding.ActivityMainBinding
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var accountStore: AccountStore
    private var promptedBatteryThisSession = false

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Foreground service continues either way */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        accountStore = AccountStore(this)
        binding.etWebhook.setText(accountStore.getWebhook())

        requestNotificationPermissionIfNeeded()
        setupListeners()
        refreshAccountsList()
        observeBotState()

        if (!isIgnoringBatteryOptimizations() && !promptedBatteryThisSession) {
            promptedBatteryThisSession = true
            promptIgnoreBatteryOptimizations()
        }
    }

    override fun onResume() {
        super.onResume()
        updateBatteryBannerVisibility()
    }

    private fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun updateBatteryBannerVisibility() {
        binding.cardBgPermission.visibility =
            if (isIgnoringBatteryOptimizations()) View.GONE else View.VISIBLE
    }

    @SuppressLint("BatteryLife")
    private fun promptIgnoreBatteryOptimizations() {
        if (isIgnoringBatteryOptimizations()) {
            updateBatteryBannerVisibility()
            return
        }
        try {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (_: Exception) {
                Toast.makeText(
                    this,
                    "Please disable battery optimization for this app in Settings.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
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

    private fun setupListeners() {
        binding.btnAllowBackground.setOnClickListener {
            promptIgnoreBatteryOptimizations()
        }

        binding.btnAddAccount.setOnClickListener {
            showAddAccountDialog()
        }

        binding.btnStartStop.setOnClickListener {
            if (LogBus.status.value == BotStatus.RUNNING) {
                QuestForegroundService.stop(this)
            } else {
                val webhook = binding.etWebhook.text?.toString().orEmpty().trim()
                accountStore.saveWebhook(webhook)

                val enabledAccounts = accountStore.getAccounts().filter { it.enabled }
                if (enabledAccounts.isEmpty()) {
                    Toast.makeText(
                        this,
                        "Please save and enable at least one Discord account first.",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@setOnClickListener
                }

                if (!isIgnoringBatteryOptimizations()) {
                    promptIgnoreBatteryOptimizations()
                }
                QuestForegroundService.start(this)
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

    private fun showAddAccountDialog() {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_add_account, null)
        val etLabel = dialogView.findViewById<TextInputEditText>(R.id.etAccountLabel)
        val etToken = dialogView.findViewById<TextInputEditText>(R.id.etAccountToken)

        MaterialAlertDialogBuilder(this)
            .setTitle("Add Discord Account(s)")
            .setView(dialogView)
            .setPositiveButton("Save") { _, _ ->
                val label = etLabel.text?.toString().orEmpty()
                val rawTokens = etToken.text?.toString().orEmpty()
                if (rawTokens.isBlank()) {
                    Toast.makeText(this, "Token cannot be empty", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val added = accountStore.addAccounts(label, rawTokens)
                if (added > 0) {
                    Toast.makeText(this, "Saved $added account(s)", Toast.LENGTH_SHORT).show()
                    refreshAccountsList()
                } else {
                    Toast.makeText(this, "Token already saved", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun refreshAccountsList() {
        val accounts = accountStore.getAccounts()
        val isRunning = LogBus.status.value == BotStatus.RUNNING
        val enabledCount = accounts.count { it.enabled }

        binding.tvAccountsHeader.text =
            "${getString(R.string.saved_accounts_title)} ($enabledCount/${accounts.size})"

        binding.containerAccounts.removeAllViews()
        if (accounts.isEmpty()) {
            binding.tvNoAccounts.visibility = View.VISIBLE
            binding.scrollAccounts.visibility = View.GONE
            return
        }

        binding.tvNoAccounts.visibility = View.GONE
        binding.scrollAccounts.visibility = View.VISIBLE

        val inflater = LayoutInflater.from(this)
        for (account in accounts) {
            val row = inflater.inflate(R.layout.item_account, binding.containerAccounts, false)
            val cbEnabled = row.findViewById<CheckBox>(R.id.cbEnabled)
            val tvLabel = row.findViewById<TextView>(R.id.tvAccountLabel)
            val tvPreview = row.findViewById<TextView>(R.id.tvTokenPreview)
            val btnRemove = row.findViewById<MaterialButton>(R.id.btnRemoveAccount)

            cbEnabled.isChecked = account.enabled
            cbEnabled.isEnabled = !isRunning
            tvLabel.text = account.label
            tvPreview.text = account.maskedToken()
            btnRemove.isEnabled = !isRunning

            cbEnabled.setOnCheckedChangeListener { _, isChecked ->
                accountStore.setAccountEnabled(account.id, isChecked)
                val updated = accountStore.getAccounts()
                binding.tvAccountsHeader.text =
                    "${getString(R.string.saved_accounts_title)} (${updated.count { it.enabled }}/${updated.size})"
            }

            btnRemove.setOnClickListener {
                accountStore.removeAccount(account.id)
                refreshAccountsList()
            }

            binding.containerAccounts.addView(row)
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
        binding.etWebhook.isEnabled = !isRunning
        binding.btnAddAccount.isEnabled = !isRunning
        refreshAccountsList()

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
