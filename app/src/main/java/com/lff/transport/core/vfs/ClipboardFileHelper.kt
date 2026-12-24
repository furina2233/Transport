package com.lff.transport.core.vfs

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import com.lff.transport.core.log.AppLogger
import com.lff.transport.data.repository.VirtualTreeRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/**
 * 写入系统剪贴板的条目描述符
 */
sealed class ClipboardCopyItem {
    data class VirtualDirItem(val nodeId: String, val name: String) : ClipboardCopyItem()
    data class RealFileOrDirItem(val file: File) : ClipboardCopyItem()
}

/**
 * 系统剪贴板文件/文件夹复制与粘贴工具
 */
object ClipboardFileHelper {
    private const val TAG = "ClipboardFile"
    private const val INTERNAL_AUTHORITY = "com.lff.transport.clipboard"
    private const val PATH_VIRTUAL_DIR = "virtual_dir"
    private const val PATH_REAL_DIR = "real_dir"
    // 进程级随机令牌，防止外部应用伪造内部剪贴板 URI 读取私有路径
    private val sessionNonce: String = UUID.randomUUID().toString()

    /**
     * 将选中的文件或文件夹写入系统剪贴板
     */
    fun copyToSystemClipboard(context: Context, items: List<ClipboardCopyItem>): Result<Int> = runCatching {
        if (items.isEmpty()) error("未选择要复制的项目")
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val uris = mutableListOf<Uri>()
        val authority = "${context.packageName}.fileprovider"

        for (item in items) {
            when (item) {
                is ClipboardCopyItem.VirtualDirItem -> {
                    uris += Uri.Builder()
                        .scheme("content")
                        .authority(INTERNAL_AUTHORITY)
                        .appendPath(PATH_VIRTUAL_DIR)
                        .appendQueryParameter("id", item.nodeId)
                        .appendQueryParameter("name", item.name)
                        .appendQueryParameter("token", sessionNonce)
                        .build()
                }

                is ClipboardCopyItem.RealFileOrDirItem -> {
                    if (item.file.isDirectory) {
                        uris += Uri.Builder()
                            .scheme("content")
                            .authority(INTERNAL_AUTHORITY)
                            .appendPath(PATH_REAL_DIR)
                            .appendQueryParameter("path", item.file.absolutePath)
                            .appendQueryParameter("token", sessionNonce)
                            .build()
                    } else if (item.file.exists()) {
                        val contentUri = runCatching {
                            FileProvider.getUriForFile(context, authority, item.file)
                        }.getOrElse {
                            Uri.Builder()
                                .scheme("content")
                                .authority(INTERNAL_AUTHORITY)
                                .appendPath(PATH_REAL_DIR)
                                .appendQueryParameter("path", item.file.absolutePath)
                                .appendQueryParameter("token", sessionNonce)
                                .build()
                        }
                        uris += contentUri
                    }
                }
            }
        }

        if (uris.isEmpty()) error("没有可复制的有效文件或文件夹")
        val clip = ClipData.newUri(context.contentResolver, "Transport", uris.first())
        for (i in 1 until uris.size) {
            clip.addItem(ClipData.Item(uris[i]))
        }
        cm.setPrimaryClip(clip)
        AppLogger.info(TAG, "已复制 ${uris.size} 项到系统剪贴板")
        uris.size
    }

    /**
     * 判断系统剪贴板最新一条内容是否为文件或文件夹
     */
    fun hasPasteableFileOrFolder(context: Context): Boolean {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        val clip = runCatching { cm.primaryClip }.getOrNull() ?: return false
        if (clip.itemCount <= 0) return false
        for (i in 0 until clip.itemCount) {
            val uri = clip.getItemAt(i)?.uri ?: continue
            if (isSupportedFileOrFolderUri(context, uri)) return true
        }
        return false
    }

