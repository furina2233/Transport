package com.lff.transport.core.vfs

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile

/**
 * SAF Tree URI 到完整手机物理路径的解析工具
 */
object PathResolver {

    /**
     * 将 SAF 树 URI 解析为人类可读的完整手机路径（例如 /storage/emulated/0/Download）
     */
    fun resolveFullPathFromTreeUri(context: Context, treeUri: Uri): String {
        val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
        if (!docId.isNullOrBlank()) {
            val parts = docId.split(":", limit = 2)
            val volume = parts.getOrNull(0).orEmpty()
            val relative = parts.getOrNull(1).orEmpty().trimStart('/')
            val rootPath = when {
                volume.equals("primary", ignoreCase = true) -> Environment.getExternalStorageDirectory().absolutePath
                volume.equals("home", ignoreCase = true) -> "${Environment.getExternalStorageDirectory().absolutePath}/Documents"
                volume.isNotBlank() -> "/storage/$volume"
                else -> ""
            }
            if (rootPath.isNotEmpty()) {
                return if (relative.isEmpty()) rootPath else "$rootPath/$relative"
            }
        }
        val name = DocumentFile.fromTreeUri(context, treeUri)?.name
        return name?.let { "/storage/emulated/0/$it" } ?: treeUri.toString()
    }

    /**
     * 从树 URI 中提取默认显示目录名
     */
    fun resolveFolderDisplayName(context: Context, treeUri: Uri, resolvedPath: String): String {
        val docName = runCatching { DocumentFile.fromTreeUri(context, treeUri)?.name }.getOrNull()
        if (!docName.isNullOrBlank()) return docName
        val tail = resolvedPath.trimEnd('/').substringAfterLast('/')
        return tail.ifBlank { "共享目录" }
    }
}
