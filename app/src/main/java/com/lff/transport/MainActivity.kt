package com.lff.transport

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Alignment
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FolderCopy
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Lan
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.FolderCopy
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.lff.transport.core.power.BatteryOptimizationHelper
import com.lff.transport.core.server.SmbRootEngine
import com.lff.transport.core.vfs.QuickAccessHelper
import com.lff.transport.data.model.AppSettings
import com.lff.transport.data.model.RunMode
import com.lff.transport.data.repository.RemoteConnectionRepository
import com.lff.transport.data.repository.SettingsRepository
import com.lff.transport.data.repository.VirtualTreeRepository
import com.lff.transport.service.TransportServiceController
import com.lff.transport.ui.configpage.ConfigPage
import com.lff.transport.ui.connectpage.ConnectPage
import com.lff.transport.ui.homepage.HomePage
import com.lff.transport.ui.licensepage.LicensePage
import com.lff.transport.ui.logpage.LogPage
import com.lff.transport.ui.settingspage.SettingsPage
import com.lff.transport.ui.theme.TransportTheme

private enum class MainTab(
    val route: String,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    HOME("home", "主页", Icons.Rounded.Home, Icons.Outlined.Home),
    CONNECT("connect", "连接", Icons.Rounded.Lan, Icons.Outlined.Lan),
    CONFIG("config", "配置", Icons.Rounded.FolderCopy, Icons.Outlined.FolderCopy),
    SETTINGS("settings", "设置", Icons.Rounded.Settings, Icons.Outlined.Settings)
}

private const val ROUTE_LOG = "log"
private const val ROUTE_LICENSE = "license"

class MainActivity : ComponentActivity() {
    private val navigateToConfigSignal = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (QuickAccessHelper.isShareIntent(intent)) {
            processIncomingShareIntent(Intent(intent))
            intent.action = null
        }
        // 冷启动兜底：服务未运行时清理可能因系统强杀残留的 ROOT SMB 孤儿进程
        lifecycleScope.launch {
            if (!TransportServiceController.state.value.isRunning) {
                val settings = SettingsRepository(applicationContext).getSnapshot()
                if (settings.runMode == RunMode.ROOT) {
                    SmbRootEngine.cleanupOrphanIfNeeded(applicationContext)
                }
            }
        }
        setContent {
            TransportAppRoot(navigateToConfigSignal = navigateToConfigSignal.value)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (QuickAccessHelper.isShareIntent(intent)) {
            processIncomingShareIntent(Intent(intent))
            intent.action = null
        }
    }

    /**
     * 在 Activity 生命周期协程中独立执行分享文件复制，避免被 Compose 重组取消
     */
    private fun processIncomingShareIntent(shareIntent: Intent) {
        val treeRepo = VirtualTreeRepository(applicationContext)
        lifecycleScope.launch {
            QuickAccessHelper.handleSharedIntent(this@MainActivity, shareIntent, treeRepo)
                .onSuccess { count ->
                    Toast.makeText(
                        this@MainActivity,
                        "已复制 $count 个文件到快速访问文件夹 Transport",
                        Toast.LENGTH_LONG
                    ).show()
                    navigateToConfigSignal.value += 1
                }
                .onFailure { err ->
                    Toast.makeText(
                        this@MainActivity,
                        err.message ?: "处理分享文件失败",
                        Toast.LENGTH_LONG
                    ).show()
                }
        }
    }
}

