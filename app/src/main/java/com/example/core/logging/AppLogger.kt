package com.example.core.logging

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

enum class LogLevel {
    INFO,
    OK,
    WARN,
    ERROR,
}

data class LogEntry(
    val id: Long,
    val timestamp: String,
    val level: LogLevel,
    val tag: String,
    val message: String,
)

/**
 * Thread-safe persistent logger backing the TV "Лог" screen and capturing fatal errors.
 */
object AppLogger {
    private const val MAX_ENTRIES = 300
    private const val MAX_FILE_BYTES = 256 * 1024L
    private const val FILE_NAME = "gamedock.log"
    private const val LOGCAT_TAG = "GameDock"

    private val idGenerator = AtomicLong(1L)
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val fileExecutor = Executors.newSingleThreadExecutor()

    private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())
    val entries: StateFlow<List<LogEntry>> = _entries.asStateFlow()

    @Volatile
    private var logFile: File? = null

    @Volatile
    private var crashHandlerInstalled = false

    fun init(context: Context) {
        if (logFile == null) {
            val file = File(context.applicationContext.filesDir, FILE_NAME)
            logFile = file
            fileExecutor.execute {
                runCatching {
                    if (file.exists() && file.length() > MAX_FILE_BYTES) {
                        val lines = file.readLines().takeLast(120)
                        file.writeText(lines.joinToString("\n") + "\n")
                    }
                    if (file.exists()) {
                        val restored = file.readLines()
                            .filter { it.isNotBlank() }
                            .takeLast(80)
                            .mapNotNull(::parseLine)
                        if (restored.isNotEmpty() && _entries.value.isEmpty()) {
                            _entries.value = restored
                        }
                    }
                }
            }
        }
        installCrashHandler()
    }

    private fun installCrashHandler() {
        if (crashHandlerInstalled) return
        crashHandlerInstalled = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val msg = "Неперехваченная ошибка (${thread.name}): ${throwable.javaClass.simpleName}: ${throwable.message}"
                Log.e(LOGCAT_TAG, msg, throwable)
                appendImmediate(LogLevel.ERROR, "CRASH", msg)
            } catch (_: Throwable) {
                // Never crash while handling a crash
            } finally {
                previous?.uncaughtException(thread, throwable)
            }
        }
    }

    fun info(tag: String, message: String) = log(LogLevel.INFO, tag, message)
    fun ok(tag: String, message: String) = log(LogLevel.OK, tag, message)
    fun warn(tag: String, message: String) = log(LogLevel.WARN, tag, message)

    fun error(tag: String, message: String, throwable: Throwable? = null) {
        val fullMessage = if (throwable != null) {
            val detail = throwable.message?.takeIf { it.isNotBlank() } ?: throwable.javaClass.simpleName
            "$message: $detail"
        } else {
            message
        }
        Log.w(LOGCAT_TAG, "[$tag] $fullMessage", throwable)
        log(LogLevel.ERROR, tag, fullMessage, skipLogcat = true)
    }

    private fun log(level: LogLevel, tag: String, message: String, skipLogcat: Boolean = false) {
        if (!skipLogcat) {
            when (level) {
                LogLevel.INFO, LogLevel.OK -> Log.i(LOGCAT_TAG, "[$tag] $message")
                LogLevel.WARN, LogLevel.ERROR -> Log.w(LOGCAT_TAG, "[$tag] $message")
            }
        }
        val entry = LogEntry(
            id = idGenerator.getAndIncrement(),
            timestamp = synchronized(timeFormat) { timeFormat.format(Date()) },
            level = level,
            tag = tag,
            message = message,
        )
        _entries.update { list ->
            val next = list + entry
            if (next.size > MAX_ENTRIES) next.takeLast(MAX_ENTRIES) else next
        }
        val file = logFile
        if (file != null) {
            fileExecutor.execute {
                runCatching {
                    file.appendText("${entry.timestamp}|${entry.level.name}|${entry.tag}|${entry.message.replace('\n', ' ')}\n")
                }
            }
        }
    }

    private fun appendImmediate(level: LogLevel, tag: String, message: String) {
        val ts = synchronized(timeFormat) { timeFormat.format(Date()) }
        val file = logFile ?: return
        runCatching {
            file.appendText("$ts|${level.name}|$tag|${message.replace('\n', ' ')}\n")
        }
    }

    fun clear() {
        _entries.value = emptyList()
        val file = logFile
        if (file != null) {
            fileExecutor.execute {
                runCatching { file.writeText("") }
            }
        }
        info("LOG", "Лог очищен")
    }

    fun formatForClipboard(entries: List<LogEntry> = _entries.value): String {
        if (entries.isEmpty()) return ""
        return entries.joinToString("\n") { e ->
            "[${e.timestamp}] [${e.level.name}] [${e.tag}] ${e.message}"
        }
    }

    private fun parseLine(line: String): LogEntry? {
        val parts = line.split('|', limit = 4)
        if (parts.size < 4) return null
        val level = runCatching { LogLevel.valueOf(parts[1]) }.getOrDefault(LogLevel.INFO)
        return LogEntry(
            id = idGenerator.getAndIncrement(),
            timestamp = parts[0],
            level = level,
            tag = parts[2],
            message = parts[3],
        )
    }
}
