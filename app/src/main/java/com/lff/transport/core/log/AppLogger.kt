package com.lff.transport.core.log

import android.content.Context
import android.os.Environment
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicLong

/**
 * 日志级别
 */
enum class LogLevel(val tag: String) {
    INFO("INFO"),
    WARN("WARN"),
    ERROR("ERROR")
}

/**
 * 单条结构化运行日志
 */
data class LogEntry(
    val id: Long,
    val timestamp: String,
    val level: LogLevel,
    val tag: String,
    val message: String
) {
    fun formatLine(): String = "[$timestamp] [${level.tag}] [$tag] $message"
}

/**
 * 全局应用运行日志收集与导出器
 */
object AppLogger {
    private const val MAX_ENTRIES = 1000
    private val idGenerator = AtomicLong(0L)
    private val formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    private val fileTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
    private val cstZone = ZoneId.of("Asia/Shanghai")

    private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
    val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

    fun info(tag: String, message: String) = append(LogLevel.INFO, tag, message)

    fun warn(tag: String, message: String) = append(LogLevel.WARN, tag, message)

    fun error(tag: String, message: String) = append(LogLevel.ERROR, tag, message)

    fun clear() {
        _logs.value = emptyList()
    }

    private fun append(level: LogLevel, tag: String, message: String) {
        val entry = LogEntry(
            id = idGenerator.incrementAndGet(),
            timestamp = ZonedDateTime.now(cstZone).format(formatter),
            level = level,
            tag = tag,
            message = message
        )
        _logs.update { current ->
            val next = current + entry
            if (next.size > MAX_ENTRIES) next.takeLast(MAX_ENTRIES) else next
        }
    }

    /**
     * 将当前内存日志保存到指定 SAF 目录；未指定时默认保存到应用外部文档目录
     */
    suspend fun saveLogsToLocation(
        context: Context,
        saveTreeUri: String
    ): Result<String> = withContext(Dispatchers.IO) {
        val snapshot = _logs.value
        val content = if (snapshot.isEmpty()) {
            "暂无运行日志\n"
        } else {
            snapshot.joinToString(separator = "\n") { it.formatLine() } + "\n"
        }
        val fileName = "transport-log-${ZonedDateTime.now(cstZone).format(fileTimeFormatter)}.txt"

        if (saveTreeUri.isNotBlank()) {
            val saved = runCatching {
                val uri = saveTreeUri.toUri()
                val dir = DocumentFile.fromTreeUri(context, uri)
                    ?: error("无法访问已配置的日志保存目录")
                val file = dir.createFile("text/plain", fileName)
                    ?: error("无法在目标目录创建日志文件")
                context.contentResolver.openOutputStream(file.uri)?.use { out ->
                    out.write(content.toByteArray(Charsets.UTF_8))
                    out.flush()
                } ?: error("无法打开日志文件输出流")
                fileName
            }
            if (saved.isSuccess) return@withContext saved
        }

        // 兜底保存到应用外部文档目录
        runCatching {
            val baseDir = context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: context.filesDir
            val logDir = File(baseDir, "logs").apply { mkdirs() }
            val outFile = File(logDir, fileName)
            outFile.writeText(content, Charsets.UTF_8)
            outFile.absolutePath
        }
    }
}

/**
 * 端口可用性检测工具
 */
object PortChecker {
    /**
     * 检测端口是否合法且当前可绑定
     * @param activeSelfPort 若当前服务正在使用该端口，直接视为可用
     */
    suspend fun checkPortAvailable(port: Int, activeSelfPort: Int = -1): Result<Unit> = withContext(Dispatchers.IO) {
        if (port !in 1024..65535) {
            return@withContext Result.failure(IllegalArgumentException("端口号需在 1024 到 65535 之间"))
        }
        if (port == activeSelfPort) {
            return@withContext Result.success(Unit)
        }
        runCatching {
            ServerSocket().use { socket ->
                socket.reuseAddress = true
                socket.bind(InetSocketAddress("0.0.0.0", port))
            }
        }.fold(
            onSuccess = { Result.success(Unit) },
            onFailure = {
                Result.failure(IllegalStateException("端口 $port 已被其他程序占用或无法绑定"))
            }
        )
    }
}
