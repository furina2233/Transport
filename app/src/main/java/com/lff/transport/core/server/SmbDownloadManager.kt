package com.lff.transport.core.server

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object SmbDownloadManager {
    data class Outcome(
        val title: String,
        val message: String,
        val manualUrl: String? = null
    )

    private val supportedAbis = setOf("armeabi-v7a", "x86", "x86_64")

    suspend fun downloadForDevice(context: Context): Outcome = withContext(Dispatchers.IO) {
        val abi = Build.SUPPORTED_ABIS.firstOrNull()
            ?: return@withContext Outcome("无法检测设备架构", "请手动选择适用于设备的 smbd 文件。")

        if (abi == "arm64-v8a") {
            return@withContext Outcome("已满足要求", "应用内嵌的 smbd 已适配 ARM64，无需下载。")
        }
        if (abi !in supportedAbis) {
            return@withContext Outcome("暂不支持此架构", "当前设备架构为 $abi，仓库暂未提供对应的 smbd 文件。")
        }

        val url = "https://raw.githubusercontent.com/furina2233/Transport/master/smbd/$abi/smbd"
        val failure = Outcome("下载失败", "下载失败，你可以复制下方的链接手动下载。", manualUrl = url)
        try {
            val manager = context.getSystemService(DownloadManager::class.java)
                ?: return@withContext failure

            val query = DownloadManager.Query().setFilterByStatus(
                DownloadManager.STATUS_PENDING or
                    DownloadManager.STATUS_RUNNING or
                    DownloadManager.STATUS_PAUSED
            )
            manager.query(query).use { cursor ->
                while (cursor.moveToNext()) {
                    if (cursor.getString(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_URI)) == url) {
                        return@withContext Outcome("下载进行中", "适用于 $abi 的 smbd 已在系统下载队列中，请查看系统通知。")
                    }
                }
            }

            val request = DownloadManager.Request(Uri.parse(url))
                .setTitle("下载适合设备的 smbd")
                .setDescription("正在下载适用于 $abi 的 Samba 服务程序")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(
                    Environment.DIRECTORY_DOWNLOADS,
                    "Transport/smbd/$abi/smbd-${System.currentTimeMillis()}"
                )
            val id = manager.enqueue(request)
            if (id <= 0) {
                return@withContext failure
            }
            return@withContext Outcome("下载创建成功", "下载创建成功，请前往系统下载器查看。")
        } catch (_: Exception) {
            return@withContext failure
        }
    }
}
