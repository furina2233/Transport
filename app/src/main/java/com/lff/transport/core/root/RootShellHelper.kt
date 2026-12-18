package com.lff.transport.core.root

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

    /**
     * 执行多条 ROOT 命令并返回输出
     */
    suspend fun exec(vararg commands: String): Shell.Result = withContext(Dispatchers.IO) {
        val result = Shell.cmd(*commands).exec()
        if (!result.isSuccess) {
            val err = result.err.joinToString("\n").ifBlank { "exitCode=${result.code}" }
            AppLogger.warn(TAG, "命令执行失败 (${commands.firstOrNull()}): $err")
        }
        result
    }

    /**
     * 通过 ROOT 权限列举指定路径下的子目录名称（用于“允许所有分区”目录选择器）
     */
    suspend fun listSubDirectories(dirPath: String, showHidden: Boolean = false): List<String> = withContext(Dispatchers.IO) {
        val escaped = escapeSingleQuotes(dirPath)
        val flags = if (showHidden) "-1Ap" else "-1p"
        val cmd = "ls $flags '$escaped' 2>/dev/null"
        val result = Shell.cmd(cmd).exec()
        if (!result.isSuccess) return@withContext emptyList()
        result.out
            .asSequence()
            .filter { it.endsWith("/") }
            .map { it.removeSuffix("/") }
            .filter { it.isNotBlank() && it != "." && it != ".." }
            .sortedBy { it.lowercase() }
            .toList()
    }

    /**
     * 转义单引号以防 shell 注入
     */
    fun escapeSingleQuotes(value: String): String = value.replace("'", "'\\''")
}
