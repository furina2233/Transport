package com.lff.transport.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.wifi.WifiManager
import com.lff.transport.core.hotspot.HotspotInfo
import com.lff.transport.core.hotspot.IpConflictChecker
import com.lff.transport.core.hotspot.WifiLink
import com.lff.transport.data.model.NetworkMode
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.lff.transport.MainActivity
import com.lff.transport.R
import com.lff.transport.core.hotspot.HotspotMonitor
import com.lff.transport.core.log.AppLogger
import com.lff.transport.core.server.FixedIpRootEngine
import com.lff.transport.core.server.MdnsRootEngine
import com.lff.transport.core.server.NormalFtpEngine
import com.lff.transport.core.server.ShareEngine
import com.lff.transport.core.server.SmbBinary
import com.lff.transport.data.model.AppSettings
import com.lff.transport.data.model.RootMappingMode
import com.lff.transport.data.model.RunMode
import com.lff.transport.data.model.ServiceRuntimeState
import com.lff.transport.data.repository.SettingsRepository
import com.lff.transport.data.repository.VirtualTreeRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong

/**
 * 全局共享服务状态控制器，供 UI 层订阅和触发启停
 */
object TransportServiceController {
    data class Conflict(
        val ip: String,
        val network: Network?,
        val info: HotspotInfo,
        val unknown: Boolean
    )

    private val binaryIssue = MutableStateFlow<String?>(null)
    val smbIssue = binaryIssue.asStateFlow()

    internal fun showSmbIssue(message: String?) {
        binaryIssue.value = message
    }

    private val pending = MutableStateFlow<Conflict?>(null)
    val conflict = pending.asStateFlow()

    internal fun requestConfirmation(value: Conflict?) {
        pending.value = value
    }

    fun respond(context: Context, value: Conflict, proceed: Boolean) {
        if (!pending.compareAndSet(value, null)) return
        if (proceed) {
            startService(context, value)
        } else {
            updateState(ServiceRuntimeState(statusMessage = "已取消启动"), context)
        }
    }

    private val _state = MutableStateFlow(ServiceRuntimeState())
    val state: StateFlow<ServiceRuntimeState> = _state.asStateFlow()

    internal fun updateState(state: ServiceRuntimeState, context: Context? = null) {
        _state.value = state
        context?.let { TransportTileService.requestTileSync(it) }
    }

    fun startService(context: Context, approval: Conflict? = null) {
        if (_state.value.isTransitioning || _state.value.isRunning) return
        pending.value = null
        binaryIssue.value = null
        _state.value = _state.value.copy(isTransitioning = true, statusMessage = "")
        TransportTileService.requestTileSync(context)
        val intent = Intent(context, TransportForegroundService::class.java).apply {
            action = TransportForegroundService.ACTION_START
            approval?.let {
                putExtra("confirmedIp", it.ip)
                putExtra("confirmedNetwork", it.network?.networkHandle ?: 0L)
                putExtra("confirmedInterface", it.info.interfaceName)
                putExtra("confirmedLocalIp", it.info.ipAddress)
            }
        }
        runCatching {
            ContextCompat.startForegroundService(context, intent)
        }.onFailure { err ->
            _state.value = _state.value.copy(
                isRunning = false,
                isTransitioning = false,
                statusMessage = err.message ?: "启动服务失败"
            )
            TransportTileService.requestTileSync(context)
        }
    }

    fun stopService(context: Context) {
        if (_state.value.isTransitioning || !_state.value.isRunning) return
        _state.value = _state.value.copy(isTransitioning = true)
        TransportTileService.requestTileSync(context)
        val intent = Intent(context, TransportForegroundService::class.java).apply {
            action = TransportForegroundService.ACTION_STOP
        }
        runCatching { context.startService(intent) }.onFailure {
            _state.value = ServiceRuntimeState(isRunning = false, isTransitioning = false)
            TransportTileService.requestTileSync(context)
        }
    }
}

/**
 * 承载局域网文件映射服务的前台服务
 */
class TransportForegroundService : Service() {

