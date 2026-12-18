package com.lff.transport.ui.configpage

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.DriveFolderUpload
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderShared
import androidx.compose.material.icons.rounded.FolderSpecial
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.lff.transport.core.hotspot.HotspotMonitor
import com.lff.transport.core.power.BatteryOptimizationHelper
import com.lff.transport.core.vfs.AppStorageHelper
import com.lff.transport.core.vfs.ClipboardCopyItem
import com.lff.transport.core.vfs.ClipboardFileHelper
import com.lff.transport.core.vfs.PathResolver
import com.lff.transport.core.vfs.QuickAccessHelper
import com.lff.transport.data.model.AppSettings
import com.lff.transport.data.model.RootMappingMode
import com.lff.transport.data.model.RunMode
import com.lff.transport.data.model.ServiceRuntimeState
import com.lff.transport.data.model.VirtualNode
import com.lff.transport.data.model.VirtualNodeType
import com.lff.transport.data.repository.VirtualTreeRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 配置页展示的统一列表项（虚拟目录节点或已进入的真实目录条目）
 */
private sealed class ConfigListEntry {
    abstract val key: String
    abstract val name: String
    abstract val isDirectory: Boolean
    /** 所属文件夹类型（虚拟节点取自身类型，真实目录内文件/子文件夹继承所属挂载目录类型） */
    abstract val effectiveType: VirtualNodeType

    data class VirtualItem(val node: VirtualNode) : ConfigListEntry() {
        override val key: String = "v:${node.id}"
        override val name: String = node.name
        override val isDirectory: Boolean = true
        override val effectiveType: VirtualNodeType = node.type
    }

    data class RealItem(
        val file: File,
        val ownerType: VirtualNodeType
    ) : ConfigListEntry() {
        override val key: String = "r:${file.absolutePath}"
        override val name: String = file.name
        override val isDirectory: Boolean = file.isDirectory
        override val effectiveType: VirtualNodeType = ownerType
    }

    /** 存储在应用私有数据目录（storage_root）中的文件或空文件夹，允许浏览、重命名、复制、移动与删除 */
    data class AppStorageItem(
        val file: File
    ) : ConfigListEntry() {
        override val key: String = "s:${file.absolutePath}"
        override val name: String = file.name
        override val isDirectory: Boolean = file.isDirectory
        override val effectiveType: VirtualNodeType = VirtualNodeType.QUICK_ACCESS_DIR
    }
}

