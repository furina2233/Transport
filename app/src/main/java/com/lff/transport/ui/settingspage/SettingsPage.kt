package com.lff.transport.ui.settingspage

import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import android.widget.Toast
import androidx.core.net.toUri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.lff.transport.BuildConfig
import com.lff.transport.core.hotspot.IpConflictChecker
import com.lff.transport.core.log.PortChecker
import com.lff.transport.core.power.BatteryOptimizationHelper
import com.lff.transport.core.root.RootShellHelper
import com.lff.transport.core.server.SmbBinary
import com.lff.transport.core.server.SmbDownloadManager
import com.lff.transport.core.vfs.PathResolver
import com.lff.transport.data.model.AppSettings
import com.lff.transport.data.model.FilenameEncoding
import com.lff.transport.data.model.IdleTimeoutOption
import com.lff.transport.data.model.NetworkMode
import com.lff.transport.data.model.RemoteMountMode
import com.lff.transport.data.model.RootMappingMode
import com.lff.transport.data.model.RootTransportProtocol
import com.lff.transport.data.model.RunMode
import com.lff.transport.data.model.ServiceRuntimeState
import com.lff.transport.data.model.ThemeMode
import com.lff.transport.data.repository.SettingsRepository
import com.lff.transport.service.TransportTileService
import com.lff.transport.ui.configpage.BuiltInDirectoryPickerDialog
import com.lff.transport.ui.configpage.DirectoryPickerMode
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * 设置页：包含运行模式、映射方式、自定义 SMB、自定义端口、传输与安全、连接与保活、外观与通知、运行日志、允许所有分区与关于卡片
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsPage(
    settings: AppSettings,
    runtimeState: ServiceRuntimeState,
    settingsRepository: SettingsRepository,
    onOpenLogPage: () -> Unit,
    onOpenLicensePage: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val windowInfo = LocalWindowInfo.current
    val scope = rememberCoroutineScope()

    // 运行模式卡片草稿状态
    var selectedRunMode by remember(settings.runMode) { mutableStateOf(settings.runMode) }
    var selectedNetworkMode by remember(settings.networkMode) { mutableStateOf(settings.networkMode) }

    // 运行环境检测项实时状态（返回应用或窗口重新获得焦点时自动刷新）
    var isIgnoringBattery by remember {
        mutableStateOf(BatteryOptimizationHelper.isIgnoringBatteryOptimizations(context))
    }
    var hasAllFilesAccess by remember {
        mutableStateOf(BatteryOptimizationHelper.hasAllFilesAccess())
    }
    var isRootGranted by remember {
        mutableStateOf(RootShellHelper.isRootGrantedCached())
    }

    fun refreshRuntimeChecks() {
        isIgnoringBattery = BatteryOptimizationHelper.isIgnoringBatteryOptimizations(context)
        hasAllFilesAccess = BatteryOptimizationHelper.hasAllFilesAccess()
        isRootGranted = RootShellHelper.isRootGrantedCached()
    }

    // 返回应用（ON_START / ON_RESUME）时检测省电策略等权限状态并延迟复检，避免系统异步写入未及时生效
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START || event == Lifecycle.Event.ON_RESUME) {
                refreshRuntimeChecks()
                scope.launch {
                    delay(250L)
                    refreshRuntimeChecks()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // 系统半透明权限弹窗（如忽略电池优化确认框）关闭后窗口重新获焦时同步刷新状态
    LaunchedEffect(windowInfo.isWindowFocused) {
        if (windowInfo.isWindowFocused) {
            refreshRuntimeChecks()
            delay(250L)
            refreshRuntimeChecks()
        }
    }

    // ROOT 映射方式卡片草稿状态
    var selectedRootMapping by remember(settings.rootMappingMode) { mutableStateOf(settings.rootMappingMode) }
    var smbShareName by remember(settings.smbShareName) { mutableStateOf(settings.smbShareName) }
    var smbForward445 by remember(settings.smbForwardPort445) { mutableStateOf(settings.smbForwardPort445) }
    var mdnsHostName by remember(settings.mdnsHostName) { mutableStateOf(settings.mdnsHostName) }
    var mdnsPortText by remember(settings.mdnsPort) { mutableStateOf(settings.mdnsPort.toString()) }
    var mdnsProtocol by remember(settings.mdnsProtocol) { mutableStateOf(settings.mdnsProtocol) }
    var fixedIpText by remember(settings.fixedIpAddress) { mutableStateOf(settings.fixedIpAddress) }
    var wifiFixedIpText by remember(settings.wifiFixedIpAddress) { mutableStateOf(settings.wifiFixedIpAddress) }
    var fixedIpPortText by remember(settings.fixedIpPort) { mutableStateOf(settings.fixedIpPort.toString()) }
    var fixedIpForward21 by remember(settings.fixedIpForwardPort21) { mutableStateOf(settings.fixedIpForwardPort21) }
    var fixedIpProtocol by remember(settings.fixedIpProtocol) { mutableStateOf(settings.fixedIpProtocol) }

    // 常规模式自定义端口草稿状态
    var ftpPortText by remember(settings.ftpPort) { mutableStateOf(settings.ftpPort.toString()) }

    // 远程连接挂载方式草稿状态
    var selectedRemoteMountMode by remember(settings.remoteMountMode) {
        mutableStateOf(settings.remoteMountMode)
    }

    // 账号密码草稿状态
    var usernameText by remember(settings.username) { mutableStateOf(settings.username) }
    var passwordText by remember(settings.password) { mutableStateOf(settings.password) }

    // 弹窗提示状态
    var alertTitle by remember { mutableStateOf<String?>(null) }
    var alertMessage by remember { mutableStateOf("") }
    var isCheckingFixedIp by remember { mutableStateOf(false) }
    var pendingConflictApplyAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var conflictFixedIpAddress by remember { mutableStateOf<String?>(null) }
    var pendingCustomSmbUri by remember { mutableStateOf<Uri?>(null) }
    var showClearSmbDialog by remember { mutableStateOf(false) }
    var isCleaningSmb by remember { mutableStateOf(false) }
    var isImportingCustomSmb by remember { mutableStateOf(false) }
    var isRequestingSmbDownload by remember { mutableStateOf(false) }
    var downloadFailure by remember { mutableStateOf<SmbDownloadManager.Outcome?>(null) }

    // 日志保存目录选择器
    val logDirPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching { context.contentResolver.takePersistableUriPermission(uri, flags) }
            val fullPath = PathResolver.resolveFullPathFromTreeUri(context, uri)
            scope.launch {
                settingsRepository.updateLogSaveLocation(uri.toString(), fullPath)
                Toast.makeText(context, "日志保存位置已更新", Toast.LENGTH_SHORT).show()
            }
        }
    }

    var showSmbFilePicker by remember { mutableStateOf(false) }
    val customSmbPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            pendingCustomSmbUri = uri
        }
    }

    fun selectCustomSmb() {
        if (settings.useSystemPicker || !hasAllFilesAccess) {
            customSmbPicker.launch(arrayOf("*/*"))
        } else {
            showSmbFilePicker = true
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("设置") },
            windowInsets = WindowInsets(0),
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.background
            )
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            item {
                SettingsSection(title = "网络模式") {
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        SegmentedButton(
                            selected = selectedNetworkMode == NetworkMode.HOTSPOT,
                            onClick = { selectedNetworkMode = NetworkMode.HOTSPOT },
                            shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2)
                        ) {
                            Text("热点")
                        }
                        SegmentedButton(
                            selected = selectedNetworkMode == NetworkMode.WIFI,
                            onClick = { selectedNetworkMode = NetworkMode.WIFI },
                            shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2)
                        ) {
                            Text("Wi‑Fi")
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = if (selectedNetworkMode == NetworkMode.HOTSPOT) {
                            "电脑连接手机热点后访问共享服务。"
                        } else {
                            "手机和电脑需连接同一 Wi‑Fi，路由器需允许设备互访。\n开启 VPN 后若无法连接，请在 VPN 中允许局域网访问，或将电脑的局域网 IP 设为直连。"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Button(
                            enabled = selectedNetworkMode != settings.networkMode,
                            onClick = {
                                scope.launch {
                                    settingsRepository.updateNetworkMode(selectedNetworkMode)
                                    val label = if (selectedNetworkMode == NetworkMode.WIFI) "Wi‑Fi 模式" else "热点模式"
                                    Toast.makeText(context, "已应用$label", Toast.LENGTH_SHORT).show()
                                }
                            }
                        ) {
                            Text("应用")
                        }
                    }
                }
            }

            // 1. 运行模式卡片（常规 | ROOT）
            item {
                SettingsSection(title = "运行模式") {
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        SegmentedButton(
                            selected = selectedRunMode == RunMode.NORMAL,
                            onClick = { selectedRunMode = RunMode.NORMAL },
                            shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2)
                        ) {
                            Text("常规")
                        }
                        SegmentedButton(
                            selected = selectedRunMode == RunMode.ROOT,
                            onClick = { selectedRunMode = RunMode.ROOT },
                            shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2)
                        ) {
                            Text("ROOT")
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Text(
                        text = when (selectedRunMode) {
                            RunMode.NORMAL ->
                                "通过 FTP 协议映射共享目录，无需 ROOT 权限，可在 Windows 文件资源管理器中直接输入地址访问。"

                            RunMode.ROOT ->
                                "需要获取 ROOT 权限，支持 mDNS（.local）或固定 IP 地址映射（可选 SMB 或 FTP 协议），并可开启全分区目录映射。"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

                    // 运行环境检测项（状态实时随系统设置更新，满足条件时禁用跳转/授权按钮）
                    SettingsActionRow(
                        title = "后台电源策略",
                        subtitle = if (isIgnoringBattery) {
                            "当前状态：无限制（已忽略电池优化）"
                        } else {
                            "当前状态：受系统省电限制，建议设为无限制以防后台断流"
                        },
                        buttonText = "跳转",
                        buttonEnabled = !isIgnoringBattery,
                        onButtonClick = {
                            val opened = BatteryOptimizationHelper.openBatteryOptimizationSettings(context)
                            if (!opened) {
                                alertTitle = "后台电源策略设置指引"
                                alertMessage = BatteryOptimizationHelper.getBatteryOptimizationGuideText()
                            }
                        }
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    SettingsActionRow(
                        title = "所有文件访问权限",
                        subtitle = if (hasAllFilesAccess) {
                            "当前状态：已授权（可浏览与共享本机存储目录）"
                        } else {
                            "当前状态：未授权，开启后才能访问并共享本地目录"
                        },
                        buttonText = "跳转",
                        buttonEnabled = !hasAllFilesAccess,
                        onButtonClick = {
                            val opened = BatteryOptimizationHelper.openAllFilesAccessSettings(context)
                            if (!opened) {
                                alertTitle = "所有文件访问权限设置指引"
                                alertMessage = BatteryOptimizationHelper.getAllFilesAccessGuideText()
                            }
                        }
                    )

                    if (selectedRunMode == RunMode.ROOT) {
                        Spacer(modifier = Modifier.height(10.dp))
                        SettingsActionRow(
                            title = "ROOT 权限",
                            subtitle = if (isRootGranted) {
                                "当前状态：已获取 ROOT 权限"
                            } else {
                                "当前状态：未获取或尚未检测 ROOT 权限"
                            },
                            buttonText = "授权",
                            buttonEnabled = !isRootGranted,
                            onButtonClick = {
                                scope.launch {
                                    val granted = RootShellHelper.requestRootAccess()
                                    isRootGranted = granted
                                    if (granted) {
                                        Toast.makeText(context, "已获取 ROOT 权限", Toast.LENGTH_SHORT).show()
                                    } else {
                                        alertTitle = "ROOT 权限指引"
                                        alertMessage = "未能获取到设备的 ROOT 权限，请在 ROOT 管理器中授予 Transport 超级用户权限后重试。"
                                    }
                                }
                            }
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Button(
                            enabled = selectedRunMode != settings.runMode,
                            onClick = {
                                scope.launch {
                                    settingsRepository.updateRunMode(selectedRunMode)
                                    val modeLabel = when (selectedRunMode) {
                                        RunMode.NORMAL -> "常规模式"
                                        RunMode.ROOT -> "ROOT 模式"
                                    }
                                    Toast.makeText(context, "已应用$modeLabel", Toast.LENGTH_SHORT).show()
                                }
                            }
                        ) {
                            Text("应用")
                        }
                    }
                }
            }

            // 2. 映射方式卡片（ROOT 模式生效，支持 mDNS 与固定 IP）
            item {
                SettingsSection(title = "映射方式") {
                    Text(
                        text = "此配置仅在 ROOT 模式运行时生效，可在常规模式下提前保存。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    val options = listOf(
                        RootMappingMode.MDNS to "mDNS",
                        RootMappingMode.FIXED_IP to "固定IP"
                    )
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        options.forEachIndexed { index, (mode, label) ->
                            SegmentedButton(
                                selected = selectedRootMapping == mode,
                                onClick = { selectedRootMapping = mode },
                                shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size)
                            ) {
                                Text(label)
                            }
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

                    // 简要说明当前所选映射方式的后台耗电速度与文件传输效率
                    val mappingSummary = when (selectedRootMapping) {
                        RootMappingMode.MDNS -> if (mdnsProtocol == RootTransportProtocol.SMB) {
                            "后台耗电：较高（需长期持有组播锁响应 .local 解析，无线模块唤醒更频繁）；传输效率：极高（SMB 协议支持直接打开与编辑文件）。"
                        } else {
                            "后台耗电：较高（需长期持有组播锁响应 .local 解析，无线模块唤醒更频繁）；传输效率：高（FTP 顺序传输稳定流畅）。"
                        }

                        RootMappingMode.FIXED_IP -> if (fixedIpProtocol == RootTransportProtocol.SMB) {
                            "后台耗电：较低（固定 IP 仅在启停时配置一次，运行期无额外轮询）；传输效率：极高（SMB 协议支持直接打开与编辑文件）。"
                        } else {
                            "后台耗电：极低（固定 IP 仅在启停时配置一次，空载几乎无额外占用）；传输效率：高（FTP 直读通道开销低）。"
                        }
                    }
                    Text(
                        text = mappingSummary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    val networkMappingHint = when (selectedNetworkMode) {
                        NetworkMode.HOTSPOT -> when (selectedRootMapping) {
                            RootMappingMode.MDNS -> "电脑连接手机热点后，可通过 .local 域名访问。"
                            RootMappingMode.FIXED_IP -> "电脑连接手机热点后，可通过设置的固定 IP 访问。"
                        }
                        NetworkMode.WIFI -> when (selectedRootMapping) {
                            RootMappingMode.MDNS -> "手机和电脑连接同一 Wi‑Fi 后，可通过 .local 域名访问。若域名无法解析，请使用首页显示的 IP 地址。"
                            RootMappingMode.FIXED_IP -> "请选择与手机当前 Wi‑Fi 地址同网段的空闲 IP，优先使用路由器 DHCP 地址池以外的地址，减少地址冲突。"
                        }
                    }
                    Text(
                        text = networkMappingHint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(12.dp))

                    when (selectedRootMapping) {
                        RootMappingMode.MDNS -> {
                            Text(
                                text = "传输协议",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                                RootTransportProtocol.entries.forEachIndexed { idx, proto ->
                                    SegmentedButton(
                                        selected = mdnsProtocol == proto,
                                        onClick = { mdnsProtocol = proto },
                                        shape = SegmentedButtonDefaults.itemShape(
                                            index = idx,
                                            count = RootTransportProtocol.entries.size
                                        )
                                    ) {
                                        Text(proto.label)
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.height(10.dp))
                            OutlinedTextField(
                                value = mdnsHostName,
                                onValueChange = { mdnsHostName = it },
                                label = { Text("主机名（将解析为 主机名.local）") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            if (mdnsProtocol == RootTransportProtocol.SMB) {
                                Spacer(modifier = Modifier.height(10.dp))
                                OutlinedTextField(
                                    value = smbShareName,
                                    onValueChange = { smbShareName = it },
                                    label = { Text("SMB 共享名称") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Spacer(modifier = Modifier.height(10.dp))
                                SwitchRow(
                                    title = "启用 445 端口转发",
                                    subtitle = "开启后 Windows 资源管理器可直接通过 \\\\主机名.local\\共享名 访问",
                                    checked = smbForward445,
                                    onCheckedChange = { smbForward445 = it }
                                )
                            } else {
                                Spacer(modifier = Modifier.height(10.dp))
                                OutlinedTextField(
                                    value = mdnsPortText,
                                    onValueChange = { mdnsPortText = it.filter(Char::isDigit) },
                                    label = { Text("服务端口（1024–65535）") },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }

                        RootMappingMode.FIXED_IP -> {
                            Text(
                                text = "传输协议",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                                RootTransportProtocol.entries.forEachIndexed { idx, proto ->
                                    SegmentedButton(
                                        selected = fixedIpProtocol == proto,
                                        onClick = { fixedIpProtocol = proto },
                                        shape = SegmentedButtonDefaults.itemShape(
                                            index = idx,
                                            count = RootTransportProtocol.entries.size
                                        )
                                    ) {
                                        Text(proto.label)
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.height(10.dp))
                            OutlinedTextField(
                                value = if (selectedNetworkMode == NetworkMode.WIFI) wifiFixedIpText else fixedIpText,
                                onValueChange = {
                                    if (selectedNetworkMode == NetworkMode.WIFI) wifiFixedIpText = it else fixedIpText = it
                                },
                                label = { Text(if (selectedNetworkMode == NetworkMode.WIFI) "固定 Wi‑Fi IP 地址" else "固定热点 IP 地址") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            if (fixedIpProtocol == RootTransportProtocol.SMB) {
                                Spacer(modifier = Modifier.height(10.dp))
                                OutlinedTextField(
                                    value = smbShareName,
                                    onValueChange = { smbShareName = it },
                                    label = { Text("SMB 共享名称") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Spacer(modifier = Modifier.height(10.dp))
                                SwitchRow(
                                    title = "启用 445 端口转发",
                                    subtitle = "开启后 Windows 资源管理器可直接通过 \\\\固定IP\\共享名 访问",
                                    checked = smbForward445,
                                    onCheckedChange = { smbForward445 = it }
                                )
                            } else {
                                Spacer(modifier = Modifier.height(10.dp))
                                OutlinedTextField(
                                    value = fixedIpPortText,
                                    onValueChange = { fixedIpPortText = it.filter(Char::isDigit) },
                                    label = { Text("服务端口（1024–65535）") },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Spacer(modifier = Modifier.height(10.dp))
                                SwitchRow(
                                    title = "转发默认 21 端口",
                                    subtitle = "开启后可直接输入 ftp://固定IP 访问，无需附加端口号",
                                    checked = fixedIpForward21,
                                    onCheckedChange = { fixedIpForward21 = it }
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    val fixedIpChanged = if (selectedNetworkMode == NetworkMode.WIFI) {
                        wifiFixedIpText.trim() != settings.wifiFixedIpAddress
                    } else {
                        fixedIpText.trim() != settings.fixedIpAddress
                    }
                    val hasRootMappingChanges = selectedRootMapping != settings.rootMappingMode ||
                        when (selectedRootMapping) {
                            RootMappingMode.MDNS ->
                                mdnsProtocol != settings.mdnsProtocol ||
                                    mdnsHostName.trim() != settings.mdnsHostName ||
                                    if (mdnsProtocol == RootTransportProtocol.SMB) {
                                        smbShareName.trim() != settings.smbShareName ||
                                            smbForward445 != settings.smbForwardPort445
                                    } else {
                                        mdnsPortText.toIntOrNull() != settings.mdnsPort
                                    }

                            RootMappingMode.FIXED_IP ->
                                fixedIpProtocol != settings.fixedIpProtocol ||
                                    fixedIpChanged ||
                                    if (fixedIpProtocol == RootTransportProtocol.SMB) {
                                        smbShareName.trim() != settings.smbShareName ||
                                            smbForward445 != settings.smbForwardPort445
                                    } else {
                                        fixedIpPortText.toIntOrNull() != settings.fixedIpPort ||
                                            fixedIpForward21 != settings.fixedIpForwardPort21
                                    }
                        }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Button(
                            enabled = hasRootMappingChanges && !isCheckingFixedIp,
                            onClick = {
                                val mPort = mdnsPortText.toIntOrNull()
                                val fPort = fixedIpPortText.toIntOrNull()
                                val trimmedFixedIp = if (selectedNetworkMode == NetworkMode.WIFI) {
                                    wifiFixedIpText.trim()
                                } else {
                                    fixedIpText.trim()
                                }
                                if (selectedRootMapping == RootMappingMode.MDNS && mdnsProtocol == RootTransportProtocol.FTP && (mPort == null || mPort !in 1024..65535)) {
                                    Toast.makeText(context, "mDNS 端口需在 1024–65535 之间", Toast.LENGTH_SHORT).show()
                                    return@Button
                                }
                                if (selectedRootMapping == RootMappingMode.FIXED_IP) {
                                    val parts = trimmedFixedIp.split(".")
                                    if (parts.size != 4 || parts.any { it.toIntOrNull() !in 0..255 }) {
                                        Toast.makeText(context, "请输入合法的 IPv4 地址", Toast.LENGTH_SHORT).show()
                                        return@Button
                                    }
                                    if (fixedIpProtocol == RootTransportProtocol.FTP && (fPort == null || fPort !in 1024..65535)) {
                                        Toast.makeText(context, "服务端口需在 1024–65535 之间", Toast.LENGTH_SHORT).show()
                                        return@Button
                                    }
                                }

                                val commitMappingConfig: () -> Unit = {
                                    scope.launch {
                                        settingsRepository.updateRootMappingConfig(
                                            mode = selectedRootMapping,
                                            smbShareName = smbShareName.trim(),
                                            smbForwardPort445 = smbForward445,
                                            mdnsHostName = mdnsHostName.trim(),
                                            mdnsPort = mPort ?: settings.mdnsPort,
                                            mdnsProtocol = mdnsProtocol,
                                            fixedIpAddress = if (selectedRootMapping == RootMappingMode.FIXED_IP && selectedNetworkMode == NetworkMode.HOTSPOT)
                                                trimmedFixedIp else settings.fixedIpAddress,
                                            wifiFixedIpAddress = if (selectedRootMapping == RootMappingMode.FIXED_IP && selectedNetworkMode == NetworkMode.WIFI)
                                                trimmedFixedIp else settings.wifiFixedIpAddress,
                                            fixedIpPort = fPort ?: settings.fixedIpPort,
                                            fixedIpForwardPort21 = fixedIpForward21,
                                            fixedIpProtocol = fixedIpProtocol
                                        )
                                        Toast.makeText(context, "映射方式已应用", Toast.LENGTH_SHORT).show()
                                    }
                                }

                                if (settings.runMode == RunMode.ROOT && settings.networkMode == NetworkMode.HOTSPOT &&
                                    selectedRootMapping == RootMappingMode.FIXED_IP && selectedNetworkMode == NetworkMode.HOTSPOT
                                ) {
                                    scope.launch {
                                        isCheckingFixedIp = true
                                        val inUse = try {
                                            IpConflictChecker.isIpInUseByOtherDevice(trimmedFixedIp)
                                        } finally {
                                            isCheckingFixedIp = false
                                        }
                                        if (inUse) {
                                            conflictFixedIpAddress = trimmedFixedIp
                                            pendingConflictApplyAction = commitMappingConfig
                                        } else {
                                            commitMappingConfig()
                                        }
                                    }
                                } else {
                                    commitMappingConfig()
                                }
                            }
                        ) {
                            Text(if (isCheckingFixedIp) "检测中..." else "应用")
                        }
                    }
                }
                }

            item {
                SettingsSection(title = "自定义 smbd") {
                    val hasFile = settings.customSmbHash.isNotBlank()
                    val canEdit = !isImportingCustomSmb && !isCleaningSmb
                    Text(
                        text = if (!hasFile) {
                            "尚未导入自定义文件。"
                        } else {
                            "已导入自定义文件（SHA-256 ${settings.customSmbHash}）"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = if (settings.usesSmb && settings.useCustomSmb) {
                            "SMB 服务将使用自定义文件，启动失败时不会回退到内嵌版本。"
                        } else if (settings.usesSmb) {
                            "启用后，ROOT 模式下的 SMB 服务将使用自定义文件。"
                        } else {
                            "仅在 ROOT 模式且映射协议为 SMB 时使用此文件。"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    SwitchRow(
                        title = "使用自定义文件",
                        subtitle = if (!hasFile) {
                            "请先添加 smbd 文件，导入后会自动启用。"
                        } else {
                            "关闭后保留已导入文件，可随时重新启用。"
                        },
                        checked = settings.useCustomSmb,
                        enabled = hasFile && canEdit,
                        onCheckedChange = { enabled ->
                            scope.launch {
                                settingsRepository.updateCustomSmb(enabled, settings.customSmbHash)
                            }
                        }
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)
                    ) {
                        FilledTonalButton(enabled = canEdit, onClick = { selectCustomSmb() }) {
                            Text(if (hasFile) "更换文件" else "添加文件")
                        }
                        if (hasFile) {
                            FilledTonalButton(enabled = canEdit, onClick = { showClearSmbDialog = true }) {
                                Text("清理文件", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                    HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp))
                    SettingsActionRow(
                        title = "下载适合我设备的smbd",
                        subtitle = if (isRequestingSmbDownload) "正在检查设备架构…" else "根据设备架构匹配版本，通过系统下载器下载。",
                        buttonText = "下载",
                        buttonEnabled = canEdit && !isRequestingSmbDownload,
                        onButtonClick = {
                            scope.launch {
                                isRequestingSmbDownload = true
                                try {
                                    val outcome = SmbDownloadManager.downloadForDevice(context)
                                    if (outcome.manualUrl != null) {
                                        downloadFailure = outcome
                                    } else {
                                        alertTitle = outcome.title
                                        alertMessage = outcome.message
                                    }
                                } finally {
                                    isRequestingSmbDownload = false
                                }
                            }
                        }
                    )
                }
            }

            // 3. 远程连接卡片（位于映射方式下方，提供 SAF 与 FUSE 两种挂载方式）
            item {
                SettingsSection(title = "远程连接") {
                    Text(
                        text = "挂载方式",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        RemoteMountMode.entries.forEachIndexed { idx, mode ->
                            SegmentedButton(
                                selected = selectedRemoteMountMode == mode,
                                onClick = { selectedRemoteMountMode = mode },
                                shape = SegmentedButtonDefaults.itemShape(
                                    index = idx,
                                    count = RemoteMountMode.entries.size
                                )
                            ) {
                                Text(mode.label)
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Text(
                        text = when (selectedRemoteMountMode) {
                            RemoteMountMode.SAF ->
                                "通过 Android 系统存储访问框架（DocumentsProvider）挂载远端文件夹，无需 ROOT 权限，兼容系统文件选择器与支持 SAF 的应用。"

                            RemoteMountMode.FUSE -> if (settings.runMode == RunMode.ROOT) {
                                "在 ROOT 模式下通过 FUSE 用户态文件系统挂载到指定本地路径（需设备具备 rclone/fusermount 环境，且可能受 SELinux 或命名空间限制）。"
                            } else {
                                "通过 FUSE 用户态文件系统挂载到指定本地路径（需要 ROOT 模式，当前常规模式不可用）。"
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Spacer(modifier = Modifier.height(14.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Button(
                            enabled = selectedRemoteMountMode != settings.remoteMountMode,
                            onClick = {
                                scope.launch {
                                    settingsRepository.updateRemoteMountMode(selectedRemoteMountMode)
                                    Toast.makeText(
                                        context,
                                        "远程挂载方式已设为 ${selectedRemoteMountMode.label}",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        ) {
                            Text("应用")
                        }
                    }
                }
            }

            // 4. 自定义端口卡片（常规模式生效）
            item {
                SettingsSection(title = "自定义端口") {
                    Text(
                        text = "此端口用于常规模式的 FTP 服务，ROOT 模式端口在映射方式中设置。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = ftpPortText,
                        onValueChange = { ftpPortText = it.filter(Char::isDigit) },
                        label = { Text("FTP 监听端口（1024–65535）") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Button(
                            enabled = ftpPortText.isNotBlank() && ftpPortText.toIntOrNull() != settings.ftpPort,
                            onClick = {
                                val port = ftpPortText.toIntOrNull()
                                if (port == null) {
                                    Toast.makeText(context, "请输入有效的端口号", Toast.LENGTH_SHORT).show()
                                    return@Button
                                }
                                scope.launch {
                                    val activeSelfPort = if (runtimeState.isRunning) runtimeState.activePort else -1
                                    PortChecker.checkPortAvailable(port, activeSelfPort)
                                        .onSuccess {
                                            settingsRepository.updateFtpPort(port)
                                            Toast.makeText(context, "端口 $port 可用并已应用", Toast.LENGTH_SHORT).show()
                                        }
                                        .onFailure { err ->
                                            alertTitle = "端口不可用"
                                            alertMessage = err.message ?: "端口 $port 无法使用，请更换其他端口。"
                                        }
                                }
                            }
                        ) {
                            Text("应用")
                        }
                    }
                }
                }

            // 4. 传输与安全卡片
            item {
                SettingsSection(title = "传输与安全") {
                    SwitchRow(
                        title = "只读模式",
                        subtitle = "开启后电脑端仅可浏览与下载，禁止写入、修改或删除文件",
                        checked = settings.readOnly,
                        onCheckedChange = { enabled ->
                            scope.launch { settingsRepository.updateReadOnly(enabled) }
                        }
                    )

                    HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp))

                    SwitchRow(
                        title = "匿名访问",
                        subtitle = "Windows 资源管理器支持直接匿名访问 FTP；使用 SMB 时建议关闭匿名并设置账号密码",
                        checked = settings.allowAnonymous,
                        onCheckedChange = { enabled ->
                            scope.launch {
                                settingsRepository.updateAuth(enabled, settings.username, settings.password)
                            }
                        }
                    )

                    if (!settings.allowAnonymous) {
                        Spacer(modifier = Modifier.height(10.dp))
                        OutlinedTextField(
                            value = usernameText,
                            onValueChange = { usernameText = it },
                            label = { Text("用户名") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(
                            value = passwordText,
                            onValueChange = { passwordText = it },
                            label = { Text("密码") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            TextButton(
                                enabled = usernameText.trim() != settings.username || passwordText != settings.password,
                                onClick = {
                                    scope.launch {
                                        settingsRepository.updateAuth(
                                            allowAnonymous = false,
                                            username = usernameText.trim(),
                                            password = passwordText
                                        )
                                        Toast.makeText(context, "访问账号已保存", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            ) {
                                Text("保存账号")
                            }
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp))

                    Text(
                        text = "文件名编码兼容",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        FilenameEncoding.entries.forEachIndexed { idx, encoding ->
                            SegmentedButton(
                                selected = settings.filenameEncoding == encoding,
                                onClick = {
                                    scope.launch { settingsRepository.updateFilenameEncoding(encoding) }
                                },
                                shape = SegmentedButtonDefaults.itemShape(
                                    index = idx,
                                    count = FilenameEncoding.entries.size
                                )
                            ) {
                                Text(encoding.label)
                            }
                        }
                    }
                }
            }

            // 5. 连接与保活卡片
            item {
                SettingsSection(title = "连接与保活") {
                    SwitchRow(
                        title = "息屏防断流",
                        subtitle = "服务运行期间保持无线网络与轻量唤醒锁，减少息屏断连",
                        checked = settings.keepAliveOnScreenOff,
                        onCheckedChange = { enabled ->
                            scope.launch { settingsRepository.updateKeepAliveOnScreenOff(enabled) }
                        }
                    )

                    HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp))

                    SwitchRow(
                        title = "无设备连接热点时自动暂停",
                        subtitle = when {
                            settings.networkMode == NetworkMode.WIFI ->
                                "仅 ROOT 热点模式生效。Wi‑Fi 模式不会按热点连接设备数自动暂停服务。"
                            settings.runMode == RunMode.ROOT ->
                                "仅 ROOT 热点模式生效。无设备连接热点时自动暂停，有电脑连接时自动恢复。"
                            else ->
                                "仅 ROOT 热点模式生效，可提前开启。无设备连接热点时自动暂停，有电脑连接时自动恢复。"
                        },
                        checked = settings.autoPauseWhenNoHotspotClients,
                        onCheckedChange = { enabled ->
                            scope.launch { settingsRepository.updateAutoPauseWhenNoHotspotClients(enabled) }
                        }
                    )

                    HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp))

                    Text(
                        text = "空闲自动停止",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        IdleTimeoutOption.entries.forEach { option ->
                            FilterChip(
                                selected = settings.idleTimeoutMinutes == option.minutes,
                                onClick = {
                                    scope.launch { settingsRepository.updateIdleTimeoutMinutes(option.minutes) }
                                },
                                label = { Text(option.label) }
                            )
                        }
                    }
                }
            }

            // 6. 外观与通知卡片
            item {
                SettingsSection(title = "外观与通知") {
                    Text(
                        text = "主题模式",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        ThemeMode.entries.forEachIndexed { idx, mode ->
                            SegmentedButton(
                                selected = settings.themeMode == mode,
                                onClick = {
                                    scope.launch { settingsRepository.updateThemeMode(mode) }
                                },
                                shape = SegmentedButtonDefaults.itemShape(
                                    index = idx,
                                    count = ThemeMode.entries.size
                                )
                            ) {
                                Text(mode.label)
                            }
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp))

                    SwitchRow(
                        title = "通知栏快捷操作",
                        subtitle = "在常驻通知中提供一键复制映射地址与停止服务按钮",
                        checked = settings.showNotificationActions,
                        onCheckedChange = { enabled ->
                            scope.launch { settingsRepository.updateShowNotificationActions(enabled) }
                        }
                    )

                    HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { TransportTileService.requestAddTile(context) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "控制中心快捷开关",
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "将 Transport 快捷按钮添加到系统控制中心，下拉一键启停服务",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = "添加到控制中心",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // 7. 运行日志卡片
            item {
                SettingsSection(title = "运行日志") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onOpenLogPage)
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "查看运行日志",
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "查看服务启停、网络状态及连接日志，支持右上角保存",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { logDirPicker.launch(null) }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "日志保存位置",
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = settings.logSaveDisplayPath.ifBlank { "默认（应用文档目录/logs）" },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // 8. 文件选择器卡片
            item {
                SettingsSection(title = "文件选择器") {
                    SwitchRow(
                        title = "使用系统选择器",
                        subtitle = "添加映射文件夹或选择自定义 smbd 时，开启后使用系统选择器，关闭后优先使用内置选择器。",
                        checked = settings.useSystemPicker,
                        onCheckedChange = { enabled ->
                            scope.launch { settingsRepository.updateUseSystemPicker(enabled) }
                        }
                    )
                }
            }

            // 9. 允许所有分区卡片（仅 ROOT 模式生效）
            item {
                SettingsSection(title = "允许所有分区") {
                    SwitchRow(
                        title = "允许映射手机中的所有分区",
                        subtitle = "开启后，在 ROOT 模式和具备相应权限时可浏览并映射 /、/system、/data 等分区",
                        checked = settings.allowAllPartitions,
                        onCheckedChange = { checked ->
                            scope.launch { settingsRepository.updateAllowAllPartitions(checked) }
                        }
                    )
                }
            }

            // 9. 关于卡片
            item {
                SettingsSection(title = "关于") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(text = "应用版本", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = BuildConfig.VERSION_NAME,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(text = "构建时间（北京时间）", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = BuildConfig.BUILD_TIME_CST,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onOpenLicensePage)
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "许可证",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "GPL-3.0-only",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = "查看许可证",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                val intent = Intent(
                                    Intent.ACTION_VIEW,
                                    "https://github.com/furina2233/Transport".toUri()
                                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                runCatching { context.startActivity(intent) }.onFailure {
                                    Toast.makeText(context, "未找到可用的浏览器应用", Toast.LENGTH_SHORT).show()
                                }
                            }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "前往仓库",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "GitHub",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = "前往仓库",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(12.dp)) }
        }
    }

    alertTitle?.let { title ->
        AlertDialog(
            onDismissRequest = { alertTitle = null },
            title = { Text(title) },
            text = { Text(alertMessage) },
            confirmButton = {
                TextButton(onClick = { alertTitle = null }) {
                    Text("确定")
                }
            }
        )
    }

    downloadFailure?.let { failure ->
        val url = requireNotNull(failure.manualUrl)
        AlertDialog(
            onDismissRequest = { downloadFailure = null },
            title = { Text(failure.title) },
            text = {
                Column {
                    Text(failure.message)
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = url,
                        onValueChange = {},
                        readOnly = true,
                        singleLine = false,
                        minLines = 2,
                        maxLines = 3,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    context.getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText("smbd 下载链接", url))
                    Toast.makeText(context, "下载链接已复制", Toast.LENGTH_SHORT).show()
                }) { Text("复制链接") }
            },
            dismissButton = {
                TextButton(onClick = { downloadFailure = null }) { Text("取消") }
            }
        )
    }

    conflictFixedIpAddress?.let { conflictIp ->
        AlertDialog(
            onDismissRequest = {
                conflictFixedIpAddress = null
                pendingConflictApplyAction = null
            },
            title = { Text("固定 IP 已被占用") },
            text = {
                Text("检测到局域网内已有其他设备正在使用 $conflictIp，继续应用可能导致网络冲突或无法访问，建议更换其他 IP 地址。")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val action = pendingConflictApplyAction
                        conflictFixedIpAddress = null
                        pendingConflictApplyAction = null
                        action?.invoke()
                    }
                ) {
                    Text("仍要应用")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        conflictFixedIpAddress = null
                        pendingConflictApplyAction = null
                    }
                ) {
                    Text("取消")
                }
            }
        )
    }

    if (showClearSmbDialog) {
        AlertDialog(
            onDismissRequest = { if (!isCleaningSmb) showClearSmbDialog = false },
            title = { Text("清理自定义 smbd 文件？") },
            text = {
                val running = settings.useCustomSmb && settings.usesSmb && runtimeState.isRunning
                Text(
                    "将删除应用内的 smbd 副本并关闭自定义文件开关。原始文件会保留。" +
                        if (running) "当前 SMB 连接将断开，服务会尝试使用内嵌版本重启。内嵌版本仅支持 arm64-v8a。" else ""
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !isCleaningSmb,
                    onClick = {
                        isCleaningSmb = true
                        scope.launch {
                            try {
                                // 确认后即使离开设置页，也要完成文件和偏好清理。
                                withContext(NonCancellable) {
                                    SmbBinary.removeFile(context, settings.customSmbHash)
                                    settingsRepository.updateCustomSmb(enabled = false, hash = "")
                                }
                                Toast.makeText(context, "已清理自定义 smbd 文件", Toast.LENGTH_SHORT).show()
                            } catch (exception: kotlinx.coroutines.CancellationException) {
                                throw exception
                            } catch (exception: Exception) {
                                alertTitle = "清理失败"
                                alertMessage = exception.message ?: "请重试。"
                            } finally {
                                showClearSmbDialog = false
                                isCleaningSmb = false
                            }
                        }
                    }
                ) {
                    Text(if (isCleaningSmb) "正在清理…" else "确认清理", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(enabled = !isCleaningSmb, onClick = { showClearSmbDialog = false }) {
                    Text("取消")
                }
            }
        )
    }

    if (showSmbFilePicker) {
        BuiltInDirectoryPickerDialog(
            mode = DirectoryPickerMode.SMB_FILE,
            allowAllPartitions = false,
            onDismiss = { showSmbFilePicker = false },
            onConfirmPaths = { paths ->
                showSmbFilePicker = false
                pendingCustomSmbUri = paths.singleOrNull()?.let { File(it).toUri() }
            }
        )
    }

    pendingCustomSmbUri?.let { uri ->
        AlertDialog(
            onDismissRequest = {
                if (!isImportingCustomSmb) pendingCustomSmbUri = null
            },
            title = { Text("确认导入 smbd") },
            text = {
                Text("所选文件将在 ROOT 权限下运行。请仅选择来自可信来源的 smbd 文件。")
            },
            confirmButton = {
                TextButton(
                    enabled = !isImportingCustomSmb,
                    onClick = {
                        scope.launch {
                            isImportingCustomSmb = true
                            try {
                                val newHash = SmbBinary.importFile(context, uri)
                                settingsRepository.updateCustomSmb(enabled = true, hash = newHash)
                                val oldHash = settings.customSmbHash
                                if (oldHash.isNotBlank() && oldHash != newHash) {
                                    runCatching { SmbBinary.removeFile(context, oldHash) }
                                }
                                pendingCustomSmbUri = null
                                Toast.makeText(context, "自定义 smbd 已导入并启用", Toast.LENGTH_SHORT).show()
                            } catch (exception: kotlinx.coroutines.CancellationException) {
                                throw exception
                            } catch (exception: Exception) {
                                pendingCustomSmbUri = null
                                alertTitle = "导入失败"
                                alertMessage = exception.message?.takeIf { it.isNotBlank() }
                                    ?: "无法导入所选文件，请检查文件后重试。"
                            } finally {
                                isImportingCustomSmb = false
                            }
                        }
                    }
                ) {
                    Text(if (isImportingCustomSmb) "正在导入…" else "导入并启用")
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isImportingCustomSmb,
                    onClick = { pendingCustomSmbUri = null }
                ) {
                    Text("取消")
                }
            }
        )
    }
}

@Composable
private fun SettingsSection(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 6.dp, bottom = 8.dp)
        )
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 0.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
            ) {
                content()
            }
        }
    }
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium
            )
            if (subtitle.isNotBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
                disabledUncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
                uncheckedTrackColor = Color.White,
                disabledUncheckedTrackColor = Color.White
            )
        )
    }
}

@Composable
private fun SettingsActionRow(
    title: String,
    subtitle: String,
    buttonText: String,
    buttonEnabled: Boolean,
    onButtonClick: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        FilledTonalButton(
            onClick = onButtonClick,
            enabled = buttonEnabled,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
        ) {
            Text(buttonText)
        }
    }
}
