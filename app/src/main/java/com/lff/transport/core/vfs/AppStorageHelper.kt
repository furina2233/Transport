package com.lff.transport.core.vfs

import android.content.Context
import java.io.File
import java.nio.file.Files

/**
 * 应用私有持久化存储根目录工具（用于保存电脑在共享目录树中新增的文件与空文件夹）
 */
object AppStorageHelper {
    private const val STORAGE_ROOT_NAME = "storage_root"

    fun getStorageRootDir(context: Context): File {
        return File(context.filesDir, STORAGE_ROOT_NAME).apply {
            if (!exists()) mkdirs()
        }
    }

    /**
     * 将规范化后的虚拟路径（如 "/" 或 "/Work/Sub"）映射为应用私有数据目录下的物理目录/文件
     */
    fun resolveStorageFile(context: Context, normalizedVirtualPath: String): File {
        val root = getStorageRootDir(context)
        val rel = normalizedVirtualPath.trim('/')
        return if (rel.isEmpty()) root else File(root, rel)
    }

    /**
     * 判断是否为符号链接（基于 lstat，避免遍历 /data/media/0 时受权限影响）
     */
    fun isSymlink(file: File): Boolean = runCatching {
        Files.isSymbolicLink(file.toPath())
    }.getOrDefault(false)
}