/**
 * 配置页：管理虚拟目录树、任意目录浏览、多选覆盖式上下操作栏与目录复用选择器
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConfigPage(
    settings: AppSettings,
    runtimeState: ServiceRuntimeState,
    nodes: List<VirtualNode>,
    treeRepository: VirtualTreeRepository,
    onSelectionBottomBarChanged: ((@Composable () -> Unit)?) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    // 虚拟层与真实层导航状态
    var currentVirtualDirId by remember { mutableStateOf<String?>(null) }
    var openedMountNode by remember { mutableStateOf<VirtualNode?>(null) }
    var openedAppStorageDir by remember { mutableStateOf<File?>(null) }
    var realSubPath by remember { mutableStateOf("") }
    var realEntries by remember { mutableStateOf<List<ConfigListEntry>>(emptyList()) }
    var virtualStoredEntries by remember { mutableStateOf<List<ConfigListEntry.AppStorageItem>>(emptyList()) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var isRefreshing by remember { mutableStateOf(false) }

    // 多选状态
    var selectedKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    val isSelectionMode = selectedKeys.isNotEmpty()

    // 菜单与弹窗状态
    var showAddMenu by remember { mutableStateOf(false) }
    var showNewFolderDialog by remember { mutableStateOf(false) }
    var newFolderName by remember { mutableStateOf("") }
    var renameEntry by remember { mutableStateOf<ConfigListEntry?>(null) }
    var renameText by remember { mutableStateOf("") }
    var showDeleteConfirmDialog by remember { mutableStateOf(false) }
    var pickerMode by remember { mutableStateOf<DirectoryPickerMode?>(null) }
    var virtualTargetPickerMode by remember { mutableStateOf<DirectoryPickerMode?>(null) }

    // 仅在前台监听系统剪贴板变化，判断最新内容是否为文件或文件夹
    var hasClipboardFile by remember { mutableStateOf(false) }
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            hasClipboardFile = ClipboardFileHelper.hasPasteableFileOrFolder(context)
            val listener = ClipboardManager.OnPrimaryClipChangedListener {
                hasClipboardFile = ClipboardFileHelper.hasPasteableFileOrFolder(context)
            }
            cm?.addPrimaryClipChangedListener(listener)
            try {
                awaitCancellation()
            } finally {
                cm?.removePrimaryClipChangedListener(listener)
            }
        }
    }

    // 刷新热点 IP（随手动下拉或进入页面刷新，不做后台自动轮询）
    var foregroundHotspotIp by remember { mutableStateOf("") }
    LaunchedEffect(refreshTick) {
        foregroundHotspotIp = withContext(Dispatchers.IO) {
            HotspotMonitor.getHotspotInfo(context).ipAddress
        }
    }

    val nodeById = remember(nodes) { nodes.associateBy { it.id } }

    // 同步失效导航节点
    LaunchedEffect(nodes, currentVirtualDirId, openedMountNode) {
        if (currentVirtualDirId != null && currentVirtualDirId !in nodeById) {
            currentVirtualDirId = null
        }
        val mount = openedMountNode
        if (mount != null) {
            val latestMount = nodeById[mount.id]
            if (latestMount == null) {
                openedMountNode = null
                realSubPath = ""
            } else {
                openedMountNode = latestMount
            }
        }
    }

    // 当前虚拟目录路径字符串（用于定位应用私有存储目录中的对应子目录）
    val currentVirtualOnlyPath = remember(currentVirtualDirId, nodeById) {
        val parts = mutableListOf<String>()
        var cur = currentVirtualDirId?.let { nodeById[it] }
        while (cur != null) {
            parts += cur.name
            cur = cur.parentId?.let { nodeById[it] }
        }
        if (parts.isEmpty()) "/" else "/" + parts.asReversed().joinToString("/")
    }

    // 计算当前打开的真实目录路径（支持挂载目录与应用私有存储子目录）
    val currentRealDir: File? = remember(openedMountNode, openedAppStorageDir, realSubPath) {
        val appDir = openedAppStorageDir
        if (appDir != null) {
            val rel = realSubPath.trim('/')
            return@remember if (rel.isEmpty()) appDir else File(appDir, rel)
        }
        val base = openedMountNode?.realPath?.takeIf { !it.startsWith("content://") } ?: return@remember null
        val rel = realSubPath.trim('/')
        if (rel.isEmpty()) File(base) else File(base, rel)
    }

    // 读取当前目录（虚拟层读取应用私有存储新增的文件与空文件夹；真实层读取对应目录内容）
    LaunchedEffect(currentRealDir, openedMountNode, openedAppStorageDir, currentVirtualOnlyPath, nodes, refreshTick) {
        val refreshStartAt = if (isRefreshing) System.currentTimeMillis() else 0L
        try {
            val dir = currentRealDir
            val mount = openedMountNode
            val appDir = openedAppStorageDir
            if (dir != null && (mount != null || appDir != null)) {
                val latest: List<ConfigListEntry> = withContext(Dispatchers.IO) {
                    val direct = dir.listFiles()
                        ?.asSequence()
                        ?.filter { !AppStorageHelper.isSymlink(it) }
                        ?.sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() })
                        ?.map { f ->
                            if (appDir != null) {
                                ConfigListEntry.AppStorageItem(f)
                            } else {
                                ConfigListEntry.RealItem(f, mount!!.type)
                            }
                        }
                        ?.toList()
                    direct ?: emptyList()
                }
                realEntries = latest
                virtualStoredEntries = emptyList()
            } else {
                realEntries = emptyList()
                val virtualChildNames = nodes.filter { it.parentId == currentVirtualDirId }
                    .map { it.name.lowercase() }
                    .toSet()
                virtualStoredEntries = withContext(Dispatchers.IO) {
                    val storageDir = AppStorageHelper.resolveStorageFile(context, currentVirtualOnlyPath)
                    storageDir.listFiles()
                        ?.asSequence()
                        ?.filter { !AppStorageHelper.isSymlink(it) && it.name.lowercase() !in virtualChildNames }
                        ?.sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() })
                        ?.map { ConfigListEntry.AppStorageItem(it) }
                        ?.toList()
                        ?: emptyList()
                }
            }
            if (isRefreshing) {
                val elapsed = System.currentTimeMillis() - refreshStartAt
                if (elapsed < 420L) {
                    delay(420L - elapsed)
                }
            }
        } finally {
            isRefreshing = false
        }
    }

    // 当前列表条目（虚拟层合并展示虚拟节点 + 应用私有数据目录中电脑新增的文件与空文件夹）
    val displayedEntries: List<ConfigListEntry> = remember(
        nodes,
        currentVirtualDirId,
        openedMountNode,
        openedAppStorageDir,
        realEntries,
        virtualStoredEntries
    ) {
        if (openedMountNode != null || openedAppStorageDir != null) {
            realEntries
        } else {
            val virtualItems = nodes.filter { it.parentId == currentVirtualDirId }
                .sortedWith(
                    compareBy<VirtualNode> { it.type != VirtualNodeType.VIRTUAL_DIR }
                        .thenBy { it.name.lowercase() }
                )
                .map { ConfigListEntry.VirtualItem(it) }
            virtualItems + virtualStoredEntries
        }
    }

    // 切换目录时清空多选
    LaunchedEffect(currentVirtualDirId, openedMountNode, openedAppStorageDir, realSubPath) {
        selectedKeys = emptySet()
    }

    // 返回上一层目录辅助函数
    val canNavigateUp = openedMountNode != null || openedAppStorageDir != null || currentVirtualDirId != null
    val navigateUp: () -> Unit = {
        when {
            (openedMountNode != null || openedAppStorageDir != null) && realSubPath.isNotEmpty() -> {
                val trimmed = realSubPath.trimEnd('/')
                val idx = trimmed.lastIndexOf('/')
                realSubPath = if (idx <= 0) "" else trimmed.substring(0, idx)
            }

            openedAppStorageDir != null -> {
                openedAppStorageDir = null
                realSubPath = ""
            }

            openedMountNode != null -> {
                openedMountNode = null
                realSubPath = ""
            }

            currentVirtualDirId != null -> {
                currentVirtualDirId = nodeById[currentVirtualDirId]?.parentId
            }
        }
    }

    // 1. 返回手势/返回键处理：多选态先退出多选，进入子目录时返回上一层目录
    BackHandler(enabled = isSelectionMode || canNavigateUp) {
        if (isSelectionMode) {
            selectedKeys = emptySet()
        } else {
            navigateUp()
        }
    }

    // 系统文件夹选择器（开启“使用系统选择器”时调用）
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
                    parentId = currentVirtualDirId,
                    name = displayName,
                    treeUri = uri.toString(),
                    realPath = resolvedPath
                ).onFailure {
                    Toast.makeText(context, it.message ?: "添加失败", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    // 计算当前选中的条目与允许执行的操作（严格按文件夹类型及继承规则计算交集）
    val selectedEntries = remember(displayedEntries, selectedKeys) {
        displayedEntries.filter { it.key in selectedKeys }
    }
    val canCopy = selectedEntries.isNotEmpty()
    val canMove = selectedEntries.isNotEmpty() && selectedEntries.all {
        it.effectiveType == VirtualNodeType.VIRTUAL_DIR || it.effectiveType == VirtualNodeType.QUICK_ACCESS_DIR
    }
    val canRename = selectedEntries.size == 1 && selectedEntries.first().let {
        it.effectiveType == VirtualNodeType.VIRTUAL_DIR || it.effectiveType == VirtualNodeType.QUICK_ACCESS_DIR
    }
    val canRemove = selectedEntries.isNotEmpty() && selectedEntries.all { it is ConfigListEntry.VirtualItem }
    val canDelete = selectedEntries.isNotEmpty() && selectedEntries.all {
        it.effectiveType == VirtualNodeType.QUICK_ACCESS_DIR
    }

    // 执行系统剪贴板粘贴逻辑
    val performPasteFromClipboard: () -> Unit = {
        scope.launch {
            ClipboardFileHelper.pasteFromSystemClipboard(
                context = context,
                targetVirtualDirId = currentVirtualDirId,
                targetRealDir = currentRealDir,
                treeRepository = treeRepository
            ).onSuccess { count ->
                selectedKeys = emptySet()
                refreshTick += 1
                Toast.makeText(context, "已粘贴 $count 项", Toast.LENGTH_SHORT).show()
            }.onFailure { err ->
                Toast.makeText(context, err.message ?: "粘贴失败", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // 多选状态下向 MainActivity 注册覆盖在底部 Tab 栏之上的下方功能栏（与底部 Tab 栏等高）
    LaunchedEffect(
        isSelectionMode,
        canCopy,
        hasClipboardFile,
        canMove,
        canRename,
        canRemove,
        canDelete,
        selectedEntries
    ) {
        if (!isSelectionMode) {
            onSelectionBottomBarChanged(null)
        } else {
            onSelectionBottomBarChanged {
                SelectionBottomActionBar(
                    canCopy = canCopy,
                    canPaste = hasClipboardFile,
                    canMove = canMove,
                    canRename = canRename,
                    canRemove = canRemove,
                    canDelete = canDelete,
                    onCopy = {
                        val copyItems = selectedEntries.mapNotNull { entry ->
                            when (entry) {
                                is ConfigListEntry.RealItem -> ClipboardCopyItem.RealFileOrDirItem(entry.file)
                                is ConfigListEntry.AppStorageItem -> ClipboardCopyItem.RealFileOrDirItem(entry.file)
                                is ConfigListEntry.VirtualItem -> {
                                    if (entry.node.type == VirtualNodeType.VIRTUAL_DIR) {
                                        ClipboardCopyItem.VirtualDirItem(entry.node.id, entry.node.name)
                                    } else {
                                        entry.node.realPath?.let { ClipboardCopyItem.RealFileOrDirItem(File(it)) }
                                    }
                                }
                            }
                        }
                        ClipboardFileHelper.copyToSystemClipboard(context, copyItems)
                            .onSuccess { count ->
                                hasClipboardFile = ClipboardFileHelper.hasPasteableFileOrFolder(context)
                                selectedKeys = emptySet()
                                Toast.makeText(context, "已复制 $count 项到系统剪贴板", Toast.LENGTH_SHORT).show()
                            }
                            .onFailure { err ->
                                Toast.makeText(context, err.message ?: "复制失败", Toast.LENGTH_SHORT).show()
                            }
                    },
                    onPaste = performPasteFromClipboard,
                    onMove = {
                        val allVirtualItems = selectedEntries.all { it is ConfigListEntry.VirtualItem }
                        if (allVirtualItems) {
                            virtualTargetPickerMode = DirectoryPickerMode.MOVE_TARGET
                        } else {
                            pickerMode = DirectoryPickerMode.MOVE_TARGET
                        }
                    },
                    onRename = {
                        val target = selectedEntries.firstOrNull() ?: return@SelectionBottomActionBar
                        renameEntry = target
                        renameText = target.name
                    },
                    onRemove = {
                        val ids = selectedEntries.mapNotNull { (it as? ConfigListEntry.VirtualItem)?.node?.id }.toSet()
                        selectedKeys = emptySet()
                        scope.launch {
                            treeRepository.deleteNodes(ids)
                            Toast.makeText(context, "已从列表移除 ${ids.size} 项", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onDelete = {
                        showDeleteConfirmDialog = true
                    }
                )
            }
        }
    }

    // 离开配置页时确保清理底部覆盖栏
    DisposableEffect(Unit) {
        onDispose { onSelectionBottomBarChanged(null) }
    }

    // 构造当前完整路径字符串
    val currentFullVirtualPath = remember(currentVirtualDirId, openedMountNode, openedAppStorageDir, realSubPath, nodeById) {
        val parts = mutableListOf<String>()
        var cur = currentVirtualDirId?.let { nodeById[it] }
        while (cur != null) {
            parts += cur.name
            cur = cur.parentId?.let { nodeById[it] }
        }
        parts.reverse()
        openedMountNode?.let { parts += it.name }
        openedAppStorageDir?.let { parts += it.name }
        if (realSubPath.isNotBlank()) {
            parts += realSubPath.trim('/').split('/').filter { it.isNotBlank() }
        }
        if (parts.isEmpty()) "/" else "/" + parts.joinToString("/")
    }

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
                    RootMappingMode.MDNS -> if (settings.mdnsProtocol == com.lff.transport.data.model.RootTransportProtocol.SMB) {
                        if (settings.smbForwardPort445) 445 else 4450
                    } else {
                        settings.mdnsPort
                    }

                    RootMappingMode.FIXED_IP -> if (settings.fixedIpProtocol == com.lff.transport.data.model.RootTransportProtocol.SMB) {
                        if (settings.smbForwardPort445) 445 else 4450
                    } else if (settings.fixedIpForwardPort21) {
                        21
                    } else {
                        settings.fixedIpPort
                    }
                }
            }
            "$ip:$port"
        }
    }

    val allSelected = displayedEntries.isNotEmpty() && selectedKeys.size == displayedEntries.size

    Column(modifier = modifier.fillMaxSize()) {
        // 顶部栏容器：多选时上方功能栏直接覆盖在原有 TopAppBar 之上
        Box(modifier = Modifier.fillMaxWidth()) {
            TopAppBar(
                title = { Text("配置") },
                windowInsets = WindowInsets(0),
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                ),
                actions = {
                    if (openedMountNode == null || openedMountNode?.type == VirtualNodeType.QUICK_ACCESS_DIR || hasClipboardFile) {
                        Box {
                            IconButton(onClick = { showAddMenu = true }) {
                                Icon(imageVector = Icons.Default.Add, contentDescription = "添加")
                            }
                            DropdownMenu(
                                expanded = showAddMenu,
                                onDismissRequest = { showAddMenu = false }
                            ) {
                                if (hasClipboardFile) {
                                    DropdownMenuItem(
                                        text = { Text("粘贴") },
                                        leadingIcon = {
                                            Icon(Icons.Outlined.ContentPaste, contentDescription = null)
                                        },
                                        onClick = {
                                            showAddMenu = false
                                            performPasteFromClipboard()
                                        }
                                    )
                                }
                                if (openedMountNode == null || openedMountNode?.type == VirtualNodeType.QUICK_ACCESS_DIR) {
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
                                }
                                if (openedMountNode == null && openedAppStorageDir == null) {
                                    DropdownMenuItem(
                                        text = { Text("添加要映射的文件夹") },
                                        leadingIcon = {
                                            Icon(Icons.Outlined.DriveFolderUpload, contentDescription = null)
                                        },
                                        onClick = {
                                            showAddMenu = false
                                            val canUseBuiltIn = !settings.useSystemPicker &&
                                                (BatteryOptimizationHelper.hasAllFilesAccess() ||
                                                    (settings.runMode == RunMode.ROOT && settings.allowAllPartitions))
                                            if (canUseBuiltIn) {
                                                pickerMode = DirectoryPickerMode.MAP_FOLDERS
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
                                                            parentId = currentVirtualDirId,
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
                                                        Toast.makeText(
                                                            context,
                                                            err.message ?: "创建快速访问文件夹失败",
                                                            Toast.LENGTH_LONG
                                                        ).show()
                                                    }
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            )

            // 长按多选时直接覆盖在顶部栏之上的上方功能栏（左侧叉号 + 右侧全选）
            if (isSelectionMode) {
                TopAppBar(
                    windowInsets = WindowInsets(0),
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer
                    ),
                    navigationIcon = {
                        IconButton(onClick = { selectedKeys = emptySet() }) {
                            Icon(imageVector = Icons.Default.Close, contentDescription = "退出多选")
                        }
                    },
                    title = {
                        Text(
                            text = "已选 ${selectedKeys.size} 项",
                            style = MaterialTheme.typography.titleMedium
                        )
                    },
                    actions = {
                        TextButton(
                            onClick = {
                                selectedKeys = if (allSelected) {
                                    emptySet()
                                } else {
                                    displayedEntries.map { it.key }.toSet()
                                }
                            }
                        ) {
                            Text(if (allSelected) "取消全选" else "全选")
                        }
                    }
                )
            }
        }

        // 路径栏
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (canNavigateUp) {
                    IconButton(
                        onClick = navigateUp,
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
                    text = "$addressPrefix$currentFullVirtualPath",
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

        // 文件与文件夹列表（支持用户下拉刷新最新目录树，松手后指示器图案反方向旋转）
        val pullToRefreshState = rememberPullToRefreshState()
        PullToRefreshBox(
            state = pullToRefreshState,
            isRefreshing = isRefreshing,
            onRefresh = {
                isRefreshing = true
                hasClipboardFile = ClipboardFileHelper.hasPasteableFileOrFolder(context)
                refreshTick += 1
            },
            indicator = {
                PullToRefreshDefaults.IndicatorBox(
                    state = pullToRefreshState,
                    isRefreshing = isRefreshing,
                    modifier = Modifier.align(Alignment.TopCenter),
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                ) {
                    if (isRefreshing) {
                        val infiniteTransition = rememberInfiniteTransition(label = "reverse_refresh_spin")
                        val reverseAngle by infiniteTransition.animateFloat(
                            initialValue = 0f,
                            targetValue = -360f,
                            animationSpec = infiniteRepeatable(
                                animation = tween(durationMillis = 650, easing = LinearEasing),
                                repeatMode = RepeatMode.Restart
                            ),
                            label = "reverse_refresh_angle"
                        )
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "正在刷新",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .size(22.dp)
                                .graphicsLayer { rotationZ = reverseAngle }
                        )
                    } else {
                        val fraction = pullToRefreshState.distanceFraction.coerceIn(0f, 1.5f)
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "下拉刷新",
                            tint = MaterialTheme.colorScheme.primary.copy(alpha = fraction.coerceIn(0.25f, 1f)),
                            modifier = Modifier
                                .size(22.dp)
                                .graphicsLayer { rotationZ = fraction * 270f }
                        )
                    }
                }
            },
            modifier = Modifier.fillMaxSize()
        ) {
            if (displayedEntries.isEmpty()) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    item {
                        Text(
                            text = if (openedMountNode == null && openedAppStorageDir == null) {
                                "当前目录为空，下拉可刷新或点击右上角“+”添加文件夹"
                            } else {
                                "该文件夹为空，下拉可刷新"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(displayedEntries, key = { it.key }) { entry ->
                        val isSelected = entry.key in selectedKeys
                        ConfigEntryRow(
                            entry = entry,
                            isSelectionMode = isSelectionMode,
                            isSelected = isSelected,
                            onClick = {
                                if (isSelectionMode) {
                                    selectedKeys = if (isSelected) {
                                        selectedKeys - entry.key
                                    } else {
                                        selectedKeys + entry.key
                                    }
                                } else {
                                    when (entry) {
                                        is ConfigListEntry.VirtualItem -> {
                                            if (entry.node.type == VirtualNodeType.VIRTUAL_DIR) {
                                                currentVirtualDirId = entry.node.id
                                            } else {
                                                openedMountNode = entry.node
                                                openedAppStorageDir = null
                                                realSubPath = ""
                                                refreshTick += 1
                                            }
                                        }

                                        is ConfigListEntry.RealItem -> {
                                            if (entry.isDirectory) {
                                                realSubPath = if (realSubPath.isBlank()) {
                                                    "/${entry.name}"
                                                } else {
                                                    "${realSubPath.trimEnd('/')}/${entry.name}"
                                                }
                                                refreshTick += 1
                                            }
                                        }

                                        is ConfigListEntry.AppStorageItem -> {
                                            if (entry.isDirectory) {
                                                if (openedAppStorageDir == null) {
                                                    openedAppStorageDir = entry.file
                                                    realSubPath = ""
                                                } else {
                                                    realSubPath = if (realSubPath.isBlank()) {
                                                        "/${entry.name}"
                                                    } else {
                                                        "${realSubPath.trimEnd('/')}/${entry.name}"
                                                    }
                                                }
                                                refreshTick += 1
                                            }
                                        }
                                    }
                                }
                            },
                            onLongClick = {
                                selectedKeys = selectedKeys + entry.key
                            }
                        )
                    }
                }
            }
        }
    }

    // 新建文件夹弹窗（虚拟层创建普通虚拟文件夹；快速访问真实层创建物理子文件夹）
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
                        val name = newFolderName.trim()
                        if (name.isEmpty() || name.contains('/') || name.contains('\\')) {
                            Toast.makeText(context, "文件夹名称不能为空且不能包含斜杠", Toast.LENGTH_SHORT).show()
                            return@TextButton
                        }
                        scope.launch {
                            val dir = currentRealDir
                            if ((openedMountNode != null || openedAppStorageDir != null) && dir != null) {
                                val ok = withContext(Dispatchers.IO) {
                                    runCatching { File(dir, name).mkdirs() }.getOrDefault(false)
                                }
                                if (ok) {
                                    showNewFolderDialog = false
                                    refreshTick += 1
                                } else {
                                    Toast.makeText(context, "创建文件夹失败", Toast.LENGTH_SHORT).show()
                                }
                            } else {
                                treeRepository.addVirtualFolder(currentVirtualDirId, name)
                                    .onSuccess { showNewFolderDialog = false }
                                    .onFailure {
                                        Toast.makeText(context, it.message ?: "创建失败", Toast.LENGTH_SHORT).show()
                                    }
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
    renameEntry?.let { target ->
        AlertDialog(
            onDismissRequest = { renameEntry = null },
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
                        val newName = renameText.trim()
                        if (newName.isEmpty() || newName.contains('/') || newName.contains('\\')) {
                            Toast.makeText(context, "名称不能为空且不能包含斜杠", Toast.LENGTH_SHORT).show()
                            return@TextButton
                        }
                        scope.launch {
                            when (target) {
                                is ConfigListEntry.VirtualItem -> {
                                    treeRepository.renameNode(target.node.id, newName)
                                        .onSuccess {
                                            renameEntry = null
                                            selectedKeys = emptySet()
                                        }
                                        .onFailure {
                                            Toast.makeText(context, it.message ?: "重命名失败", Toast.LENGTH_SHORT).show()
                                        }
                                }

                                is ConfigListEntry.RealItem -> {
                                    val ok = withContext(Dispatchers.IO) {
                                        val dst = File(target.file.parentFile, newName)
                                        !dst.exists() && target.file.renameTo(dst)
                                    }
                                    if (ok) {
                                        renameEntry = null
                                        selectedKeys = emptySet()
                                        refreshTick += 1
                                    } else {
                                        Toast.makeText(context, "重命名失败或目标已存在", Toast.LENGTH_SHORT).show()
                                    }
                                }

                                is ConfigListEntry.AppStorageItem -> {
                                    val ok = withContext(Dispatchers.IO) {
                                        val dst = File(target.file.parentFile, newName)
                                        !dst.exists() && target.file.renameTo(dst)
                                    }
                                    if (ok) {
                                        renameEntry = null
                                        selectedKeys = emptySet()
                                        refreshTick += 1
                                    } else {
                                        Toast.makeText(context, "重命名失败或目标已存在", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        }
                    }
                ) {
                    Text("确定")
                }
            },
            dismissButton = {
                TextButton(onClick = { renameEntry = null }) {
                    Text("取消")
                }
            }
        )
    }

    // 物理删除确认弹窗（仅快速访问文件夹及其内部项可用）
    if (showDeleteConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirmDialog = false },
            title = { Text("确认删除") },
            text = { Text("将永久删除选中的 ${selectedEntries.size} 项本地文件或文件夹，此操作不可恢复，是否继续？") },
            confirmButton = {
                TextButton(
                    onClick = {
                        val targets = selectedEntries.toList()
                        showDeleteConfirmDialog = false
                        selectedKeys = emptySet()
                        scope.launch {
                            val virtualIdsToRemove = mutableSetOf<String>()
                            var deletedCount = 0
                            withContext(Dispatchers.IO) {
                                for (item in targets) {
                                    when (item) {
                                        is ConfigListEntry.VirtualItem -> {
                                            val path = item.node.realPath
                                            if (!path.isNullOrBlank()) {
                                                File(path).deleteRecursively()
                                            }
                                            virtualIdsToRemove += item.node.id
                                            deletedCount++
                                        }

                                        is ConfigListEntry.RealItem -> {
                                            if (item.file.deleteRecursively()) {
                                                deletedCount++
                                            }
                                        }

                                        is ConfigListEntry.AppStorageItem -> {
                                            if (item.file.deleteRecursively()) {
                                                deletedCount++
                                            }
                                        }
                                    }
                                }
                            }
                            if (virtualIdsToRemove.isNotEmpty()) {
                                treeRepository.deleteNodes(virtualIdsToRemove)
                            }
                            refreshTick += 1
                            Toast.makeText(context, "已删除 $deletedCount 项", Toast.LENGTH_SHORT).show()
                        }
                    }
                ) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirmDialog = false }) {
                    Text("取消")
                }
            }
        )
    }

    // 复用的内置目录选择器（支持添加映射多选、复制到手机目录、移动到手机目录）
    pickerMode?.let { mode ->
        val allowAll = settings.runMode == RunMode.ROOT && settings.allowAllPartitions
        BuiltInDirectoryPickerDialog(
            mode = mode,
            allowAllPartitions = allowAll,
            onDismiss = { pickerMode = null },
            onConfirmPaths = { chosenPaths ->
                val currentSelection = selectedEntries.toList()
                pickerMode = null
                when (mode) {
                    DirectoryPickerMode.MAP_FOLDERS -> {
                        scope.launch {
                            var added = 0
                            for (path in chosenPaths) {
                                val displayName = path.trimEnd('/').substringAfterLast('/').ifBlank { "存储根目录" }
                                treeRepository.addMappedFolder(
                                    parentId = currentVirtualDirId,
                                    name = displayName,
                                    treeUri = null,
                                    realPath = path
                                ).onSuccess { added++ }
                            }
                            Toast.makeText(context, "已添加 $added 个映射文件夹", Toast.LENGTH_SHORT).show()
                        }
                    }

                    DirectoryPickerMode.COPY_TARGET, DirectoryPickerMode.MOVE_TARGET -> {
                        val destDirPath = chosenPaths.firstOrNull() ?: return@BuiltInDirectoryPickerDialog
                        val isMove = mode == DirectoryPickerMode.MOVE_TARGET
                        selectedKeys = emptySet()
                        scope.launch {
                            val resultCount = withContext(Dispatchers.IO) {
                                val destDir = File(destDirPath).apply { mkdirs() }
                                var success = 0
                                for (entry in currentSelection) {
                                    val srcFile = when (entry) {
                                        is ConfigListEntry.RealItem -> entry.file
                                        is ConfigListEntry.AppStorageItem -> entry.file
                                        is ConfigListEntry.VirtualItem -> entry.node.realPath?.let { File(it) }
                                    } ?: continue
                                    if (!srcFile.exists()) continue
                                    val destFile = resolveUniqueTargetFile(destDir, srcFile.name)
                                    val ok = runCatching {
                                        if (isMove) {
                                            if (!srcFile.renameTo(destFile)) {
                                                copyRecursivelySafe(srcFile, destFile)
                                                srcFile.deleteRecursively()
                                            }
                                        } else {
                                            copyRecursivelySafe(srcFile, destFile)
                                        }
                                        true
                                    }.getOrDefault(false)
                                    if (ok) success++
                                }
                                success
                            }
                            refreshTick += 1
                            val verb = if (isMove) "移动" else "复制"
                            Toast.makeText(context, "已$verb $resultCount 项到 $destDirPath", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        )
    }

    // 虚拟目录树复制/移动选择器
    virtualTargetPickerMode?.let { mode ->
        val selectedNodeIds = selectedEntries.mapNotNull { (it as? ConfigListEntry.VirtualItem)?.node?.id }.toSet()
        VirtualDirPickerDialog(
            mode = mode,
            nodes = nodes,
            excludedNodeIds = selectedNodeIds,
            onDismiss = { virtualTargetPickerMode = null },
            onConfirmTarget = { targetParentId ->
                virtualTargetPickerMode = null
                selectedKeys = emptySet()
                scope.launch {
                    if (mode == DirectoryPickerMode.COPY_TARGET) {
                        treeRepository.copyNodes(selectedNodeIds, targetParentId)
                        Toast.makeText(context, "已复制 ${selectedNodeIds.size} 项", Toast.LENGTH_SHORT).show()
                    } else {
                        treeRepository.moveNodes(selectedNodeIds, targetParentId)
                        Toast.makeText(context, "已移动 ${selectedNodeIds.size} 项", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ConfigEntryRow(
    entry: ConfigListEntry,
    isSelectionMode: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val containerColor = if (isSelected) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
    } else {
        MaterialTheme.colorScheme.surface
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            ),
        shape = RoundedCornerShape(18.dp),
        color = containerColor,
        tonalElevation = 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val icon: ImageVector
            val tint: Color
            when (entry) {
                is ConfigListEntry.VirtualItem -> {
                    when (entry.node.type) {
                        VirtualNodeType.VIRTUAL_DIR -> {
                            icon = Icons.Rounded.Folder
                            tint = MaterialTheme.colorScheme.primary
                        }

                        VirtualNodeType.MAPPED_DIR -> {
                            icon = Icons.Rounded.FolderShared
                            tint = MaterialTheme.colorScheme.secondary
                        }

                        VirtualNodeType.QUICK_ACCESS_DIR -> {
                            icon = Icons.Rounded.FolderSpecial
                            tint = Color(0xFFD9822B)
                        }
                    }
                }

                is ConfigListEntry.RealItem -> {
                    if (entry.isDirectory) {
                        icon = Icons.Rounded.Folder
                        tint = if (entry.ownerType == VirtualNodeType.QUICK_ACCESS_DIR) {
                            Color(0xFFD9822B)
                        } else {
                            MaterialTheme.colorScheme.secondary
                        }
                    } else {
                        icon = Icons.AutoMirrored.Outlined.InsertDriveFile
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    }
                }

                is ConfigListEntry.AppStorageItem -> {
                    if (entry.isDirectory) {
                        icon = Icons.Rounded.Folder
                        tint = MaterialTheme.colorScheme.primary
                    } else {
                        icon = Icons.AutoMirrored.Outlined.InsertDriveFile
                        tint = MaterialTheme.colorScheme.primary
                    }
                }
            }

            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(30.dp),
                tint = tint
            )
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val subtitle = when (entry) {
                    is ConfigListEntry.VirtualItem -> {
                        if (entry.node.isRealMapping) entry.node.realPath else null
                    }

                    is ConfigListEntry.RealItem -> {
                        if (!entry.isDirectory) formatFileSize(entry.file.length()) else null
                    }

                    is ConfigListEntry.AppStorageItem -> {
                        if (!entry.isDirectory) {
                            "应用存储 · ${formatFileSize(entry.file.length())}"
                        } else {
                            "应用存储文件夹"
                        }
                    }
                }
                if (!subtitle.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            if (isSelectionMode) {
                Icon(
                    imageVector = if (isSelected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                    contentDescription = if (isSelected) "已选中" else "未选中",
                    tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp)
                )
            } else if (entry.isDirectory) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = "进入文件夹",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}

/**
 * 覆盖在底部 Tab 栏上的多选操作栏（高度与 Material 3 NavigationBar 的 80.dp + 系统导航栏高度保持一致）
 */
