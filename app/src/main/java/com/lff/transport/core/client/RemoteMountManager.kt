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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/**
 * 远端文件夹挂载管理器：支持 SAF（DocumentsProvider 注册）与 FUSE（ROOT 挂载）两种方式，
 * 提供挂载、修改挂载位置、卸载以及响应式挂载列表订阅。
 */
object RemoteMountManager {
    private const val TAG = "RemoteMount"
    private const val MOUNTS_FILE_NAME = "remote_mounts.json"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val _mountsFlow = MutableStateFlow<List<RemoteMountRecord>>(emptyList())
    val mountsFlow: StateFlow<List<RemoteMountRecord>> = _mountsFlow.asStateFlow()

    fun getDocumentsAuthority(context: Context): String = "${context.packageName}.remote.documents"

    fun refreshMounts(context: Context): List<RemoteMountRecord> {
        val list = loadMountsSync(context)
        _mountsFlow.value = list
        return list
    }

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
        _mountsFlow.value = list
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
            val targetDirPath = File(localTargetParentDir, entry.name).absolutePath

            when (mode) {
                RemoteMountMode.SAF -> {
                    val record = RemoteMountRecord(
                        id = UUID.randomUUID().toString(),
                        connectionId = normConn.id,
                        remotePath = entry.fullPath,
                        displayName = "${normConn.name} · ${entry.name}",
                        localTargetDir = targetDirPath,
                        mode = RemoteMountMode.SAF
                    )
                    val current = loadMountsSync(context).filterNot {
                        it.connectionId == record.connectionId && it.remotePath == record.remotePath
                    }
                    saveMountsSync(context, current + record)
                    AppLogger.info(TAG, "已通过 SAF 注册远端挂载: ${record.displayName}")
                    "已通过 SAF 挂载“${entry.name}”。SAF 方式通过系统文档提供者（Transport）暴露远端目录，可在连接页“已挂载”列表或系统文件选择器侧边栏中打开；本地存储路径本身不会被直接写入真实文件。"
                }

                RemoteMountMode.FUSE -> {
                    executeFuseMount(normConn, entry.fullPath, targetDirPath)
                    val record = RemoteMountRecord(
                        id = UUID.randomUUID().toString(),
                        connectionId = normConn.id,
                        remotePath = entry.fullPath,
                        displayName = "${normConn.name} · ${entry.name}",
                        localTargetDir = targetDirPath,
                        mode = RemoteMountMode.FUSE
                    )
                    val current = loadMountsSync(context).filterNot {
                        it.connectionId == record.connectionId && it.remotePath == record.remotePath
                    }
                    saveMountsSync(context, current + record)
                    AppLogger.info(TAG, "已通过 FUSE 挂载远端目录: ${record.displayName} -> $targetDirPath")
                    "已通过 FUSE 挂载到 $targetDirPath"
                }
            }
        }
    }

    /**
     * 修改已有挂载项的本地挂载目标位置
     */
    suspend fun updateMountLocation(
        context: Context,
        record: RemoteMountRecord,
        connection: RemoteConnection?,
        newLocalParentDir: String
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val folderName = record.remotePath.trimEnd('/').substringAfterLast('/').ifBlank { record.displayName }
            val newTargetPath = File(newLocalParentDir, folderName).absolutePath
            if (record.mode == RemoteMountMode.FUSE) {
                unmountFusePath(record.localTargetDir)
                val conn = connection?.normalized() ?: error("对应的远端连接已不存在，无法重新挂载")
                executeFuseMount(conn, record.remotePath, newTargetPath)
            }
            val updated = record.copy(localTargetDir = newTargetPath)
            val next = loadMountsSync(context).map { if (it.id == updated.id) updated else it }
            saveMountsSync(context, next)
            AppLogger.info(TAG, "已修改挂载位置: ${record.displayName} -> $newTargetPath")
            "已将挂载位置更新为 $newTargetPath"
        }
    }

    /**
     * 卸载指定远端文件夹挂载记录
     */
    suspend fun unmountRemoteFolder(
        context: Context,
        record: RemoteMountRecord
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (record.mode == RemoteMountMode.FUSE) {
                unmountFusePath(record.localTargetDir)
            }
            val next = loadMountsSync(context).filterNot { it.id == record.id }
            saveMountsSync(context, next)
            AppLogger.info(TAG, "已卸载远端挂载: ${record.displayName}")
        }
    }

    private suspend fun executeFuseMount(
        normConn: RemoteConnection,
        remotePath: String,
        targetDirPath: String
    ) {
        if (!RootShellHelper.requestRootAccess()) {
            error("FUSE 挂载需要 ROOT 权限，请在设置页切换至 ROOT 模式或改用 SAF 方式")
        }
        val rcloneCheck = RootShellHelper.exec("mount/find-rclone.sh")
        val rcloneBin = rcloneCheck.out.firstOrNull { it.isNotBlank() }?.trim()
        if (rcloneBin.isNullOrBlank()) {
            error("当前设备未检测到 rclone/fusermount 环境，无法执行 FUSE 挂载，建议在设置页将远程连接切换为 SAF 方式")
        }

        val mountDir = File(targetDirPath).apply { if (!exists()) mkdirs() }
        val (remoteProtocol, remoteSpecPath, remoteUser) = when (normConn.protocol) {
            RemoteProtocol.SMB -> {
                val share = normConn.shareName.trim('/')
                val sub = remotePath.trim('/')
                val pathPart = if (sub.isEmpty()) share else "$share/$sub"
                Triple("smb", pathPart, if (normConn.anonymous) "" else normConn.username)
            }

            RemoteProtocol.FTP -> {
                val sub = remotePath.trim('/')
                Triple("ftp", sub, if (normConn.anonymous) "anonymous" else normConn.username)
            }
        }
        val res = RootShellHelper.exec(
            "mount/start-fuse.sh",
            rcloneBin,
            remoteProtocol,
            normConn.host,
            normConn.port.toString(),
            remoteSpecPath,
            remoteUser,
            mountDir.absolutePath
        )
        if (!res.isSuccess) {
            error("FUSE 挂载执行失败，设备可能受 SELinux 或命名空间限制，建议改用 SAF 方式")
        }
    }

    private suspend fun unmountFusePath(mountPath: String) {
        if (mountPath.isBlank()) return
        RootShellHelper.exec("mount/stop-fuse.sh", mountPath)
    }
}
