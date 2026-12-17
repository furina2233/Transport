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
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FolderCopy
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.FolderCopy
import androidx.compose.material.icons.rounded.Home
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.lff.transport.core.power.BatteryOptimizationHelper
import com.lff.transport.core.vfs.QuickAccessHelper
import com.lff.transport.data.model.AppSettings
import com.lff.transport.data.repository.SettingsRepository
import com.lff.transport.data.repository.VirtualTreeRepository
import com.lff.transport.service.TransportServiceController
import com.lff.transport.ui.configpage.ConfigPage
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
    CONFIG("config", "配置", Icons.Rounded.FolderCopy, Icons.Outlined.FolderCopy),
    SETTINGS("settings", "设置", Icons.Rounded.Settings, Icons.Outlined.Settings)
}

private const val ROUTE_LOG = "log"
private const val ROUTE_LICENSE = "license"

class MainActivity : ComponentActivity() {
    private val pendingShareIntent = mutableStateOf<Intent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (QuickAccessHelper.isShareIntent(intent)) {
            pendingShareIntent.value = Intent(intent)
            intent.action = null
        }
        setContent {
            TransportAppRoot(
                incomingShareIntent = pendingShareIntent.value,
                onShareIntentConsumed = { pendingShareIntent.value = null }
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (QuickAccessHelper.isShareIntent(intent)) {
            pendingShareIntent.value = Intent(intent)
            intent.action = null
        }
    }
}

@Composable
private fun TransportAppRoot(
    incomingShareIntent: Intent?,
    onShareIntentConsumed: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val settingsRepo = remember { SettingsRepository(context.applicationContext) }
    val treeRepo = remember { VirtualTreeRepository(context.applicationContext) }

    val settings by settingsRepo.settingsFlow.collectAsState(initial = AppSettings())
    val nodes by treeRepo.nodesFlow.collectAsState(initial = emptyList())
    val runtimeState by TransportServiceController.state.collectAsState()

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

        // 处理从系统分享面板传入的文件：自动在根位置创建快速访问文件夹并复制文件
        LaunchedEffect(incomingShareIntent) {
            val shareIntent = incomingShareIntent ?: return@LaunchedEffect
            onShareIntentConsumed()
            QuickAccessHelper.handleSharedIntent(context, shareIntent, treeRepo)
                .onSuccess { count ->
                    Toast.makeText(
                        context,
                        "已复制 $count 个文件到快速访问文件夹 Transport",
                        Toast.LENGTH_LONG
                    ).show()
                    navController.navigate(MainTab.CONFIG.route) {
                        popUpTo(navController.graph.findStartDestination().id) {
                            saveState = true
                        }
                        launchSingleTop = true
                        restoreState = true
                    }
                }
                .onFailure { err ->
                    Toast.makeText(
                        context,
                        err.message ?: "处理分享文件失败",
                        Toast.LENGTH_LONG
                    ).show()
                }
        }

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
                modifier = if (showBottomBar) Modifier.padding(innerPadding) else Modifier
            ) {
                composable(MainTab.HOME.route) {
                    HomePage(runtimeState = runtimeState)
                }
                composable(MainTab.CONFIG.route) {
                    ConfigPage(
                        settings = settings,
                        runtimeState = runtimeState,
                        nodes = nodes,
                        treeRepository = treeRepo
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