@Composable
private fun TransportAppRoot(
    navigateToConfigSignal: Int
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val settingsRepo = remember { SettingsRepository(context.applicationContext) }
    val treeRepo = remember { VirtualTreeRepository(context.applicationContext) }
    val connectionRepo = remember { RemoteConnectionRepository(context.applicationContext) }

    val settings by settingsRepo.settingsFlow.collectAsStateWithLifecycle(
        initialValue = AppSettings(),
        minActiveState = Lifecycle.State.STARTED
    )
    // 仅在应用处于前台时监听虚拟目录树变更并触发配置页列表热更新
    val nodes by treeRepo.nodesFlow.collectAsStateWithLifecycle(
        initialValue = emptyList(),
        minActiveState = Lifecycle.State.STARTED
    )
    val remoteConnections by connectionRepo.connectionsFlow.collectAsStateWithLifecycle(
        initialValue = emptyList(),
        minActiveState = Lifecycle.State.STARTED
    )
    val runtimeState by TransportServiceController.state.collectAsStateWithLifecycle(
        minActiveState = Lifecycle.State.STARTED
    )

    var showAllFilesDialog by remember { mutableStateOf(false) }

    // Android 13+ 请求前台服务通知权限
    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ -> }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    // 每次进入应用（ON_START）检测一次“管理所有文件”权限
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) {
                if (!BatteryOptimizationHelper.hasAllFilesAccess()) {
                    showAllFilesDialog = true
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    TransportTheme(themeMode = settings.themeMode) {
        val navController = rememberNavController()
        val navBackStackEntry by navController.currentBackStackEntryAsState()
        val currentRoute = navBackStackEntry?.destination?.route
        val showBottomBar = currentRoute != ROUTE_LOG && currentRoute != ROUTE_LICENSE
        var configSelectionBottomBar by remember { mutableStateOf<(@Composable () -> Unit)?>(null) }

        // 离开配置页与连接页时清空覆盖在底部 Tab 栏上的多选操作栏
        LaunchedEffect(currentRoute) {
            if (currentRoute != MainTab.CONFIG.route && currentRoute != MainTab.CONNECT.route) {
                configSelectionBottomBar = null
            }
        }

        // 分享文件处理完成后自动切到配置页展示快速访问文件夹
        LaunchedEffect(navigateToConfigSignal) {
            if (navigateToConfigSignal > 0) {
                navController.navigate(MainTab.CONFIG.route) {
                    popUpTo(navController.graph.findStartDestination().id) {
                        saveState = true
                    }
                    launchSingleTop = true
                    restoreState = true
                }
            }
        }

        Box(modifier = Modifier.fillMaxSize()) {
            Scaffold(
                containerColor = androidx.compose.material3.MaterialTheme.colorScheme.background,
                bottomBar = {
                    if (showBottomBar) {
                        NavigationBar(
                            containerColor = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainer
                        ) {
                            MainTab.entries.forEach { tab ->
                                val selected = currentRoute == tab.route
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = {
                                        navController.navigate(tab.route) {
                                            popUpTo(navController.graph.findStartDestination().id) {
                                                saveState = true
                                            }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                            contentDescription = tab.label
                                        )
                                    },
                                    label = { Text(tab.label) }
                                )
                            }
                        }
                    }
                }
            ) { innerPadding ->
                NavHost(
                    navController = navController,
                    startDestination = MainTab.HOME.route,
                    enterTransition = { fadeIn(animationSpec = tween(175)) },
                    exitTransition = { fadeOut(animationSpec = tween(175)) },
                    popEnterTransition = { fadeIn(animationSpec = tween(175)) },
                    popExitTransition = { fadeOut(animationSpec = tween(175)) },
                    modifier = if (showBottomBar) Modifier.padding(innerPadding) else Modifier
                ) {
                    composable(MainTab.HOME.route) {
                        HomePage(
                            runtimeState = runtimeState,
                            settings = settings
                        )
                    }
                    composable(MainTab.CONNECT.route) {
                        ConnectPage(
                            settings = settings,
                            connections = remoteConnections,
                            connectionRepository = connectionRepo,
                            onSelectionBottomBarChanged = { bar -> configSelectionBottomBar = bar }
                        )
                    }
                    composable(MainTab.CONFIG.route) {
                        ConfigPage(
                            settings = settings,
                            runtimeState = runtimeState,
                            nodes = nodes,
                            treeRepository = treeRepo,
                            onSelectionBottomBarChanged = { bar -> configSelectionBottomBar = bar }
                        )
                    }
                    composable(MainTab.SETTINGS.route) {
                        SettingsPage(
                            settings = settings,
                            runtimeState = runtimeState,
                            settingsRepository = settingsRepo,
                            onOpenLogPage = { navController.navigate(ROUTE_LOG) },
                            onOpenLicensePage = { navController.navigate(ROUTE_LICENSE) }
                        )
                    }
                    composable(ROUTE_LOG) {
                        LogPage(
                            logSaveTreeUri = settings.logSaveTreeUri,
                            onNavigateBack = { navController.popBackStack() }
                        )
                    }
                    composable(ROUTE_LICENSE) {
                        LicensePage(
                            onNavigateBack = { navController.popBackStack() }
                        )
                    }
                }
            }

            // 配置页长按多选时，下方功能栏直接覆盖在底部 Tab 栏之上
            configSelectionBottomBar?.let { overlayBar ->
                Box(modifier = Modifier.align(Alignment.BottomCenter)) {
                    overlayBar()
                }
            }
        }

        val smbIssue by TransportServiceController.smbIssue.collectAsStateWithLifecycle()
        smbIssue?.let { message ->
            val dismiss = { TransportServiceController.showSmbIssue(null) }
            AlertDialog(
                onDismissRequest = dismiss,
                title = { Text("无法启动 SMB 服务") },
                text = { Text(message) },
                confirmButton = {
                    TextButton(onClick = {
                        dismiss()
                        navController.navigate(MainTab.SETTINGS.route) { launchSingleTop = true }
                    }) { Text("前往设置") }
                },
                dismissButton = { TextButton(onClick = dismiss) { Text("关闭") } }
            )
        }

        val conflict by TransportServiceController.conflict.collectAsStateWithLifecycle()
        conflict?.let { prompt ->
            val cancel = { TransportServiceController.respond(context, prompt, false) }
            AlertDialog(
                onDismissRequest = cancel,
                title = { Text(if (prompt.unknown) "无法确认固定 IP 状态" else "固定 IP 已被占用") },
                text = {
                    val detail = if (prompt.unknown) "无法确认 ${prompt.ip} 是否空闲"
                        else "检测到其他设备正在使用 ${prompt.ip}"
                    Text("$detail，仍要启动可能导致地址冲突或无法访问。建议在设置中更换固定 IP。")
                },
                confirmButton = {
                    TextButton(onClick = { TransportServiceController.respond(context, prompt, true) }) {
                        Text("仍要启动")
                    }
                },
                dismissButton = { TextButton(onClick = cancel) { Text("取消") } }
            )
        }

        if (showAllFilesDialog) {
            AlertDialog(
                onDismissRequest = { showAllFilesDialog = false },
                title = { Text("缺少管理所有文件权限") },
                text = { Text("应用尚未获得“管理所有文件”权限，建议前往系统设置开启以提升共享目录访问速度与兼容性。") },
                confirmButton = {
                    TextButton(
                        onClick = {
                            showAllFilesDialog = false
                            val opened = BatteryOptimizationHelper.openAllFilesAccessSettings(context)
                            if (!opened) {
                                Toast.makeText(context, "未能打开权限设置页，请手动前往系统设置开启", Toast.LENGTH_LONG).show()
                            }
                        }
                    ) {
                        Text("跳转")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showAllFilesDialog = false }) {
                        Text("确定")
                    }
                }
            )
        }
    }
}
