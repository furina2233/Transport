package com.lff.transport.core.vfs

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import com.lff.transport.core.log.AppLogger
import com.lff.transport.data.repository.VirtualTreeRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * 快速访问文件夹（/storage/emulated/0/Transport）创建与系统分享接收工具
 */
object QuickAccessHelper {
    private const val TAG = "QuickAccess"
    const val QUICK_ACCESS_DIR_NAME = "Transport"
    const val QUICK_ACCESS_PATH = "/storage/emulated/0/Transport"

    /**
     * 检查并自动创建 /storage/emulated/0/Transport 文件夹
     */
    fun ensurePhysicalDirectory(): Result<File> = runCatching {
        val dir = File(Environment.getExternalStorageDirectory(), QUICK_ACCESS_DIR_NAME)
        if (!dir.exists()) {
            val ok = dir.mkdirs()
            if (!ok && !dir.exists()) {
                error("无法创建目录 ${dir.absolutePath}，请确认已授予管理所有文件权限")
            }
            AppLogger.info(TAG, "已自动创建快速访问目录: ${dir.absolutePath}")
        }
        dir
    }

    /**
     * 判断是否为系统分享文件 Intent
     */
    fun isShareIntent(intent: Intent?): Boolean {
        val action = intent?.action ?: return false
        return action == Intent.ACTION_SEND || action == Intent.ACTION_SEND_MULTIPLE
    }

    /**
     * 处理系统分享传入的单个或多个文件：
     * 1. 检查并创建 /storage/emulated/0/Transport
     * 2. 在配置页根目录确保存在快速访问文件夹
     * 3. 将分享的文件复制到该目录下
     * @return 成功复制的文件数量
     */
    suspend fun handleSharedIntent(
        context: Context,
        intent: Intent,
        treeRepository: VirtualTreeRepository
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val uris = extractSharedUris(intent)
            if (uris.isEmpty()) {
                error("未检测到可复制的分享文件")
            }

            val targetDir = ensurePhysicalDirectory().getOrThrow()
            treeRepository.ensureQuickAccessFolder(parentId = null, realPath = targetDir.absolutePath)

            var copiedCount = 0
            for (uri in uris) {
                val displayName = resolveDisplayName(context, uri)
                val destFile = resolveUniqueFile(targetDir, displayName)
                val copied = runCatching {
                    val input = context.contentResolver.openInputStream(uri)
                        ?: error("无法打开分享文件输入流: $uri")
                    input.use { src ->
                        FileOutputStream(destFile).use { output ->
                            src.copyTo(output, bufferSize = 64 * 1024)
                            output.flush()
                        }
                    }
                    true
                }.onFailure { err ->
                    runCatching { if (destFile.exists()) destFile.delete() }
                    AppLogger.error(TAG, "复制分享文件失败 ($displayName): ${err.message}")
                }.getOrDefault(false)

                if (copied) {
                    copiedCount++
                    AppLogger.info(TAG, "已复制分享文件到快速访问目录: ${destFile.name} (${destFile.length()} bytes)")
                }
            }

            if (copiedCount == 0) {
                error("分享文件复制失败，请确认应用存储权限")
            }
            copiedCount
        }
    }

    private fun extractSharedUris(intent: Intent): List<Uri> {
        val result = linkedSetOf<Uri>()
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                if (uri != null) result += uri
            }

            Intent.ACTION_SEND_MULTIPLE -> {
                val list = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                }
                if (list != null) result.addAll(list)
            }
        }
        // 兼容部分相册/应用将分享文件 URI 放在 ClipData 中的情况
        val clip = intent.clipData
        if (clip != null) {
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i)?.uri?.let { result += it }
            }
        }
        return result.toList()
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String {
        val queried = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else null
            }
        }.getOrNull()
        if (!queried.isNullOrBlank()) {
            val sanitized = queried
                .replace('/', '_')
                .replace('\\', '_')
                .replace("\u0000", "")
                .trim()
            if (sanitized.isNotEmpty() && sanitized != "." && sanitized != "..") {
                return sanitized
            }
        }
        val mime = context.contentResolver.getType(uri)
        val ext = mime?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
        val base = "shared_${System.currentTimeMillis()}"
        return if (!ext.isNullOrBlank()) "$base.$ext" else base
    }

    private fun resolveUniqueFile(dir: File, fileName: String): File {
        var candidate = File(dir, fileName)
        if (!candidate.exists()) return candidate
        val dot = fileName.lastIndexOf('.')
        val namePart = if (dot > 0) fileName.substring(0, dot) else fileName
        val extPart = if (dot > 0) fileName.substring(dot) else ""
        var index = 1
        while (candidate.exists()) {
            candidate = File(dir, "$namePart ($index)$extPart")
            index++
        }
        return candidate
    }
}
