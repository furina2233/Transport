package com.lff.transport.core.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.lff.transport.BuildConfig
import com.lff.transport.core.log.AppLogger
import com.lff.transport.shizuku.IShizukuFileService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import kotlin.coroutines.resume

/**
 * Shizuku 返回的文件条目元数据
 */
data class ShizukuEntryMeta(
    val name: String,
    val isDirectory: Boolean,
    val size: Long,
    val lastModified: Long,
    val canWrite: Boolean
)

/**
 * Shizuku 权限检测、UserService 绑定与受限目录（Android/data、Android/obb）访问封装
 */
object ShizukuHelper {
    private const val TAG = "ShizukuHelper"
    private const val REQUEST_CODE_SHIZUKU = 2001

    @Volatile
    private var fileService: IShizukuFileService? = null

    private var boundConnection: ServiceConnection? = null

    fun isServiceAvailable(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun hasPermission(): Boolean {
        if (!isServiceAvailable()) return false
        return runCatching {
            !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
    }

    /**
     * 检查 Shizuku 服务并在需要时弹出 Shizuku 授权框
     */
    suspend fun requestPermission(): Result<Unit> {
        if (!isServiceAvailable()) {
            return Result.failure(IllegalStateException("未检测到运行中的 Shizuku 服务，请先安装并启动 Shizuku"))
        }
        if (Shizuku.isPreV11()) {
            return Result.failure(IllegalStateException("当前 Shizuku 版本过低，请升级至最新版本"))
        }
        if (hasPermission()) {
            return Result.success(Unit)
        }
        val granted = withTimeoutOrNull(30_000L) {
            suspendCancellableCoroutine { cont ->
                val listener = object : Shizuku.OnRequestPermissionResultListener {
                    override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                        if (requestCode != REQUEST_CODE_SHIZUKU) return
                        Shizuku.removeRequestPermissionResultListener(this)
                        if (cont.isActive) {
                            cont.resume(grantResult == PackageManager.PERMISSION_GRANTED)
                        }
                    }
                }
                Shizuku.addRequestPermissionResultListener(listener)
                cont.invokeOnCancellation {
                    Shizuku.removeRequestPermissionResultListener(listener)
                }
                runCatching { Shizuku.requestPermission(REQUEST_CODE_SHIZUKU) }.onFailure {
                    Shizuku.removeRequestPermissionResultListener(listener)
                    if (cont.isActive) cont.resume(false)
                }
            }
        } ?: false

        return if (granted) {
            AppLogger.info(TAG, "已获得 Shizuku 授权")
            Result.success(Unit)
        } else {
            AppLogger.warn(TAG, "未获得 Shizuku 授权")
            Result.failure(IllegalStateException("未获得 Shizuku 授权，无法切换至 Shizuku 模式"))
        }
    }

    /**
     * 确保已绑定运行在 ADB uid=2000 进程中的 UserService
     */
    suspend fun ensureBound(context: Context): IShizukuFileService? {
        fileService?.let { svc ->
            if (svc.asBinder().isBinderAlive) return svc
        }
        if (!hasPermission()) return null

        val args = Shizuku.UserServiceArgs(
            ComponentName(context.packageName, ShizukuFileService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("shizuku_fs")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)

        return withTimeoutOrNull(8_000L) {
            suspendCancellableCoroutine { cont ->
                val conn = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                        val stub = IShizukuFileService.Stub.asInterface(service)
                        fileService = stub
                        boundConnection = this
                        AppLogger.info(TAG, "Shizuku UserService 已连接")
                        if (cont.isActive) cont.resume(stub)
                    }

                    override fun onServiceDisconnected(name: ComponentName?) {
                        fileService = null
                        boundConnection = null
                        AppLogger.warn(TAG, "Shizuku UserService 已断开")
                    }
                }
                runCatching {
                    Shizuku.bindUserService(args, conn)
                }.onFailure { err ->
                    AppLogger.error(TAG, "绑定 Shizuku UserService 失败: ${err.message}")
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    }

    /**
     * 利用 Shizuku 静默授予省电无限制白名单与管理所有文件权限
     */
    suspend fun applySystemExemptions(context: Context): Boolean = withContext(Dispatchers.IO) {
        val svc = ensureBound(context) ?: return@withContext false
        val pkg = context.packageName
        runCatching {
            val res1 = svc.execCommand("cmd deviceidle whitelist +$pkg")
            val res2 = svc.execCommand("appops set $pkg MANAGE_EXTERNAL_STORAGE allow")
            AppLogger.info(TAG, "已通过 Shizuku 配置省电白名单与存储权限: [$res1] [$res2]")
            true
        }.onFailure {
            AppLogger.warn(TAG, "通过 Shizuku 配置系统豁免失败: ${it.message}")
        }.getOrDefault(false)
    }

    fun getBoundService(): IShizukuFileService? {
        val svc = fileService ?: return null
        return if (svc.asBinder().isBinderAlive) svc else null
    }

    fun listEntriesSync(path: String): List<ShizukuEntryMeta>? {
        val svc = getBoundService() ?: return null
        return runCatching {
            svc.listEntries(path)?.mapNotNull { decodeEntry(it) }
        }.getOrNull()
    }

    fun statEntrySync(path: String): ShizukuEntryMeta? {
        val svc = getBoundService() ?: return null
        return runCatching {
            svc.statEntry(path)?.let { decodeEntry(it) }
        }.getOrNull()
    }

    fun openInputStreamSync(path: String, offset: Long = 0L): InputStream? {
        val svc = getBoundService() ?: return null
        val pfd = runCatching { svc.openFileRead(path) }.getOrNull() ?: return null
        val stream = ParcelFileDescriptor.AutoCloseInputStream(pfd)
        if (offset > 0L) {
            var remaining = offset
            while (remaining > 0L) {
                val skipped = stream.skip(remaining)
                if (skipped <= 0L) break
                remaining -= skipped
            }
        }
        return stream
    }

    fun openOutputStreamSync(path: String, append: Boolean): OutputStream? {
        val svc = getBoundService() ?: return null
        val pfd = runCatching { svc.openFileWrite(path, append) }.getOrNull() ?: return null
        return ParcelFileDescriptor.AutoCloseOutputStream(pfd)
    }

    fun mkdirsSync(path: String): Boolean {
        val svc = getBoundService() ?: return false
        return runCatching { svc.mkdirs(path) }.getOrDefault(false)
    }

    fun deleteSync(path: String): Boolean {
        val svc = getBoundService() ?: return false
        return runCatching { svc.deleteRecursively(path) }.getOrDefault(false)
    }

    fun renameSync(fromPath: String, toPath: String): Boolean {
        val svc = getBoundService() ?: return false
        return runCatching { svc.renameTo(fromPath, toPath) }.getOrDefault(false)
    }

    private fun decodeEntry(raw: String): ShizukuEntryMeta? {
        val parts = raw.split('|')
        if (parts.size < 5) return null
        return ShizukuEntryMeta(
            name = parts[0],
            isDirectory = parts[1] == "1",
            size = parts[2].toLongOrNull() ?: 0L,
            lastModified = parts[3].toLongOrNull() ?: System.currentTimeMillis(),
            canWrite = parts[4] == "1"
        )
    }
}