@Composable
private fun SelectionBottomActionBar(
    canCopy: Boolean,
    canPaste: Boolean,
    canMove: Boolean,
    canRename: Boolean,
    canRemove: Boolean,
    canDelete: Boolean,
    onCopy: () -> Unit,
    onPaste: () -> Unit,
    onMove: () -> Unit,
    onRename: () -> Unit,
    onRemove: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainer,
        shadowElevation = 6.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .height(80.dp)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            BottomActionItem(
                icon = Icons.Outlined.ContentCopy,
                label = "复制",
                enabled = canCopy,
                onClick = onCopy,
                modifier = Modifier.weight(1f)
            )
            BottomActionItem(
                icon = Icons.Outlined.ContentPaste,
                label = "粘贴",
                enabled = canPaste,
                onClick = onPaste,
                modifier = Modifier.weight(1f)
            )
            BottomActionItem(
                icon = Icons.AutoMirrored.Filled.DriveFileMove,
                label = "移动",
                enabled = canMove,
                onClick = onMove,
                modifier = Modifier.weight(1f)
            )
            BottomActionItem(
                icon = Icons.Outlined.DriveFileRenameOutline,
                label = "重命名",
                enabled = canRename,
                onClick = onRename,
                modifier = Modifier.weight(1f)
            )
            BottomActionItem(
                icon = Icons.Outlined.LinkOff,
                label = "移除",
                enabled = canRemove,
                onClick = onRemove,
                modifier = Modifier.weight(1f)
            )
            BottomActionItem(
                icon = Icons.Outlined.DeleteForever,
                label = "删除",
                enabled = canDelete,
                isDestructive = true,
                onClick = onDelete,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun BottomActionItem(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isDestructive: Boolean = false
) {
    val tint = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant
        isDestructive -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurface
    }
    Column(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.35f)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(22.dp)
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = tint,
            maxLines = 1
        )
    }
}

