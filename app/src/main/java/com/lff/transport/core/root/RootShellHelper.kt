package com.lff.transport.core.root

import android.content.Context
import android.system.Os
import java.io.File
import com.lff.transport.core.log.AppLogger
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Root Shell 命令执行与全分区浏览封装
 */
object RootShellHelper {
    private const val TAG = "RootShell"

    /**
     * 查询已缓存的 ROOT 会话授权状态（不主动弹出授权弹窗）
     */
    fun isRootGrantedCached(): Boolean = runCatching {
        Shell.getCachedShell()?.isRoot == true
    }.getOrDefault(false)

    /**
     * 请求并校验当前是否具备 ROOT 权限
     */
    suspend fun requestRootAccess(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val shell = Shell.getShell()
            val granted = shell.isRoot
            AppLogger.info(TAG, if (granted) "已获取 ROOT 权限" else "未能获取 ROOT 权限")
            granted
        }.onFailure {
            AppLogger.error(TAG, "检测 ROOT 权限异常: ${it.message}")
        }.getOrDefault(false)
    }

    private lateinit var app: Context
    private val installedGroups = mutableSetOf<String>()
    private val scriptName = Regex("[a-z0-9_-]+/[a-z0-9_-]+\\.sh")

    fun initialize(context: Context) {
        app = context.applicationContext
    }

    /** 按目录一次性释放 APK 内的脚本，保证看门狗可调用同目录的清理脚本。 */
    @Synchronized
    private fun scriptFile(name: String): File {
        require(scriptName.matches(name)) { "脚本路径无效" }
        val group = name.substringBefore('/')
        val directory = File(app.noBackupFilesDir, "scripts/$group")
        if (group !in installedGroups) {
            check(directory.mkdirs() || directory.isDirectory) { "无法创建脚本目录" }
            for (entry in app.assets.list(group).orEmpty().filter { it.endsWith(".sh") }) {
                val temp = File.createTempFile("script-", ".tmp", directory)
                try {
                    app.assets.open("$group/$entry").use { input ->
                        temp.outputStream().use { input.copyTo(it) }
                    }
                    Os.rename(temp.path, File(directory, entry).path)
                } finally {
                    temp.delete()
                }
            }
            installedGroups.add(group)
        }
        return File(directory, name.substringAfter('/')).also {
            check(it.isFile) { "缺少脚本 $name" }
        }
    }

    // libsu 和 su -c 接收单个命令字符串，脚本路径和各位置参数分别引用。
    private fun invocation(name: String, args: Array<out String>): String =
        listOf("/system/bin/sh", scriptFile(name).path, *args).joinToString(" ") {
            require('\u0000' !in it) { "脚本参数包含空字符" }
            "'" + it.replace("'", "'\\''") + "'"
        }

    fun startProcess(name: String, vararg args: String): Process =
        ProcessBuilder("/system/bin/sh", scriptFile(name).path, *args).start()

    fun startRootProcess(name: String, vararg args: String): Process =
        ProcessBuilder("su", "-c", invocation(name, args)).start()

    fun execBlocking(name: String, vararg args: String): Shell.Result =
        Shell.cmd(invocation(name, args)).exec()

    suspend fun exec(name: String, vararg args: String): Shell.Result = withContext(Dispatchers.IO) {
        val result = execBlocking(name, *args)
        if (!result.isSuccess) {
            val err = result.err.joinToString("\n").ifBlank { "exitCode=${result.code}" }
            AppLogger.warn(TAG, "脚本执行失败 ($name): $err")
        }
        result
    }

    /**
     * 通过 ROOT 权限列举指定路径下的子目录名称（用于“允许所有分区”目录选择器）
     */
    suspend fun listSubDirectories(dirPath: String, showHidden: Boolean = false): List<String> = withContext(Dispatchers.IO) {
        val result = execBlocking("root/list-directories.sh", dirPath, showHidden.toString())
        if (!result.isSuccess) return@withContext emptyList()
        result.out
            .asSequence()
            .filter { it.endsWith("/") }
            .map { it.removeSuffix("/") }
            .filter { it.isNotBlank() && it != "." && it != ".." }
            .sortedBy { it.lowercase() }
            .toList()
    }
}
