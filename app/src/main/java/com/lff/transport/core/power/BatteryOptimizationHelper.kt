package com.lff.transport.core.power

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings

/**
 * 电池省电策略与管理所有文件权限检测与跳转工具
 */
object BatteryOptimizationHelper {

    /**
     * 检查应用是否已加入系统电池优化白名单（无限制）
     */
    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    /**
     * 尝试按手机品牌精准打开本应用的后台电源策略（电池优化）设置页
     * 若无可用的精准跳转页或系统拦截，则返回 false，由调用方弹出简明设置指引
     */
    fun openBatteryOptimizationSettings(context: Context): Boolean {
        val manufacturer = Build.MANUFACTURER.lowercase()
        val brand = Build.BRAND.lowercase()
        val pkg = context.packageName
        val appLabel = context.applicationInfo.loadLabel(context.packageManager).toString()

        val candidates = mutableListOf<Intent>()

        when {
            // 小米 / Redmi / POCO（MIUI / 澎湃 OS）：仅跳转电源策略页或原生电池优化，不误跳自启动管理
            manufacturer.contains("xiaomi") || brand.contains("xiaomi") || brand.contains("redmi") || brand.contains("poco") -> {
                candidates += Intent().apply {
                    component = ComponentName(
                        "com.miui.powerkeeper",
                        "com.miui.powerkeeper.ui.HiddenAppsConfigActivity"
                    )
                    putExtra("package_name", pkg)
                    putExtra("package_label", appLabel)
                }
                candidates += buildRequestIgnoreBatteryIntent(pkg)
                candidates += Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            }

            // 华为（HarmonyOS / EMUI）
            manufacturer.contains("huawei") || brand.contains("huawei") -> {
                candidates += buildRequestIgnoreBatteryIntent(pkg)
                candidates += Intent().apply {
                    component = ComponentName(
                        "com.huawei.systemmanager",
                        "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"
                    )
                }
                candidates += Intent().apply {
                    component = ComponentName(
                        "com.huawei.systemmanager",
                        "com.huawei.systemmanager.optimize.process.ProtectActivity"
                    )
                }
                candidates += Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            }

            // 荣耀（MagicOS）
            manufacturer.contains("honor") || brand.contains("honor") -> {
                candidates += buildRequestIgnoreBatteryIntent(pkg)
                candidates += Intent().apply {
                    component = ComponentName(
                        "com.hihonor.systemmanager",
                        "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"
                    )
                }
                candidates += Intent().apply {
                    component = ComponentName(
                        "com.huawei.systemmanager",
                        "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"
                    )
                }
                candidates += Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            }

            // OPPO / 一加 / 真我（ColorOS / OxygenOS / Realme UI）
            manufacturer.contains("oppo") || manufacturer.contains("oneplus") || manufacturer.contains("realme") ||
                brand.contains("oppo") || brand.contains("oneplus") || brand.contains("realme") -> {
                candidates += Intent().apply {
                    component = ComponentName(
                        "com.oplus.battery",
                        "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity"
                    )
                }
                candidates += Intent().apply {
                    component = ComponentName(
                        "com.coloros.powercalculator",
                        "com.coloros.powercalculator.backgroundapp.BackgroundAppDetailActivity"
                    )
                    putExtra("package_name", pkg)
                }
                candidates += buildRequestIgnoreBatteryIntent(pkg)
                candidates += Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            }

            // vivo / iQOO（OriginOS / FuntouchOS）
            manufacturer.contains("vivo") || brand.contains("vivo") || brand.contains("iqoo") -> {
                candidates += Intent().apply {
                    component = ComponentName(
                        "com.vivo.abe",
                        "com.vivo.applicationbehaviorengine.ui.ExcessivePowerManagerActivity"
                    )
                }
                candidates += Intent().apply {
                    component = ComponentName(
                        "com.iqoo.powersaving",
                        "com.iqoo.powersaving.PowerSavingManagerActivity"
                    )
                }
                candidates += buildRequestIgnoreBatteryIntent(pkg)
                candidates += Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            }

            // 三星（One UI）
            manufacturer.contains("samsung") || brand.contains("samsung") -> {
                candidates += buildRequestIgnoreBatteryIntent(pkg)
                candidates += Intent().apply {
                    component = ComponentName(
                        "com.samsung.android.lool",
                        "com.samsung.android.sm.ui.battery.BatteryActivity"
                    )
                }
                candidates += Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            }

            // 魅族（Flyme）
            manufacturer.contains("meizu") || brand.contains("meizu") -> {
                candidates += buildRequestIgnoreBatteryIntent(pkg)
                candidates += Intent().apply {
                    component = ComponentName(
                        "com.meizu.safe",
                        "com.meizu.safe.powerui.PowerAppPermissionActivity"
                    )
                }
                candidates += Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            }

            // 原生 Android 及其他厂商
            else -> {
                candidates += buildRequestIgnoreBatteryIntent(pkg)
                candidates += Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            }
        }

        return tryStartFirstAvailable(context, candidates)
    }

