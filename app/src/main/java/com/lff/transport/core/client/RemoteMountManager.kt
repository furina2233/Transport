package com.lff.transport.core.client

import android.content.Context
import android.provider.DocumentsContract
import com.lff.transport.core.log.AppLogger
import com.lff.transport.core.root.RootShellHelper
import com.lff.transport.data.model.RemoteConnection
import com.lff.transport.data.model.RemoteEntry
import com.lff.transport.data.model.RemoteMountMode
import com.lff.transport.data.model.RemoteMountRecord
import com.lff.transport.data.model.RemoteProtocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/**
 * 远端文件夹挂载管理器：支持 SAF（DocumentsProvider 注册）与 FUSE（ROOT 挂载）两种方式
 */
object RemoteMountManager {
    private const val TAG = "RemoteMount"
    private const val MOUNTS_FILE_NAME = "remote_mounts.json"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun getDocumentsAuthority(context: Context): String = "${context.packageName}.remote.documents"

    fun loadMountsSync(context: Context): List<RemoteMountRecord> {
        val file = File(context.filesDir, MOUNTS_FILE_NAME)
        if (!file.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<List<RemoteMountRecord>>(file.readText())
        }.getOrDefault(emptyList())
    }

    private fun saveMountsSync(context: Context, list: List<RemoteMountRecord>) {
        val file = File(context.filesDir, MOUNTS_FILE_NAME)
        file.writeText(json.encodeToString(list))
        runCatching {
            val rootsUri = DocumentsContract.buildRootsUri(getDocumentsAuthority(context))
            context.contentResolver.notifyChange(rootsUri, null)
        }
    }

    /**
     * 将远端文件夹按所选方式（SAF / FUSE）挂载到指定本地目录
     */
    suspend fun mountRemoteFolder(
        context: Context,
        mode: RemoteMountMode,
        connection: RemoteConnection,
        entry: RemoteEntry,
        localTargetParentDir: String
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            if (!entry.isDirectory) error("仅支持挂载远端文件夹")
            val normConn = connection.normalized()
            val parentDir = File(localTargetParentDir).apply { if (!exists()) mkdirs() }
            val mountDir = File(parentDir, entry.name).apply { if (!exists()) mkdirs() }

            when (mode) {
                RemoteMountMode.SAF -> {
                    val record = RemoteMountRecord(
                        id = UUID.randomUUID().toString(),
                        connectionId = normConn.id,
                        remotePath = entry.fullPath,
                        displayName = "${normConn.name} · ${entry.name}",
                        localTargetDir = mountDir.absolutePath,
                        mode = RemoteMountMode.SAF
                    )
                    val current = loadMountsSync(context).filterNot {
                        it.connectionId == record.connectionId && it.remotePath == record.remotePath
                    }
                    saveMountsSync(context, current + record)
                    AppLogger.info(TAG, "已通过 SAF 注册远端挂载: ${record.displayName} -> ${mountDir.absolutePath}")
                    "已通过 SAF 挂载“${entry.name}”，可在系统文件选择器中直接访问（本地目录：${mountDir.absolutePath}）"
                }

                RemoteMountMode.FUSE -> {
                    if (!RootShellHelper.requestRootAccess()) {
                        error("FUSE 挂载需要 ROOT 权限，请在设置页切换至 ROOT 模式或改用 SAF 方式")
                    }
                    val rcloneCheck = RootShellHelper.exec(
                        "command -v rclone 2>/dev/null || ls /data/local/tmp/rclone /data/data/com.termux/files/usr/bin/rclone 2>/dev/null | head -n 1"
                    )
                    val rcloneBin = rcloneCheck.out.firstOrNull { it.isNotBlank() }?.trim()
                    if (rcloneBin.isNullOrBlank()) {
                        error("当前设备未检测到 rclone/fusermount 环境，无法执行 FUSE 挂载，建议在设置页将远程连接切换为 SAF 方式")
                    }

                    val escBin = RootShellHelper.escapeSingleQuotes(rcloneBin)
                    val escMount = RootShellHelper.escapeSingleQuotes(mountDir.absolutePath)
                    val remoteSpec = when (normConn.protocol) {
                        RemoteProtocol.SMB -> {
                            val share = normConn.shareName.trim('/')
                            val sub = entry.fullPath.trim('/')
                            val pathPart = if (sub.isEmpty()) share else "$share/$sub"
                            val userFlag = if (normConn.anonymous) "" else "--smb-user '${RootShellHelper.escapeSingleQuotes(normConn.username)}'"
                            ":smb,host='${RootShellHelper.escapeSingleQuotes(normConn.host)}',port=${normConn.port}:$pathPart $userFlag"
                        }

                        RemoteProtocol.FTP -> {
                            val sub = entry.fullPath.trim('/')
                            val userFlag = if (normConn.anonymous) "--ftp-user anonymous" else "--ftp-user '${RootShellHelper.escapeSingleQuotes(normConn.username)}'"
                            ":ftp,host='${RootShellHelper.escapeSingleQuotes(normConn.host)}',port=${normConn.port}:$sub $userFlag"
                        }
                    }

                    val res = RootShellHelper.exec(
                        "mkdir -p '$escMount'",
                        "nohup '$escBin' mount $remoteSpec '$escMount' --vfs-cache-mode writes --allow-other </dev/null >/dev/null 2>&1 &"
                    )
                    if (!res.isSuccess) {
                        error("FUSE 挂载执行失败，设备可能受 SELinux 或命名空间限制，建议改用 SAF 方式")
                    }
                    val record = RemoteMountRecord(
                        id = UUID.randomUUID().toString(),
                        connectionId = normConn.id,
                        remotePath = entry.fullPath,
                        displayName = "${normConn.name} · ${entry.name}",
                        localTargetDir = mountDir.absolutePath,
                        mode = RemoteMountMode.FUSE
                    )
                    val current = loadMountsSync(context).filterNot {
                        it.connectionId == record.connectionId && it.remotePath == record.remotePath
                    }
                    saveMountsSync(context, current + record)
                    AppLogger.info(TAG, "已通过 FUSE 挂载远端目录: ${record.displayName} -> ${mountDir.absolutePath}")
                    "已通过 FUSE 挂载到 ${mountDir.absolutePath}"
                }
            }
        }
    }
}
