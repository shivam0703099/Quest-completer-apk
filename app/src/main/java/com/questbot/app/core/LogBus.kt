package com.questbot.app.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class LogLevel {
    INFO,
    SUCCESS,
    WARN,
    ERROR
}

enum class BotStatus {
    IDLE,
    RUNNING,
    COMPLETED,
    ERROR
}

data class LogEntry(
    val timestamp: String,
    val level: LogLevel,
    val message: String
) {
    fun formatPlain(): String = "[$timestamp] [${level.name}] $message"
}

object LogBus {
    private const val MAX_ENTRIES = 1500
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
    val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

    private val _status = MutableStateFlow(BotStatus.IDLE)
    val status: StateFlow<BotStatus> = _status.asStateFlow()

    private val lock = Any()

    fun setStatus(newStatus: BotStatus) {
        _status.value = newStatus
    }

    fun info(message: String) = append(LogLevel.INFO, message)
    fun success(message: String) = append(LogLevel.SUCCESS, message)
    fun warn(message: String) = append(LogLevel.WARN, message)
    fun error(message: String) = append(LogLevel.ERROR, message)

    private fun append(level: LogLevel, message: String) {
        synchronized(lock) {
            val ts = timeFormat.format(Date())
            val current = _logs.value
            val updated = if (current.size >= MAX_ENTRIES) {
                current.drop(current.size - MAX_ENTRIES + 1) + LogEntry(ts, level, message)
            } else {
                current + LogEntry(ts, level, message)
            }
            _logs.value = updated
        }
    }

    fun clear() {
        synchronized(lock) {
            _logs.value = emptyList()
        }
    }

    fun exportPlainText(): String {
        return _logs.value.joinToString("\n") { it.formatPlain() }
    }
}