private fun resolveUniqueTargetFile(destDir: File, originalName: String): File {
    var candidate = File(destDir, originalName)
    if (!candidate.exists()) return candidate
    val dot = originalName.lastIndexOf('.')
    val base = if (dot > 0) originalName.substring(0, dot) else originalName
    val ext = if (dot > 0) originalName.substring(dot) else ""
    var i = 1
    while (candidate.exists()) {
        candidate = File(destDir, "${base}_$i$ext")
        i++
    }
    return candidate
}

private fun copyRecursivelySafe(src: File, dst: File) {
    val srcCanon = runCatching { src.canonicalPath }.getOrDefault(src.absolutePath)
    val dstCanon = runCatching { dst.canonicalPath }.getOrDefault(dst.absolutePath)
    if (src.isDirectory) {
        if (dstCanon == srcCanon || dstCanon.startsWith("$srcCanon${File.separator}")) {
            error("不能将文件夹复制到自身或其子目录中")
        }
        dst.mkdirs()
        src.listFiles()?.forEach { child ->
            if (!AppStorageHelper.isSymlink(child)) {
                copyRecursivelySafe(child, File(dst, child.name))
            }
        }
    } else {
        src.inputStream().use { input ->
            dst.outputStream().use { output ->
                input.copyTo(output, bufferSize = 64 * 1024)
            }
        }
    }
}

private fun formatFileSize(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> "%.1f KB".format(bytes / 1024.0)
    bytes < 1024L * 1024L * 1024L -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
    else -> "%.2f GB".format(bytes / (1024.0 * 1024.0 * 1024.0))
}
