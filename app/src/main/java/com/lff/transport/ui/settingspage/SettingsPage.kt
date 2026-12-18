package com.lff.transport.ui.settingspage

import android.content.Intent
import android.widget.Toast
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.lff.transport.BuildConfig
import com.lff.transport.core.log.PortChecker
import com.lff.transport.core.power.BatteryOptimizationHelper
import com.lff.transport.core.root.RootShellHelper
import com.lff.transport.core.shizuku.ShizukuHelper
import com.lff.transport.core.vfs.PathResolver
import com.lff.transport.data.model.AppSettings
import com.lff.transport.data.model.FilenameEncoding
import com.lff.transport.data.model.IdleTimeoutOption
import com.lff.transport.data.model.RootMappingMode
import com.lff.transport.data.model.RootTransportProtocol
import com.lff.transport.data.model.RunMode
import com.lff.transport.data.model.ServiceRuntimeState
import com.lff.transport.data.model.ThemeMode
import com.lff.transport.data.repository.SettingsRepository
import kotlinx.coroutines.launch

/**
 * 设置页：包含运行模式、映射方式、自定义端口、传输与安全、连接与保活、外观与通知、运行日志、允许所有分区与关于卡片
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
    val scope = rememberCoroutineScope()

    // 运行模式卡片草稿状态
    var selectedRunMode by remember(settings.runMode) { mutableStateOf(settings.runMode) }

    // 运行环境检测项实时状态（返回页面时自动刷新）
    var isIgnoringBattery by remember {
        mutableStateOf(BatteryOptimizationHelper.isIgnoringBatteryOptimizations(context))
    }
    var hasAllFilesAccess by remember {
        mutableStateOf(BatteryOptimizationHelper.hasAllFilesAccess())
    }
    var isShizukuAvailable by remember {
        mutableStateOf(ShizukuHelper.isServiceAvailable())
    }
    var hasShizukuPermission by remember {
        mutableStateOf(ShizukuHelper.hasPermission())
    }
    var isRootGranted by remember {
        mutableStateOf(RootShellHelper.isRootGrantedCached())
    }

    fun refreshRuntimeChecks() {
        isIgnoringBattery = BatteryOptimizationHelper.isIgnoringBatteryOptimizations(context)
        hasAllFilesAccess = BatteryOptimizationHelper.hasAllFilesAccess()
        isShizukuAvailable = ShizukuHelper.isServiceAvailable()
        hasShizukuPermission = ShizukuHelper.hasPermission()
        if (RootShellHelper.isRootGrantedCached()) {
            isRootGranted = true
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshRuntimeChecks()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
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
    var fixedIpPortText by remember(settings.fixedIpPort) { mutableStateOf(settings.fixedIpPort.toString()) }
    var fixedIpForward21 by remember(settings.fixedIpForwardPort21) { mutableStateOf(settings.fixedIpForwardPort21) }
    var fixedIpProtocol by remember(settings.fixedIpProtocol) { mutableStateOf(settings.fixedIpProtocol) }

    // 常规模式自定义端口草稿状态
    var ftpPortText by remember(settings.ftpPort) { mutableStateOf(settings.ftpPort.toString()) }

    // 账号密码草稿状态
    var usernameText by remember(settings.username) { mutableStateOf(settings.username) }
    var passwordText by remember(settings.password) { mutableStateOf(settings.password) }

    // 弹窗提示状态
    var alertTitle by remember { mutableStateOf<String?>(null) }
    var alertMessage by remember { mutableStateOf("") }

    LaunchedEffect(settings.runMode) {
        selectedRunMode = settings.runMode
    }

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
            // 1. 运行模式卡片（常规 | Shizuku | ROOT）
            item {
                SettingsSection(title = "运行模式") {
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        SegmentedButton(
                            selected = selectedRunMode == RunMode.NORMAL,
                            onClick = { selectedRunMode = RunMode.NORMAL },
                            shape = SegmentedButtonDefaults.itemShape(index = 0, count = 3)
                        ) {
                            Text("常规")
                        }
                        SegmentedButton(
                            selected = selectedRunMode == RunMode.SHIZUKU,
                            onClick = { selectedRunMode = RunMode.SHIZUKU },
                            shape = SegmentedButtonDefaults.itemShape(index = 1, count = 3)
                        ) {
                            Text("Shizuku")
                        }
                        SegmentedButton(
                            selected = selectedRunMode == RunMode.ROOT,
                            onClick = { selectedRunMode = RunMode.ROOT },
                            shape = SegmentedButtonDefaults.itemShape(index = 2, count = 3)
                        ) {
                            Text("ROOT")
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Text(
                        text = when (selectedRunMode) {
                            RunMode.NORMAL ->
                                "通过 FTP 协议映射共享目录，无需 ROOT 权限，可在 Windows 文件资源管理器中直接输入地址访问。"

                            RunMode.SHIZUKU ->
                                "借助 Shizuku（无需 ROOT）获取 ADB 级权限，可浏览并映射 Android/data 与 Android/obb 受限目录，并自动配置省电无限制白名单，通过 FTP 协议共享。"

                            RunMode.ROOT ->
                                "需要获取 ROOT 权限，支持 SMB、mDNS（.local）或固定 IP 地址映射，并可开启全分区目录映射。"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

                    // 运行环境检测项（状态实时随系统设置更新，满足条件时禁用跳转/授权按钮）
                    PermissionCheckRow(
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

                    PermissionCheckRow(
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

                    if (selectedRunMode == RunMode.SHIZUKU) {
                        Spacer(modifier = Modifier.height(10.dp))
                        PermissionCheckRow(
                            title = "Shizuku 授权",
                            subtitle = when {
                                hasShizukuPermission -> "当前状态：已授权（可访问受限目录）"
                                isShizukuAvailable -> "当前状态：Shizuku 服务运行中，尚未授予本应用权限"
                                else -> "当前状态：未检测到运行中的 Shizuku 服务"
                            },
                            buttonText = "授权",
                            buttonEnabled = !hasShizukuPermission,
                            onButtonClick = {
                                scope.launch {
                                    ShizukuHelper.requestPermission()
                                        .onSuccess {
                                            refreshRuntimeChecks()
                                            ShizukuHelper.applySystemExemptions(context)
                                            refreshRuntimeChecks()
                                            Toast.makeText(context, "已获得 Shizuku 授权", Toast.LENGTH_SHORT).show()
                                        }
                                        .onFailure { err ->
                                            refreshRuntimeChecks()
                                            alertTitle = "Shizuku 授权指引"
                                            alertMessage = err.message ?: "请先安装并启动 Shizuku，再点击授权。"
                                        }
                                }
                            }
                        )
                    }

                    if (selectedRunMode == RunMode.ROOT) {
                        Spacer(modifier = Modifier.height(10.dp))
                        PermissionCheckRow(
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
                                        RunMode.SHIZUKU -> "Shizuku 模式"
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

            // 2. 映射方式卡片（仅 ROOT 模式显示）
            if (settings.runMode == RunMode.ROOT) {
                item {
                    SettingsSection(title = "映射方式") {
                        val options = listOf(
                            RootMappingMode.SMB to "SMB",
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
                            RootMappingMode.SMB ->
                                "后台耗电：较低（原生服务空载占用低，含少量会话保活）；传输效率：极高（绕过 FUSE 直读底层存储，支持直接打开与编辑文件）。"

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
                        Spacer(modifier = Modifier.height(12.dp))

                        when (selectedRootMapping) {
                            RootMappingMode.SMB -> {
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
                                    subtitle = "开启后 Windows 资源管理器可直接通过 \\\\IP\\共享名 访问",
                                    checked = smbForward445,
                                    onCheckedChange = { smbForward445 = it }
                                )
                            }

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
                                if (mdnsProtocol == RootTransportProtocol.FTP) {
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
                                    value = fixedIpText,
                                    onValueChange = { fixedIpText = it },
                                    label = { Text("固定热点 IP 地址") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                if (fixedIpProtocol == RootTransportProtocol.FTP) {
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

                        val hasRootMappingChanges = selectedRootMapping != settings.rootMappingMode ||
                            when (selectedRootMapping) {
                                RootMappingMode.SMB ->
                                    smbShareName.trim() != settings.smbShareName ||
                                        smbForward445 != settings.smbForwardPort445

                                RootMappingMode.MDNS ->
                                    mdnsProtocol != settings.mdnsProtocol ||
                                        mdnsHostName.trim() != settings.mdnsHostName ||
                                        (mdnsProtocol == RootTransportProtocol.FTP &&
                                            mdnsPortText.toIntOrNull() != settings.mdnsPort)

                                RootMappingMode.FIXED_IP ->
                                    fixedIpProtocol != settings.fixedIpProtocol ||
                                        fixedIpText.trim() != settings.fixedIpAddress ||
                                        (fixedIpProtocol == RootTransportProtocol.FTP &&
                                            (fixedIpPortText.toIntOrNull() != settings.fixedIpPort ||
                                                fixedIpForward21 != settings.fixedIpForwardPort21))
                            }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Button(
                                enabled = hasRootMappingChanges,
                                onClick = {
                                    val mPort = mdnsPortText.toIntOrNull()
                                    val fPort = fixedIpPortText.toIntOrNull()
                                    if (selectedRootMapping == RootMappingMode.MDNS && mdnsProtocol == RootTransportProtocol.FTP && (mPort == null || mPort !in 1024..65535)) {
                                        Toast.makeText(context, "mDNS 端口需在 1024–65535 之间", Toast.LENGTH_SHORT).show()
                                        return@Button
                                    }
                                    if (selectedRootMapping == RootMappingMode.FIXED_IP) {
                                        val parts = fixedIpText.trim().split(".")
                                        if (parts.size != 4 || parts.any { it.toIntOrNull() !in 0..255 }) {
                                            Toast.makeText(context, "请输入合法的 IPv4 地址", Toast.LENGTH_SHORT).show()
                                            return@Button
                                        }
                                        if (fixedIpProtocol == RootTransportProtocol.FTP && (fPort == null || fPort !in 1024..65535)) {
                                            Toast.makeText(context, "服务端口需在 1024–65535 之间", Toast.LENGTH_SHORT).show()
                                            return@Button
                                        }
                                    }
                                    scope.launch {
                                        settingsRepository.updateRootMappingConfig(
                                            mode = selectedRootMapping,
                                            smbShareName = smbShareName.trim(),
                                            smbForwardPort445 = smbForward445,
                                            mdnsHostName = mdnsHostName.trim(),
                                            mdnsPort = mPort ?: settings.mdnsPort,
                                            mdnsProtocol = mdnsProtocol,
                                            fixedIpAddress = fixedIpText.trim(),
                                            fixedIpPort = fPort ?: settings.fixedIpPort,
                                            fixedIpForwardPort21 = fixedIpForward21,
                                            fixedIpProtocol = fixedIpProtocol
                                        )
                                        Toast.makeText(context, "映射方式已应用", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            ) {
                                Text("应用")
                            }
                        }
                    }
                }
            }

            // 3. 自定义端口卡片（常规与 Shizuku 模式）
            if (settings.runMode == RunMode.NORMAL || settings.runMode == RunMode.SHIZUKU) {
                item {
                    SettingsSection(title = "自定义端口") {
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
                                settingsRepository.updateAuth(enabled, usernameText, passwordText)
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
                                text = "查看服务启停、热点状态及连接日志，支持右上角保存",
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
                        subtitle = "开启后添加映射文件夹时调用系统自带选择器；关闭时使用内置多选目录浏览器",
                        checked = settings.useSystemPicker,
                        onCheckedChange = { enabled ->
                            scope.launch { settingsRepository.updateUseSystemPicker(enabled) }
                        }
                    )
                }
            }

            // 9. 允许所有分区卡片（位于关于卡片之前，常规模式禁用）
            item {
                val enabled = settings.runMode == RunMode.ROOT
                SettingsSection(
                    title = "允许所有分区",
                    modifier = Modifier.alpha(if (enabled) 1f else 0.5f)
                ) {
                    SwitchRow(
                        title = "允许映射手机中的所有分区",
                        subtitle = if (enabled) {
                            "开启后可在配置页浏览并映射 /、/system、/data 等全部分区"
                        } else {
                            "该功能需要 ROOT 权限，当前常规模式下已禁用"
                        },
                        checked = enabled && settings.allowAllPartitions,
                        enabled = enabled,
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
            onCheckedChange = onCheckedChange
        )
    }
}

@Composable
private fun PermissionCheckRow(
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
