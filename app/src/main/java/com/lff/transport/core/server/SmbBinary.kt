package com.lff.transport.core.server

import android.content.Context
import android.net.Uri
import android.os.Build
import android.system.Os
import com.lff.transport.data.model.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.DigestInputStream
import java.security.MessageDigest

/** 内嵌程序由系统安装，自定义程序只使用用户确认后导入的私有副本。 */
object SmbBinary {
    private const val NAME = "smbd"
    private const val LEGACY_NAME = "libtransport_smb.so"
    private val hashPattern = Regex("[a-f0-9]{64}")
    private val deviceAbi get() = Build.SUPPORTED_ABIS.firstOrNull() ?: "未知架构"

    private fun customFile(context: Context, hash: String): File {
        require(hashPattern.matches(hash)) { "请重新选择自定义 $NAME" }
        val directory = File(context.noBackupFilesDir, "smb/$hash")
        val file = File(directory, NAME)
        // 兼容已导入的私有副本，重命名失败时仍可读取原文件。
        if (!file.exists()) {
            val legacy = File(directory, LEGACY_NAME)
            if (legacy.isFile && !legacy.renameTo(file) && !file.exists()) return legacy
        }
        return file
    }

    fun startupIssue(context: Context, settings: AppSettings): String? {
        if (settings.useCustomSmb) {
            if (!hashPattern.matches(settings.customSmbHash) ||
                !customFile(context, settings.customSmbHash).isFile) {
                return "找不到自定义 $NAME，请在设置中重新选择文件。"
            }
        } else if (deviceAbi != "arm64-v8a") {
            return "当前设备的首选架构为 $deviceAbi，内嵌 SMB 服务仅支持 arm64-v8a。请在设置中选择适用于 $deviceAbi 的自定义 $NAME，或使用 FTP。"
        }
        return null
    }

    suspend fun importFile(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
        val temp = File.createTempFile("smb-import-", ".tmp", context.noBackupFilesDir)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val stream = context.contentResolver.openInputStream(uri) ?: error("无法读取所选文件")
            DigestInputStream(stream, digest).use { input ->
                temp.outputStream().use { output -> input.copyTo(output) }
            }
            validateElf(temp)
            val hash = digest.digest().toHexString()
            val target = customFile(context, hash)
            check(target.parentFile!!.let { it.mkdirs() || it.isDirectory }) { "无法创建 SMB 程序目录" }
            // 原子替换同一内容的副本，避免服务读取尚未写完的程序。
            Os.chmod(temp.path, 320) // 0500，仅文件所有者可读、可执行
            Os.rename(temp.path, target.path)
            hash
        } finally {
            temp.delete()
        }
    }

    /** 仅清理指定指纹下的应用私有副本，不访问导入来源。 */
    suspend fun removeFile(context: Context, hash: String) = withContext(Dispatchers.IO) {
        require(hashPattern.matches(hash)) { "自定义 smbd 文件指纹无效" }
        val directory = File(context.noBackupFilesDir, "smb/$hash")
        for (name in listOf(NAME, LEGACY_NAME)) {
            val file = File(directory, name)
            check(!file.exists() || file.delete()) { "无法删除自定义 smbd 文件，请重试。" }
        }
        directory.delete()
        Unit
    }

    /** SMB 通过独立进程运行，普通无入口的共享库不能作为服务端程序。 */
    private fun validateElf(file: File) {
        val header = ByteArray(64)
        require(file.length() >= header.size) { "所选文件不是有效的 ELF 可执行程序" }
        DataInputStream(file.inputStream()).use { it.readFully(header) }
        val elf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val bits = header[4].toInt()
        require(elf.getInt(0) == 0x464c457f && bits in 1..2 && header[5].toInt() == 1 &&
            elf.getShort(16).toInt() in 2..3 &&
            (if (bits == 2) elf.getLong(24) != 0L else elf.getInt(24) != 0)) {
            "请选择可独立运行的 SMB 服务端 ELF 文件"
        }
        val abi = when (elf.getShort(18).toInt()) {
            183 -> "arm64-v8a"
            40 -> "armeabi-v7a"
            62 -> "x86_64"
            3 -> "x86"
            243 -> "riscv64"
            else -> error("无法识别所选文件的处理器架构")
        }
        // 独立进程不能依赖应用加载原生库时的跨架构转译。
        val native = abi == deviceAbi || (deviceAbi == "arm64-v8a" && abi == "armeabi-v7a") ||
            (deviceAbi == "x86_64" && abi == "x86")
        val supported = if (bits == 2) Build.SUPPORTED_64_BIT_ABIS else Build.SUPPORTED_32_BIT_ABIS
        require(native && abi in supported) {
            "所选文件为 $abi，请选择适用于 $deviceAbi 的版本"
        }
    }

    /** 启动前重新校验副本，文件损坏时中止启动。 */
    fun resolve(context: Context, settings: AppSettings): String {
        startupIssue(context, settings)?.let { error(it) }
        if (!settings.useCustomSmb) {
            val file = File(context.applicationInfo.nativeLibraryDir, "libsmbd.so")
            check(file.isFile) { "找不到内嵌 $NAME" }
            return file.absolutePath
        }
        val file = customFile(context, settings.customSmbHash)
        val digest = MessageDigest.getInstance("SHA-256")
        DigestInputStream(file.inputStream(), digest).use { stream ->
            val buffer = ByteArray(65536)
            while (stream.read(buffer) != -1) Unit
        }
        check(digest.digest().toHexString() == settings.customSmbHash) { "自定义 smbd 文件已变化，请重新选择" }
        validateElf(file)
        return file.absolutePath
    }
}
