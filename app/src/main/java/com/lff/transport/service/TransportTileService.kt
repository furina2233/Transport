package com.lff.transport.service

import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.lff.transport.R
import android.app.PendingIntent
import android.content.Intent
import com.lff.transport.MainActivity
import com.lff.transport.data.model.ServiceRuntimeState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first

/**
 * 系统控制中心快捷开关磁贴：支持下拉面板一键启动或停止文件映射服务，并实时同步运行状态
 */
class TransportTileService : TileService() {

    companion object {
        /**
         * 通知系统控制中心刷新磁贴状态
         */
        fun requestTileSync(context: Context) {
            runCatching {
                requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, TransportTileService::class.java)
                )
            }
        }

        /**
         * Android 13+ 一键弹窗请求将快捷开关添加到系统控制中心；低版本提示手动编辑添加
         */
        fun requestAddTile(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val statusBarManager = context.getSystemService(StatusBarManager::class.java)
                if (statusBarManager != null) {
                    statusBarManager.requestAddTileService(
                        ComponentName(context.applicationContext, TransportTileService::class.java),
                        context.getString(R.string.app_name),
                        Icon.createWithResource(context, R.drawable.ic_qs_paper_plane),
                        context.mainExecutor
                    ) { resultCode ->
                        val msg = when (resultCode) {
                            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> "已添加到控制中心"
                            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> "控制中心中已存在该快捷开关"
                            else -> return@requestAddTileService
                        }
                        Toast.makeText(context.applicationContext, msg, Toast.LENGTH_SHORT).show()
                    }
                    return
                }
            }
            Toast.makeText(
                context,
                "请下拉控制中心点击编辑，找到“Transport”快捷开关并添加",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private val tileScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var collectJob: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        updateTileUi(TransportServiceController.state.value)
        collectJob?.cancel()
        collectJob = tileScope.launch {
            TransportServiceController.state.collect { state ->
                updateTileUi(state)
            }
        }
    }

    override fun onStopListening() {
        collectJob?.cancel()
        collectJob = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        val cur = TransportServiceController.state.value
        if (cur.isTransitioning) return

        if (cur.isRunning) {
            TransportServiceController.stopService(applicationContext)
            updateTileUi(TransportServiceController.state.value)
        } else {
            TransportServiceController.startService(applicationContext)
            tileScope.launch {
                TransportServiceController.state.first { !it.isTransitioning }
                if (TransportServiceController.conflict.value != null ||
                    TransportServiceController.smbIssue.value != null) openConfirmation()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun openConfirmation() {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 1, intent, PendingIntent.FLAG_IMMUTABLE))
        } else {
            startActivityAndCollapse(intent)
        }
    }

    private fun updateTileUi(state: ServiceRuntimeState) {
        val tile = qsTile ?: return
        tile.label = getString(R.string.app_name)
        tile.icon = Icon.createWithResource(this, R.drawable.ic_qs_paper_plane)
        tile.state = when {
            state.isRunning -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        tile.subtitle = when {
            state.isTransitioning && state.isRunning -> "正在停止"
            state.isTransitioning -> "正在启动"
            state.isRunning && state.isPaused -> "暂停中"
            state.isRunning -> state.mappingAddress.ifBlank { "运行中" }
            else -> "未运行"
        }
        tile.updateTile()
    }

    override fun onDestroy() {
        collectJob?.cancel()
        tileScope.cancel()
        super.onDestroy()
    }
}
