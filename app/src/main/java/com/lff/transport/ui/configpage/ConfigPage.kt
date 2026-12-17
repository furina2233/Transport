package com.lff.transport.ui.configpage

import android.content.Intent
import android.os.Environment
import android.os.FileObserver
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.DriveFolderUpload
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderShared
import androidx.compose.material.icons.rounded.FolderSpecial
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.lff.transport.core.hotspot.HotspotMonitor
import com.lff.transport.core.power.BatteryOptimizationHelper
import com.lff.transport.core.root.RootShellHelper
import com.lff.transport.core.vfs.PathResolver
import com.lff.transport.core.vfs.QuickAccessHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import com.lff.transport.data.model.AppSettings
import com.lff.transport.data.model.RootMappingMode
import com.lff.transport.data.model.RunMode
import com.lff.transport.data.model.ServiceRuntimeState
import com.lff.transport.data.model.VirtualNode
import com.lff.transport.data.model.VirtualNodeType
import com.lff.transport.data.repository.VirtualTreeRepository
import kotlinx.coroutines.launch

/**
 * 配置页：管理虚拟目录树与映射的手机真实文件夹
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConfigPage(
    settings: AppSettings,
    runtimeState: ServiceRuntimeState,
    nodes: List<VirtualNode>,
    treeRepository: VirtualTreeRepository,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    // 当前所在虚拟目录 ID（null 表示根目录）
    var currentDirId by remember { mutableStateOf<String?>(null) }
    // 仅在前台时定时刷新热点 IP，供顶部路径栏实时更新
    var foregroundHotspotIp by remember { mutableStateOf("") }
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                foregroundHotspotIp = withContext(Dispatchers.IO) {
                    HotspotMonitor.getHotspotInfo(context).ipAddress
                }
                delay(2000L)
            }
        }
    }
    var showAddMenu by remember { mutableStateOf(false) }
    var showNewFolderDialog by remember { mutableStateOf(false) }
    var newFolderName by remember { mutableStateOf("") }
    var renamingNode by remember { mutableStateOf<VirtualNode?>(null) }
    var renameText by remember { mutableStateOf("") }
    var showBuiltInPickerDialog by remember { mutableStateOf(false) }

    val nodeById = remember(nodes) { nodes.associateBy { it.id } }

    // 若当前目录被删除则自动回到根目录
    LaunchedEffect(nodes, currentDirId) {
        if (currentDirId != null && currentDirId !in nodeById) {
            currentDirId = null
        }
    }

    // 系统文件夹选择器（SAF）
    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching { context.contentResolver.takePersistableUriPermission(uri, flags) }
            val resolvedPath = PathResolver.resolveFullPathFromTreeUri(context, uri)
            val displayName = PathResolver.resolveFolderDisplayName(context, uri, resolvedPath)
            scope.launch {
                treeRepository.addMappedFolder(
                    parentId = currentDirId,
                    name = displayName,
                    treeUri = uri.toString(),
                    realPath = resolvedPath
                ).onFailure {
                    Toast.makeText(context, it.message ?: "添加失败", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    // 构造当前虚拟路径片段
    val currentVirtualPath = remember(currentDirId, nodeById) {
        val parts = mutableListOf<String>()
        var cur = currentDirId?.let { nodeById[it] }
        while (cur != null) {
            parts += cur.name
            cur = cur.parentId?.let { nodeById[it] }
        }
        if (parts.isEmpty()) "/" else "/" + parts.asReversed().joinToString("/")
    }

    // 构造顶部路径栏的“映射到的ip地址:端口号”前缀
    val addressPrefix = remember(runtimeState, settings, foregroundHotspotIp) {
        if (runtimeState.isRunning && runtimeState.mappingAddress.isNotBlank()) {
            runtimeState.mappingAddress
                .removePrefix("ftp://")
                .removePrefix("\\\\")
                .trimEnd('/')
        } else {
            val ip = foregroundHotspotIp.ifBlank {
                if (settings.runMode == RunMode.ROOT && settings.rootMappingMode == RootMappingMode.FIXED_IP) {
                    settings.fixedIpAddress
                } else {
                    "未启动"
                }
            }
            val port = when (settings.runMode) {
                RunMode.NORMAL -> settings.ftpPort
                RunMode.ROOT -> when (settings.rootMappingMode) {
                    RootMappingMode.SMB -> if (settings.smbForwardPort445) 445 else 4450
                    RootMappingMode.MDNS -> settings.mdnsPort
                    RootMappingMode.FIXED_IP -> if (settings.fixedIpForwardPort21) 21 else settings.fixedIpPort
                }
            }
            "$ip:$port"
        }
    }

    val currentChildren = remember(nodes, currentDirId) {
        nodes.filter { it.parentId == currentDirId }
            .sortedWith(
                compareBy<VirtualNode> { it.type != VirtualNodeType.VIRTUAL_DIR }
                    .thenBy { it.name.lowercase() }
            )
    }

    Column(modifier = modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("配置") },
            windowInsets = WindowInsets(0),
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.background
            ),
            actions = {
                Box {
                    IconButton(onClick = { showAddMenu = true }) {
                        Icon(imageVector = Icons.Default.Add, contentDescription = "添加")
                    }
                    DropdownMenu(
                        expanded = showAddMenu,
                        onDismissRequest = { showAddMenu = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("添加文件夹") },
                            leadingIcon = {
                                Icon(Icons.Outlined.CreateNewFolder, contentDescription = null)
                            },
                            onClick = {
                                showAddMenu = false
                                newFolderName = ""
                                showNewFolderDialog = true
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("添加要映射的文件夹") },
                            leadingIcon = {
                                Icon(Icons.Outlined.DriveFolderUpload, contentDescription = null)
                            },
                            onClick = {
                                showAddMenu = false
                                val useRootAllPartitions = settings.runMode == RunMode.ROOT && settings.allowAllPartitions
                                if (useRootAllPartitions || BatteryOptimizationHelper.hasAllFilesAccess()) {
                                    // 使用内置目录选择器，绕开系统 SAF 禁用 Download/根目录/隐藏目录的限制
                                    showBuiltInPickerDialog = true
                                } else {
                                    folderPickerLauncher.launch(null)
                                }
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("添加快速访问文件夹") },
                            leadingIcon = {
                                Icon(Icons.Rounded.FolderSpecial, contentDescription = null)
                            },
                            onClick = {
                                showAddMenu = false
                                scope.launch {
                                    QuickAccessHelper.ensurePhysicalDirectory()
                                        .onSuccess { dir ->
                                            val (_, created) = treeRepository.ensureQuickAccessFolder(
                                                parentId = currentDirId,
                                                realPath = dir.absolutePath
                                            )
                                            val msg = if (created) {
                                                "已添加快速访问文件夹 Transport"
                                            } else {
                                                "当前目录已存在快速访问文件夹"
                                            }
                                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                        }
                                        .onFailure { err ->
                                            Toast.makeText(context, err.message ?: "创建快速访问文件夹失败", Toast.LENGTH_LONG).show()
                                        }
                                }
                            }
                        )
                    }
                }
            }
        )

        // 路径栏：以“映射到的ip地址:端口号”开头，当前虚拟路径结尾
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (currentDirId != null) {
                    IconButton(
                        onClick = { currentDirId = nodeById[currentDirId]?.parentId },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回上一级",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                }
                Text(
                    text = "$addressPrefix$currentVirtualPath",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                )
            }
        }

        // 文件列表
        if (currentChildren.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "当前目录为空，点击右上角“+”添加文件夹或映射文件夹",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(currentChildren, key = { it.id }) { node ->
                    FolderItemRow(
                        node = node,
                        onOpen = {
                            if (node.type == VirtualNodeType.VIRTUAL_DIR) {
                                currentDirId = node.id
                            }
                        },
                        onRename = {
                            renamingNode = node
                            renameText = node.name
                        },
                        onDelete = {
                            scope.launch { treeRepository.deleteNode(node.id) }
                        }
                    )
                }
            }
        }
    }

    // 新建普通文件夹弹窗
    if (showNewFolderDialog) {
        AlertDialog(
            onDismissRequest = { showNewFolderDialog = false },
            title = { Text("添加文件夹") },
            text = {
                OutlinedTextField(
                    value = newFolderName,
                    onValueChange = { newFolderName = it },
                    label = { Text("文件夹名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch {
                            treeRepository.addVirtualFolder(currentDirId, newFolderName)
                                .onSuccess { showNewFolderDialog = false }
                                .onFailure {
                                    Toast.makeText(context, it.message ?: "创建失败", Toast.LENGTH_SHORT).show()
                                }
                        }
                    }
                ) {
                    Text("确定")
                }
            },
            dismissButton = {
                TextButton(onClick = { showNewFolderDialog = false }) {
                    Text("取消")
                }
            }
        )
    }

    // 重命名弹窗
    renamingNode?.let { target ->
        AlertDialog(
            onDismissRequest = { renamingNode = null },
            title = { Text("重命名") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text("新名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch {
                            treeRepository.renameNode(target.id, renameText)
                                .onSuccess { renamingNode = null }
                                .onFailure {
                                    Toast.makeText(context, it.message ?: "重命名失败", Toast.LENGTH_SHORT).show()
                                }
                        }
                    }
                ) {
                    Text("确定")
                }
            },
            dismissButton = {
                TextButton(onClick = { renamingNode = null }) {
                    Text("取消")
                }
            }
        )
    }

    // 内置目录选择器（支持全部分区或管理所有文件权限下的完整外部存储，含隐藏文件夹显示开关）
    if (showBuiltInPickerDialog) {
        val isRootAllPartitions = settings.runMode == RunMode.ROOT && settings.allowAllPartitions
        BuiltInDirectoryPickerDialog(
            isRootAllPartitions = isRootAllPartitions,
            onDismiss = { showBuiltInPickerDialog = false },
            onUseSystemPicker = {
                showBuiltInPickerDialog = false
                folderPickerLauncher.launch(null)
            },
            onSelectDirectory = { path ->
                showBuiltInPickerDialog = false
                val displayName = path.trimEnd('/').substringAfterLast('/').ifBlank { "存储根目录" }
                scope.launch {
                    treeRepository.addMappedFolder(
                        parentId = currentDirId,
                        name = displayName,
                        treeUri = null,
                        realPath = path
                    ).onFailure {
                        Toast.makeText(context, it.message ?: "添加失败", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        )
    }
}

@Composable
private fun FolderItemRow(
    node: VirtualNode,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val isVirtual = node.type == VirtualNodeType.VIRTUAL_DIR

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (isVirtual) Modifier.clickable(onClick = onOpen) else Modifier),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val folderIcon = when (node.type) {
                VirtualNodeType.VIRTUAL_DIR -> Icons.Rounded.Folder
                VirtualNodeType.MAPPED_DIR -> Icons.Rounded.FolderShared
                VirtualNodeType.QUICK_ACCESS_DIR -> Icons.Rounded.FolderSpecial
            }
            val folderTint = when (node.type) {
                VirtualNodeType.VIRTUAL_DIR -> MaterialTheme.colorScheme.primary
                VirtualNodeType.MAPPED_DIR -> MaterialTheme.colorScheme.secondary
                VirtualNodeType.QUICK_ACCESS_DIR -> Color(0xFFD9822B)
            }
            Icon(
                imageVector = folderIcon,
                contentDescription = when (node.type) {
                    VirtualNodeType.VIRTUAL_DIR -> "普通文件夹"
                    VirtualNodeType.MAPPED_DIR -> "映射文件夹"
                    VirtualNodeType.QUICK_ACCESS_DIR -> "快速访问文件夹"
                },
                modifier = Modifier.size(32.dp),
                tint = folderTint
            )
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = node.name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!isVirtual && !node.realPath.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = node.realPath,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Box {
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(
                        imageVector = Icons.Default.MoreVert,
                        contentDescription = "更多操作"
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false }
                ) {
                    DropdownMenuItem(
                        text = { Text("重命名") },
                        onClick = {
                            menuExpanded = false
                            onRename()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("删除") },
                        onClick = {
                            menuExpanded = false
                            onDelete()
                        }
                    )
                }
            }
        }
    }
}

/**
 * 应用内置目录选择器：支持自由选择根目录、Download 及隐藏文件夹，规避系统 SAF 限制
 */