    /**
     * 当无法精准跳转到系统电源策略页时，按厂商返回简明手动设置指引
     */
    fun getBatteryOptimizationGuideText(): String {
        val manufacturer = Build.MANUFACTURER.lowercase()
        val brand = Build.BRAND.lowercase()
        return when {
            manufacturer.contains("xiaomi") || brand.contains("xiaomi") || brand.contains("redmi") || brand.contains("poco") ->
                "请打开系统「设置 → 应用设置 → 应用管理 → Transport → 省电策略」，选择「无限制」。"

            manufacturer.contains("huawei") || brand.contains("huawei") ->
                "请打开系统「设置 → 应用和服务 → 应用启动管理」，找到 Transport 关闭自动管理，并开启「允许后台活动」。"

            manufacturer.contains("honor") || brand.contains("honor") ->
                "请打开系统「设置 → 应用 → 应用启动管理」，找到 Transport 关闭自动管理并开启「允许后台活动」，同时关闭电池优化。"

            manufacturer.contains("oppo") || manufacturer.contains("oneplus") || manufacturer.contains("realme") ||
                brand.contains("oppo") || brand.contains("oneplus") || brand.contains("realme") ->
                "请打开系统「设置 → 应用 → 应用管理 → Transport → 耗电管理」，开启「允许完全后台行为」。"

            manufacturer.contains("vivo") || brand.contains("vivo") || brand.contains("iqoo") ->
                "请打开系统「设置 → 电池 → 后台耗电管理」，找到 Transport 并设为「允许后台高耗电」。"

            manufacturer.contains("samsung") || brand.contains("samsung") ->
                "请打开系统「设置 → 应用程序 → Transport → 电池」，选择「不受限制」。"

            manufacturer.contains("meizu") || brand.contains("meizu") ->
                "请打开「手机管家 → 省电模式 → 待机耗电管理」，允许 Transport 在后台运行。"

            else ->
                "请打开系统「设置 → 应用 → Transport → 电池」，将后台电池使用策略设为「无限制」。"
        }
    }

    /**
     * 检查应用是否已拥有管理所有文件权限
     */
    fun hasAllFilesAccess(): Boolean = Environment.isExternalStorageManager()

    /**
     * 尝试跳转到管理所有文件权限设置页
     */
    fun openAllFilesAccessSettings(context: Context): Boolean {
        val candidates = listOf(
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                data = Uri.parse("package:${context.packageName}")
            },
            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
        )
        return tryStartFirstAvailable(context, candidates)
    }

    /**
     * 当无法自动跳转所有文件访问权限页时的手动指引
     */
    fun getAllFilesAccessGuideText(): String =
        "请打开系统「设置 → 应用管理 → Transport → 权限」，开启「所有文件访问权限」。"

    private fun buildRequestIgnoreBatteryIntent(pkg: String): Intent =
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:$pkg")
        }

    private fun tryStartFirstAvailable(context: Context, candidates: List<Intent>): Boolean {
        val pm = context.packageManager
        for (intent in candidates) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val resolvable = runCatching { intent.resolveActivity(pm) != null }.getOrDefault(false)
            if (!resolvable) continue
            val launched = runCatching {
                context.startActivity(intent)
                true
            }.getOrDefault(false)
            if (launched) return true
        }
        return false
    }
}