    companion object {
        private const val TAG = "TransportService"
        private const val CHANNEL_ID = "transport_service_channel"
        private const val NOTIFICATION_ID = 1001

        const val ACTION_START = "com.lff.transport.action.START"
        const val ACTION_STOP = "com.lff.transport.action.STOP"
        const val ACTION_COPY_ADDRESS = "com.lff.transport.action.COPY_ADDRESS"
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val lifecycleMutex = Mutex()
    private var currentEngine: ShareEngine? = null
    private var engineSession = 0L
    private var wifiLink: WifiLink? = null
    private val wifiProperties = MutableStateFlow<Map<Network, LinkProperties>>(emptyMap())
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var stopping = false
    private var hotspotReceiver: BroadcastReceiver? = null
    private var guardJob: Job? = null
    private var treeSyncJob: Job? = null
    private var treeReloadJob: Job? = null
    private var settingsSyncJob: Job? = null
    private var hotReloadJob: Job? = null
    @Volatile
    private var liveNodes: List<com.lff.transport.data.model.VirtualNode> = emptyList()
    @Volatile
    private var liveSettings: AppSettings = AppSettings()
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val lastActivityMs = AtomicLong(System.currentTimeMillis())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startSharing(intent)
            ACTION_STOP -> stopSharingAndSelf("用户手动停止服务")
            ACTION_COPY_ADDRESS -> {
                val addr = TransportServiceController.state.value.mappingAddress
                if (addr.isNotBlank()) {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("Transport Address", addr))
                    Toast.makeText(this, "已复制地址：$addr", Toast.LENGTH_SHORT).show()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun startSharing(confirmation: Intent? = null) {
        if (stopping) return
        startForeground(NOTIFICATION_ID, buildNotification("正在启动共享服务...", "", true))

        serviceScope.launch {
            lifecycleMutex.withLock {
                if (stopping) return@withLock
                val previousWifi = wifiLink
                clearNetworkGuards()
                hotReloadJob?.cancel()
                treeReloadJob?.cancel()
                TransportServiceController.updateState(ServiceRuntimeState(isTransitioning = true), applicationContext)
                settingsSyncJob?.cancel()
                treeSyncJob?.cancel()
                if (networkCallback == null && !registerWifiMonitor()) {
                    stopEngineAndSelfLocked("无法监听 Wi-Fi 连接变化，服务已停止")
                    return@withLock
                }
                val settingsRepo = SettingsRepository(applicationContext)
                val treeRepo = VirtualTreeRepository(applicationContext)
                val settings = settingsRepo.getSnapshot()
                val nodes = treeRepo.getNodesSnapshot()
                liveNodes = nodes
                liveSettings = settings

                // 配置页热重载：持续订阅目录树变更，防抖后自动热更新运行中的映射引擎
                treeSyncJob = serviceScope.launch {
                    treeRepo.nodesFlow.collect { latest ->
                        val changed = latest != liveNodes
                        liveNodes = latest
                        if (changed && TransportServiceController.state.value.isRunning) {
                            treeReloadJob?.cancel()
                            treeReloadJob = serviceScope.launch {
                                delay(250L)
                                AppLogger.info(TAG, "检测到配置页目录变更，正在热重载映射目录树...")
                                currentEngine?.onConfigChanged(liveSettings, liveNodes)
                            }
                        }
                    }
                }
                // 全局热重载：仅当影响引擎运行的设置项变动时防抖重启，避免切换主题等无关项导致断流
                settingsSyncJob = serviceScope.launch {
                    settingsRepo.settingsFlow.collect { latest ->
                        val prev = liveSettings
                        if (stopping) return@collect
                        if (needsEngineRestart(prev, latest)) {
                            hotReloadJob?.cancel()
                            hotReloadJob = serviceScope.launch {
                                delay(350L)
                                AppLogger.info(TAG, "检测到服务相关设置变动，正在自动热重启服务...")
                                startSharing()
                            }
                        } else {
                            hotReloadJob?.cancel()
                            liveSettings = latest
                            if (prev.showNotificationActions != latest.showNotificationActions) {
                                updateNotification(TransportServiceController.state.value)
                            }
                        }
                    }
                }

                // 先清理旧映射，避免将应用自己叠加的地址判为占用。
                runCatching { currentEngine?.stop() }
                currentEngine = null
                releaseLocks()
                if (settings.usesSmb) {
                    val issue = SmbBinary.startupIssue(applicationContext, settings)
                    if (issue != null) {
                        TransportServiceController.showSmbIssue(issue)
                        stopEngineAndSelfLocked(issue, showToast = false)
                        return@withLock
                    }
                }
                val wifi = settings.networkMode == NetworkMode.WIFI
                val link = when {
                    !wifi -> null
                    previousWifi != null -> currentWifi(previousWifi.network)
                    else -> awaitWifi()
                }
                if (wifi && link == null) {
                    val msg = if (previousWifi != null) "Wi-Fi 连接已断开或切换，请手动重新启动服务"
                        else "请连接 Wi-Fi 并确认手机已获取 IPv4 地址"
                    stopEngineAndSelfLocked(msg)
                    return@withLock
                }
                // 热点和 Wi-Fi 可能共用 wlan 系列网卡名，首次探测时先接收已有的客户端接口。
                if (!wifi && wifiProperties.value.isEmpty() && hotspotInfo().interfaceName.startsWith("wlan")) {
                    withTimeoutOrNull(500L) { wifiProperties.first { it.isNotEmpty() } }
                }
                val hotspot = link?.info ?: hotspotInfo()
                if (!hotspot.isEnabled || hotspot.ipAddress.isBlank()) {
                    stopEngineAndSelfLocked("请先开启手机热点并确认已获取热点 IP 地址")
                    return@withLock
                }
                wifiLink = link
                val mode = if (wifi) "Wi-Fi" else "热点"
                AppLogger.info(TAG, "$mode 共享接口 ${hotspot.interfaceName}，本机地址 ${hotspot.ipAddress}")
                val problem = checkFixedIp(settings, link, hotspot, confirmation)
                if (problem != null) {
                    stopEngineAndSelfLocked(problem)
                    return@withLock
                }
                if (link != null && currentWifi(link.network) != link) {
                    stopEngineAndSelfLocked("Wi-Fi 连接已变化，请重新启动服务")
                    return@withLock
                }

                // ROOT 模式下开启“无设备连接热点时自动暂停”时，若当前无设备连入热点则直接进入暂停态
                if (!wifi && settings.runMode == RunMode.ROOT && settings.autoPauseWhenNoHotspotClients) {
                    val hotspotClients = HotspotMonitor.getHotspotConnectedClientCount(hotspot.interfaceName)
                    if (hotspotClients == 0) {
                        val pausedState = ServiceRuntimeState(
                            isRunning = true,
                            isPaused = true,
                            isTransitioning = false,
                            mappingAddress = "",
                            activePort = 0,
                            activeClientCount = 0,
                            statusMessage = ""
                        )
                        TransportServiceController.updateState(pausedState, applicationContext)
                        updateNotification(pausedState)
                        AppLogger.info(TAG, "当前热点连接设备数为 0，服务进入自动暂停态，等待设备连接后恢复")
                        startGuards(settings)
                        return@withLock
                    }
                }

                // 旧会话的关闭通知可能晚于新引擎启动，只接收当前引擎的计数。
                val session = ++engineSession
                val onClientChanged: (Int) -> Unit = { count ->
                    serviceScope.launch {
                        val cur = TransportServiceController.state.value
                        if (session == engineSession && cur.isRunning && !cur.isPaused && !cur.isTransitioning) {
                            val updated = cur.copy(activeClientCount = count)
                            TransportServiceController.updateState(updated)
                            updateNotification(updated)
                        }
                    }
                }
                val onActivity: () -> Unit = {
                    lastActivityMs.set(System.currentTimeMillis())
                }

                val nodesProvider: () -> List<com.lff.transport.data.model.VirtualNode> = { liveNodes }
                val settingsProvider: () -> AppSettings = { liveSettings }
                val engine: ShareEngine = when (settings.runMode) {
                    RunMode.NORMAL -> NormalFtpEngine(
                        context = applicationContext,
                        hotspot = hotspot,
                        settingsProvider = settingsProvider,
                        nodesProvider = nodesProvider,
                        onClientCountChanged = onClientChanged,
                        onActivity = onActivity
                    )

                    RunMode.ROOT -> when (settings.rootMappingMode) {
                        RootMappingMode.MDNS -> MdnsRootEngine(
                            context = applicationContext,
                            hotspot = hotspot,
                            settingsProvider = settingsProvider,
                            nodesProvider = nodesProvider,
                            onClientCountChanged = onClientChanged,
                            onActivity = onActivity
                        )

                        RootMappingMode.FIXED_IP -> FixedIpRootEngine(
                            context = applicationContext,
                            hotspot = hotspot,
                            settingsProvider = settingsProvider,
                            nodesProvider = nodesProvider,
                            onClientCountChanged = onClientChanged,
                            onActivity = onActivity
                        )
                    }
                }

                val result = engine.start()
                if (result.isFailure) {
                    val err = result.exceptionOrNull()?.message ?: "启动服务失败"
                    AppLogger.error(TAG, "服务启动失败: $err")
                    stopEngineAndSelfLocked(err)
                    return@withLock
                }

                currentEngine = engine
                if (link == null && wifiProperties.value.values.any { it.interfaceName == hotspot.interfaceName }) {
                    stopEngineAndSelfLocked("热点网卡已切换为 Wi-Fi，服务已停止")
                    return@withLock
                }
                if (link != null && currentWifi(link.network) != link) {
                    stopEngineAndSelfLocked("Wi-Fi 连接已变化，请重新启动服务")
                    return@withLock
                }
                lastActivityMs.set(System.currentTimeMillis())
                if (settings.keepAliveOnScreenOff) {
                    acquireLocks()
                }

                val runningState = ServiceRuntimeState(
                    isRunning = true,
                    isTransitioning = false,
                    mappingAddress = engine.mappingAddress,
                    fallbackAddress = (engine as? MdnsRootEngine)?.fallbackAddress.orEmpty(),
                    activePort = engine.activePort,
                    activeClientCount = 0,
                    statusMessage = ""
                )
                TransportServiceController.updateState(runningState, applicationContext)
                updateNotification(runningState)
                AppLogger.info(TAG, "服务运行中: ${engine.mappingAddress}")

                startGuards(settings)
            }
        }
    }

    /** 所有启动入口共用同一检查。强制启动确认只对本次请求和原网络地址有效。 */
    private suspend fun checkFixedIp(
        settings: AppSettings,
        link: WifiLink?,
        info: HotspotInfo,
        confirmation: Intent?
    ): String? {
        val fixed = settings.runMode == RunMode.ROOT && settings.rootMappingMode == RootMappingMode.FIXED_IP
        val ip = settings.activeFixedIpAddress.trim()
        if (confirmation?.hasExtra("confirmedIp") == true) {
            if (!fixed || confirmation.getStringExtra("confirmedIp") != ip ||
                confirmation.getLongExtra("confirmedNetwork", -1) != (link?.network?.networkHandle ?: 0L) ||
                confirmation.getStringExtra("confirmedInterface") != info.interfaceName ||
                confirmation.getStringExtra("confirmedLocalIp") != info.ipAddress) {
                return "网络或固定 IP 已变化，请重新启动服务"
            }
            return link?.validateFixedIp(ip)
        }
        if (!fixed) return null
        link?.validateFixedIp(ip)?.let { return it }
        val probe = when {
            link != null -> IpConflictChecker.probeWifi(link, ip)
            IpConflictChecker.isIpInUseByOtherDevice(ip) -> IpConflictChecker.Probe.OCCUPIED
            else -> IpConflictChecker.Probe.CLEAR
        }
        if (probe == IpConflictChecker.Probe.CLEAR) return null
        TransportServiceController.requestConfirmation(
            TransportServiceController.Conflict(ip, link?.network, info, probe == IpConflictChecker.Probe.UNKNOWN)
        )
        return "请在应用内确认固定 IP 地址 $ip"
    }

    /**
     * 判断两次设置变更是否需要重启底层映射引擎（排除主题、日志路径、选择器偏好等 UI 配置）
     */
    private fun needsEngineRestart(old: AppSettings, new: AppSettings): Boolean {
        if (old.networkMode != new.networkMode || old.runMode != new.runMode ||
            old.readOnly != new.readOnly || old.allowAnonymous != new.allowAnonymous ||
            old.username != new.username || old.password != new.password ||
            old.keepAliveOnScreenOff != new.keepAliveOnScreenOff ||
            old.idleTimeoutMinutes != new.idleTimeoutMinutes ||
            (!new.usesSmb && old.filenameEncoding != new.filenameEncoding)
        ) return true

        // 预先配置其他模式时，保持当前连接。
        if (new.runMode == RunMode.NORMAL) return old.ftpPort != new.ftpPort
        if (old.rootMappingMode != new.rootMappingMode ||
            old.allowAllPartitions != new.allowAllPartitions ||
            (new.networkMode == NetworkMode.HOTSPOT &&
                old.autoPauseWhenNoHotspotClients != new.autoPauseWhenNoHotspotClients)
        ) return true

        if (new.usesSmb && (old.useCustomSmb != new.useCustomSmb ||
                (new.useCustomSmb && old.customSmbHash != new.customSmbHash) ||
                old.smbShareName != new.smbShareName ||
                old.smbForwardPort445 != new.smbForwardPort445)
        ) return true

        return when (new.rootMappingMode) {
            RootMappingMode.MDNS -> old.mdnsHostName != new.mdnsHostName ||
                old.mdnsProtocol != new.mdnsProtocol ||
                (!new.usesSmb && old.mdnsPort != new.mdnsPort)
            RootMappingMode.FIXED_IP -> old.activeFixedIpAddress != new.activeFixedIpAddress ||
                old.fixedIpProtocol != new.fixedIpProtocol ||
                (!new.usesSmb && (old.fixedIpPort != new.fixedIpPort ||
                    old.fixedIpForwardPort21 != new.fixedIpForwardPort21))
        }
    }

    private fun clearNetworkGuards() {
        guardJob?.cancel()
        guardJob = null
        unregisterHotspotReceiver()
    }

    /** Wi-Fi 即使没有外网也可能用于共享，跟踪所有匹配的连接，重载期间保留网络标识。 */
    private fun registerWifiMonitor(): Boolean {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) {
                if (networkCallback !== this) return
                wifiProperties.value = wifiProperties.value - network
                if (guardJob != null && wifiLink?.network == network) {
                    stopSharingAndSelf("Wi-Fi 已断开或切换，服务已停止")
                }
            }

            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
                if (networkCallback !== this) return
                wifiProperties.value = wifiProperties.value + (network to properties)
                val link = wifiLink ?: return
                if (guardJob != null && network == link.network && WifiLink.from(network, properties) != link) {
                    AppLogger.info(TAG, "Wi-Fi 接口或地址变化，重新绑定服务")
                    startSharing()
                }
            }
        }
        return try {
            getSystemService(ConnectivityManager::class.java)
                .registerNetworkCallback(WifiLink.request, callback, android.os.Handler(mainLooper))
            networkCallback = callback
            true
        } catch (e: RuntimeException) {
            AppLogger.warn(TAG, "注册 Wi-Fi 监听失败：${e.message}")
            false
        }
    }

    private fun currentWifi(network: Network): WifiLink? =
        wifiProperties.value[network]?.let { WifiLink.from(network, it) }

    private suspend fun awaitWifi(): WifiLink? {
        // 注册回调后系统异步发送已有连接，等待可用的 IPv4 地址。
        val cm = getSystemService(ConnectivityManager::class.java)
        return withTimeoutOrNull(1500L) {
            wifiProperties.mapNotNull { links ->
                val preferred = cm.activeNetwork?.takeIf { it in links } ?: links.keys.singleOrNull()
                preferred?.let { network -> WifiLink.from(network, links.getValue(network)) }
            }.first()
        }
    }

    private fun hotspotInfo(): HotspotInfo {
        val clients = wifiProperties.value.values.mapNotNull { it.interfaceName }.toSet()
        return HotspotMonitor.getHotspotInfo(applicationContext, clients)
    }

    private fun startGuards(settings: AppSettings) {
        val link = wifiLink
        if (link == null) {
            hotspotReceiver = HotspotMonitor.registerHotspotReceiver(applicationContext) { enabled ->
                if (!enabled && hotspotReceiver != null) stopSharingAndSelf("手机热点已关闭，服务自动停止")
            }
        }
        guardJob = serviceScope.launch {
            while (isActive) {
                delay(5000L)
                val info = link?.info ?: hotspotInfo()
                if (!info.isEnabled) {
                    stopSharingAndSelf("手机热点已关闭，服务自动停止")
                    break
                }

                val latestSettings = liveSettings
                if (settings.networkMode == NetworkMode.HOTSPOT && latestSettings.runMode == RunMode.ROOT &&
                    latestSettings.autoPauseWhenNoHotspotClients) {
                    val hotspotClients = HotspotMonitor.getHotspotConnectedClientCount(info.interfaceName)
                    val curState = TransportServiceController.state.value
                    if (hotspotClients == 0 && curState.isRunning && !curState.isPaused) {
                        pauseEngineForNoClients()
                        continue
                    } else if (hotspotClients > 0 && curState.isRunning && curState.isPaused) {
                        AppLogger.info(TAG, "检测到已有 $hotspotClients 台设备连接热点，自动恢复映射服务...")
                        startSharing()
                        break
                    }
                }

                // 空闲自动停止检查（仅在未暂停状态下计数）
                val curState = TransportServiceController.state.value
                if (!curState.isPaused && latestSettings.idleTimeoutMinutes > 0) {
                    val timeoutMs = latestSettings.idleTimeoutMinutes * 60_000L
                    val idleMs = System.currentTimeMillis() - lastActivityMs.get()
                    val clients = curState.activeClientCount
                    if (clients == 0 && idleMs >= timeoutMs) {
                        AppLogger.info(TAG, "已超过 ${latestSettings.idleTimeoutMinutes} 分钟无活跃连接，自动停止服务")
                        stopSharingAndSelf("空闲超时，服务已自动停止")
                        break
                    }
                }
            }
        }
    }

    private suspend fun pauseEngineForNoClients() {
        lifecycleMutex.withLock {
            val cur = TransportServiceController.state.value
            if (!cur.isRunning || cur.isPaused) return@withLock
            val engine = currentEngine
            currentEngine = null
            runCatching { engine?.stop() }
            releaseLocks()
            val pausedState = ServiceRuntimeState(
                isRunning = true,
                isPaused = true,
                isTransitioning = false,
                mappingAddress = "",
                activePort = 0,
                activeClientCount = 0,
                statusMessage = ""
            )
            TransportServiceController.updateState(pausedState, applicationContext)
            updateNotification(pausedState)
            AppLogger.info(TAG, "检测到热点连接设备数为 0，已自动暂停映射服务")
        }
    }

    private fun stopSharingAndSelf(reason: String) {
        stopping = true
        serviceScope.launch {
            lifecycleMutex.withLock {
                stopEngineAndSelfLocked(reason)
            }
        }
    }

    private suspend fun stopEngineAndSelfLocked(reason: String, showToast: Boolean = true) {
        stopping = true
        clearNetworkGuards()
        treeSyncJob?.cancel()
        treeSyncJob = null
        treeReloadJob?.cancel()
        treeReloadJob = null
        settingsSyncJob?.cancel()
        settingsSyncJob = null
        hotReloadJob?.cancel()
        hotReloadJob = null
        releaseLocks()

        val engine = currentEngine
        currentEngine = null
        runCatching { engine?.stop() }
        TransportServiceController.updateState(
            ServiceRuntimeState(
                isRunning = false,
                mappingAddress = "",
                activePort = 0,
                activeClientCount = 0,
                statusMessage = reason
            ),
            applicationContext
        )
        AppLogger.info(TAG, reason)
        if (showToast && reason != "用户手动停止服务") Toast.makeText(this, reason, Toast.LENGTH_SHORT).show()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun unregisterHotspotReceiver() {
        hotspotReceiver?.let {
            runCatching { applicationContext.unregisterReceiver(it) }
        }
        hotspotReceiver = null
    }

    private fun acquireLocks() {
        runCatching {
            val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            wifiLock = wifiManager.createWifiLock(
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY,
                "Transport:WifiLock"
            ).apply {
                setReferenceCounted(false)
                acquire()
            }
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Transport:WakeLock").apply {
                setReferenceCounted(false)
                acquire(4 * 60 * 60 * 1000L)
            }
        }
    }

    private fun releaseLocks() {
        runCatching {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        }
        wifiLock = null
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
    }

    private fun updateNotification(state: ServiceRuntimeState) {
        val title = when {
            state.isPaused -> "服务暂停中"
            state.activeClientCount > 0 -> "服务运行中（已连接 ${state.activeClientCount} 台设备）"
            else -> "服务运行中"
        }
        val content = if (state.isPaused) {
            "将电脑连接热点自动恢复"
        } else {
            state.mappingAddress
        }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(
            NOTIFICATION_ID,
            buildNotification(
                title = title,
                address = content,
                showActions = liveSettings.showNotificationActions,
                canCopyAddress = !state.isPaused && state.mappingAddress.isNotBlank()
            )
        )
    }

    private fun buildNotification(
        title: String,
        address: String,
        showActions: Boolean,
        canCopyAddress: Boolean = address.isNotBlank()
    ): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val contentText = if (address.isNotBlank()) address else "等待连接..."
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(contentText)
            .setOngoing(true)
            .setContentIntent(openPending)
            .setPriority(NotificationCompat.PRIORITY_LOW)

        if (showActions) {
            if (canCopyAddress) {
                val copyIntent = Intent(this, TransportForegroundService::class.java).apply {
                    action = ACTION_COPY_ADDRESS
                }
                val copyPending = PendingIntent.getService(
                    this,
                    1,
                    copyIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                builder.addAction(0, "复制地址", copyPending)
            }
            val stopIntent = Intent(this, TransportForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            val stopPending = PendingIntent.getService(
                this,
                2,
                stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(0, "停止服务", stopPending)
        }
        return builder.build()
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "文件映射服务",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "显示局域网文件共享服务状态与映射地址"
        }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(channel)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        AppLogger.info(TAG, "应用已从最近任务关闭，正在停止所有共享服务...")
        stopEverythingSynchronously("应用已关闭，服务已停止")
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        networkCallback?.let { callback ->
            runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(callback) }
        }
        networkCallback = null
        stopEverythingSynchronously("")
        serviceScope.cancel()
        super.onDestroy()
    }

    /**
     * 在应用被划掉或服务销毁时同步停止引擎、释放锁并复位状态，防止外部守护进程（如 smbd）残留
     */
    private fun stopEverythingSynchronously(reason: String) {
        stopping = true
        clearNetworkGuards()
        treeSyncJob?.cancel()
        treeSyncJob = null
        treeReloadJob?.cancel()
        treeReloadJob = null
        settingsSyncJob?.cancel()
        settingsSyncJob = null
        hotReloadJob?.cancel()
        hotReloadJob = null
        releaseLocks()

        val engine = currentEngine
        currentEngine = null
        if (engine != null) {
            runCatching {
                runBlocking(Dispatchers.IO) {
                    withTimeoutOrNull(3000L) {
                        engine.stop()
                    }
                }
            }
        }
        if (TransportServiceController.state.value.isRunning || reason.isNotBlank()) {
            TransportServiceController.updateState(
                ServiceRuntimeState(
                    isRunning = false,
                    mappingAddress = "",
                    activePort = 0,
                    activeClientCount = 0,
                    statusMessage = reason
                )
            )
        }
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }
}