@Composable
private fun BuiltInDirectoryPickerDialog(
    isRootAllPartitions: Boolean,
    onDismiss: () -> Unit,
    onUseSystemPicker: () -> Unit,
    onSelectDirectory: (String) -> Unit
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val rootBoundary = remember(isRootAllPartitions) {
        if (isRootAllPartitions) "/" else Environment.getExternalStorageDirectory().absolutePath
    }
    var currentPath by remember(rootBoundary) { mutableStateOf(rootBoundary) }
    var showHidden by remember { mutableStateOf(true) }
    var subDirs by remember { mutableStateOf<List<String>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var reloadTick by remember { mutableStateOf(0) }

    LaunchedEffect(currentPath, showHidden, isRootAllPartitions, reloadTick) {
        if (reloadTick == 0) isLoading = true
        subDirs = if (isRootAllPartitions) {
            RootShellHelper.listSubDirectories(currentPath, showHidden = showHidden)
        } else {
            withContext(Dispatchers.IO) {
                val dir = File(currentPath)
                dir.listFiles()
                    ?.asSequence()
                    ?.filter { it.isDirectory }
                    ?.map { it.name }
                    ?.filter { showHidden || !it.startsWith(".") }
                    ?.sortedBy { it.lowercase() }
                    ?.toList()
                    ?: emptyList()
            }
        }
        isLoading = false
    }

    // 仅在应用处于前台时监听当前目录变更以热更新目录列表，进入后台自动停止监听
    LaunchedEffect(lifecycleOwner, currentPath, isRootAllPartitions) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (isRootAllPartitions) {
                while (isActive) {
                    delay(2000L)
                    reloadTick += 1
                }
            } else {
                val targetDir = File(currentPath)
                val mask = FileObserver.CREATE or FileObserver.DELETE or
                    FileObserver.MOVED_FROM or FileObserver.MOVED_TO
                val observer = object : FileObserver(targetDir, mask) {
                    override fun onEvent(event: Int, path: String?) {
                        reloadTick += 1
                    }
                }
                observer.startWatching()
                try {
                    kotlinx.coroutines.awaitCancellation()
                } finally {
                    observer.stopWatching()
                }
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isRootAllPartitions) "选择全分区目录" else "选择要映射的文件夹") },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (currentPath != rootBoundary) {
                        IconButton(
                            onClick = {
                                val parent = currentPath.trimEnd('/').substringBeforeLast('/')
                                currentPath = when {
                                    isRootAllPartitions -> parent.ifBlank { "/" }
                                    parent.length < rootBoundary.length -> rootBoundary
                                    else -> parent
                                }
                            },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "上级目录")
                        }
                    }
                    Text(
                        text = currentPath,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState())
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showHidden = !showHidden }
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = showHidden,
                        onCheckedChange = { showHidden = it },
                        modifier = Modifier.size(32.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "显示隐藏文件夹",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
                if (isLoading) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(200.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("正在读取目录...", style = MaterialTheme.typography.bodySmall)
                    }
                } else if (subDirs.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(200.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("无子目录，可直接点击“选择当前目录”", style = MaterialTheme.typography.bodySmall)
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 280.dp)
                    ) {
                        items(subDirs) { dirName ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        currentPath = if (currentPath == "/") {
                                            "/$dirName"
                                        } else {
                                            "${currentPath.trimEnd('/')}/$dirName"
                                        }
                                    }
                                    .padding(vertical = 9.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Folder,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(text = dirName, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSelectDirectory(currentPath) }) {
                Text("选择当前目录")
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onUseSystemPicker) {
                    Text("系统选择器")
                }
                TextButton(onClick = onDismiss) {
                    Text("取消")
                }
            }
        }
    )
}