    /**
     * 从系统剪贴板提取可上传到远端的本地文件列表（外部 content:// URI 会先缓存到临时目录）
     */
    suspend fun extractLocalFilesFromClipboard(context: Context): List<File> = withContext(Dispatchers.IO) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return@withContext emptyList()
        val clip = runCatching { cm.primaryClip }.getOrNull() ?: return@withContext emptyList()
        val cacheDir = File(context.cacheDir, "remote_upload_tmp").apply { mkdirs() }
        val result = mutableListOf<File>()
        for (i in 0 until clip.itemCount) {
            val uri = clip.getItemAt(i)?.uri ?: continue
            if (!isSupportedFileOrFolderUri(context, uri)) continue
            if (uri.authority == INTERNAL_AUTHORITY && uri.pathSegments.firstOrNull() == PATH_REAL_DIR) {
                val rawPath = uri.getQueryParameter("path") ?: continue
                val f = File(rawPath)
                if (f.exists() && f.isFile) result += f
            } else if (uri.authority != INTERNAL_AUTHORITY) {
                val local = resolveLocalFileFromUri(context, uri)
                if (local != null && local.exists() && local.isFile) {
                    result += local
                } else {
                    val name = resolveDisplayName(context, uri)
                    val tmp = resolveUniqueFile(cacheDir, name)
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            FileOutputStream(tmp).use { out ->
                                input.copyTo(out, bufferSize = 64 * 1024)
                                out.flush()
                            }
                        }
                        if (tmp.exists() && tmp.isFile) result += tmp
                    }
                }
            }
        }
        result
    }

    /**
     * 将系统剪贴板最新内容粘贴到当前配置页位置：
     * - 若 targetRealDir != null：将文件/文件夹复制到该真实目录中
     * - 若 targetRealDir == null：在当前虚拟目录（targetVirtualDirId）中粘贴虚拟文件夹或添加映射文件夹
     */
    suspend fun pasteFromSystemClipboard(
        context: Context,
        targetVirtualDirId: String?,
        targetRealDir: File?,
        treeRepository: VirtualTreeRepository
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = cm.primaryClip ?: error("系统剪贴板为空")
            val uris = (0 until clip.itemCount).mapNotNull { clip.getItemAt(it)?.uri }
                .filter { isSupportedFileOrFolderUri(context, it) }
            if (uris.isEmpty()) {
                error("剪贴板最新内容不是文件或文件夹")
            }

            var pastedCount = 0
            val virtualIdsToCopy = mutableSetOf<String>()

            for (uri in uris) {
                when {
                    uri.authority == INTERNAL_AUTHORITY && uri.pathSegments.firstOrNull() == PATH_VIRTUAL_DIR -> {
                        val nodeId = uri.getQueryParameter("id")
                        if (!nodeId.isNullOrBlank()) {
                            if (targetRealDir == null) {
                                virtualIdsToCopy += nodeId
                            }
                        }
                    }

                    uri.authority == INTERNAL_AUTHORITY && uri.pathSegments.firstOrNull() == PATH_REAL_DIR -> {
                        val rawPath = uri.getQueryParameter("path") ?: continue
                        val src = File(rawPath)
                        if (!src.exists()) continue
                        if (targetRealDir != null) {
                            val dst = resolveUniqueFile(targetRealDir, src.name)
                            copyRecursivelySafe(src, dst)
                            pastedCount++
                        } else if (src.isDirectory) {
                            if (src.absolutePath == QuickAccessHelper.QUICK_ACCESS_PATH) {
                                treeRepository.ensureQuickAccessFolder(targetVirtualDirId, src.absolutePath)
                            } else {
                                val displayName = src.name.ifBlank { "存储根目录" }
                                treeRepository.addMappedFolder(
                                    parentId = targetVirtualDirId,
                                    name = displayName,
                                    treeUri = null,
                                    realPath = src.absolutePath
                                )
                            }
                            pastedCount++
                        }
                    }

                    else -> {
                        // 来自本应用 FileProvider 或外部应用（文件管理器/相册等）的 content:// 或 file:// 文件 URI
                        val destDir = targetRealDir ?: QuickAccessHelper.ensurePhysicalDirectory().getOrThrow().also {
                            treeRepository.ensureQuickAccessFolder(parentId = targetVirtualDirId, realPath = it.absolutePath)
                        }
                        val localFile = resolveLocalFileFromUri(context, uri)
                        if (localFile != null && localFile.exists()) {
                            val dst = resolveUniqueFile(destDir, localFile.name)
                            copyRecursivelySafe(localFile, dst)
                            pastedCount++
                        } else {
                            val displayName = resolveDisplayName(context, uri)
                            val dst = resolveUniqueFile(destDir, displayName)
                            context.contentResolver.openInputStream(uri)?.use { input ->
                                FileOutputStream(dst).use { out ->
                                    input.copyTo(out, bufferSize = 64 * 1024)
                                    out.flush()
                                }
                                pastedCount++
                            }
                        }
                    }
                }
            }

            if (virtualIdsToCopy.isNotEmpty() && targetRealDir == null) {
                val copied = treeRepository.copyNodes(virtualIdsToCopy, targetVirtualDirId).getOrDefault(0)
                pastedCount += copied
            }

            if (pastedCount == 0) {
                error("未能粘贴剪贴板中的项目到当前位置")
            }
            AppLogger.info(TAG, "已从系统剪贴板粘贴 $pastedCount 项")
            pastedCount
        }
    }

    private fun isSupportedFileOrFolderUri(context: Context, uri: Uri): Boolean {
        if (uri.authority == INTERNAL_AUTHORITY) {
            if (uri.getQueryParameter("token") != sessionNonce) return false
            val seg = uri.pathSegments.firstOrNull()
            return seg == PATH_VIRTUAL_DIR || seg == PATH_REAL_DIR
        }
        return when (uri.scheme?.lowercase()) {
            "file" -> uri.path?.let { File(it).exists() } == true
            "content" -> {
                val authority = uri.authority.orEmpty()
                if (authority == "${context.packageName}.fileprovider") return true
                val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
                if (!mime.isNullOrBlank()) return true
                runCatching {
                    context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
                }.getOrDefault(false)
            }

            else -> false
        }
    }

    private fun resolveLocalFileFromUri(context: Context, uri: Uri): File? {
        if (uri.scheme.equals("file", ignoreCase = true)) {
            return uri.path?.let { File(it) }
        }
        if (uri.authority == "${context.packageName}.fileprovider") {
            val segments = uri.pathSegments
            if (segments.size >= 2) {
                val root = segments[0]
                val rel = segments.drop(1).joinToString("/")
                return when (root) {
                    "external_storage" -> File(android.os.Environment.getExternalStorageDirectory(), rel)
                    "root_storage" -> File("/$rel")
                    else -> null
                }
            }
        }
        return null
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
        val base = "pasted_${System.currentTimeMillis()}"
        return if (!ext.isNullOrBlank()) "$base.$ext" else base
    }

    private fun resolveUniqueFile(dir: File, originalName: String): File {
        dir.mkdirs()
        var candidate = File(dir, originalName)
        if (!candidate.exists()) return candidate
        val dot = originalName.lastIndexOf('.')
        val base = if (dot > 0) originalName.substring(0, dot) else originalName
        val ext = if (dot > 0) originalName.substring(dot) else ""
        var i = 1
        while (candidate.exists()) {
            candidate = File(dir, "${base}_$i$ext")
            i++
        }
        return candidate
    }

    private fun copyRecursivelySafe(src: File, dst: File) {
        val srcCanon = runCatching { src.canonicalPath }.getOrDefault(src.absolutePath)
        val dstCanon = runCatching { dst.canonicalPath }.getOrDefault(dst.absolutePath)
        if (src.isDirectory) {
            // 禁止复制到自身或自身子目录，避免无限递归写满存储
            if (dstCanon == srcCanon || dstCanon.startsWith("$srcCanon${File.separator}")) {
                error("不能将文件夹复制到自身或其子目录中")
            }
            dst.mkdirs()
            src.listFiles()?.forEach { child ->
                if (!AppStorageHelper.isSymlink(child)) {
                    copyRecursivelySafe(child, File(dst, child.name))
                }
            }
        } else {
            src.inputStream().use { input ->
                dst.outputStream().use { output ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                }
            }
        }
    }
}
