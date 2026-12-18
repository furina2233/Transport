package com.lff.transport.core.shizuku

import android.os.ParcelFileDescriptor
import com.lff.transport.shizuku.IShizukuFileService
import java.io.File
import kotlin.system.exitProcess

/**
 * 运行在 Shizuku 特权进程（ADB uid=2000）中的文件与命令服务，
 * 用于访问 Android/data、Android/obb 等受限目录以及静默配置省电白名单
 */
class ShizukuFileService : IShizukuFileService.Stub() {

    override fun destroy() {
        exitProcess(0)
    }

    override fun execCommand(command: String): String {
        return runCatching {
            val process = ProcessBuilder("sh", "-c", command)
                .redirectErrorStream(true)
                .start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            process.waitFor()
            output.trim()
        }.getOrElse { "ERROR: ${it.message}" }
    }

    override fun listEntries(path: String): MutableList<String> {
        val dir = File(path)
        val children = dir.listFiles() ?: return mutableListOf()
        return children.map { encodeEntry(it) }.toMutableList()
    }

    override fun statEntry(path: String): String? {
        val f = File(path)
        if (!f.exists()) return null
        return encodeEntry(f)
    }

    override fun mkdirs(path: String): Boolean {
        val f = File(path)
        return f.exists() || f.mkdirs()
    }

    override fun deleteRecursively(path: String): Boolean {
        return File(path).deleteRecursively()
    }

    override fun renameTo(fromPath: String, toPath: String): Boolean {
        return File(fromPath).renameTo(File(toPath))
    }

    override fun openFileRead(path: String): ParcelFileDescriptor? {
        val f = File(path)
        if (!f.exists() || !f.isFile) return null
        return runCatching {
            ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
        }.getOrNull()
    }

    override fun openFileWrite(path: String, append: Boolean): ParcelFileDescriptor? {
        val f = File(path)
        f.parentFile?.mkdirs()
        val mode = if (append) {
            ParcelFileDescriptor.MODE_WRITE_ONLY or
                ParcelFileDescriptor.MODE_CREATE or
                ParcelFileDescriptor.MODE_APPEND
        } else {
            ParcelFileDescriptor.MODE_WRITE_ONLY or
                ParcelFileDescriptor.MODE_CREATE or
                ParcelFileDescriptor.MODE_TRUNCATE
        }
        return runCatching {
            ParcelFileDescriptor.open(f, mode)
        }.getOrNull()
    }

    private fun encodeEntry(f: File): String {
        val safeName = f.name.replace("|", "_")
        val isDir = if (f.isDirectory) "1" else "0"
        val size = if (f.isFile) f.length() else 0L
        val mtime = f.lastModified().takeIf { it > 0L } ?: System.currentTimeMillis()
        val writable = if (f.canWrite()) "1" else "0"
        return "$safeName|$isDir|$size|$mtime|$writable"
    }
}
