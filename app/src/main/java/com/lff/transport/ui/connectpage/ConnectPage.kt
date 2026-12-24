package com.lff.transport.ui.connectpage

import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.DriveFolderUpload
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderShared
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.lff.transport.core.client.RemoteFileClient
import com.lff.transport.core.client.RemoteMountManager
import com.lff.transport.core.vfs.ClipboardCopyItem
import com.lff.transport.core.vfs.ClipboardFileHelper
import com.lff.transport.core.vfs.QuickAccessHelper
import com.lff.transport.data.model.AppSettings
import com.lff.transport.data.model.FilenameEncoding
import com.lff.transport.data.model.RemoteConnection
import com.lff.transport.data.model.RemoteEntry
import com.lff.transport.data.model.RemoteMountRecord
import com.lff.transport.data.model.RemoteProtocol
import com.lff.transport.data.model.RunMode
import com.lff.transport.data.repository.RemoteConnectionRepository
import com.lff.transport.ui.components.DirectoryPathBar
import com.lff.transport.ui.components.FileTreeItemCard
import com.lff.transport.ui.components.ReversePullToRefreshBox
import com.lff.transport.ui.components.formatReadableFileSize
import com.lff.transport.ui.configpage.BuiltInDirectoryPickerDialog
import com.lff.transport.ui.configpage.DirectoryPickerMode
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

private enum class ConnectionStatus(val label: String, val sortRank: Int) {
    CONNECTED("已连接", 0),
    CONNECTING("检测中", 1),
    DISCONNECTED("未连接", 2)
}

/**
 * 连接页：管理手动添加的局域网 SMB/FTP 连接（已连接在前，未连接在后），
 * 支持长按弹出右键菜单调整配置、重命名与删除，点击后复用目录树组件浏览远端文件，
 * 并在远端目录树内提供与配置页一致的长按多选覆盖菜单栏（移除按钮替换为挂载）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectPage(
    settings: AppSettings,
    connections: List<RemoteConnection>,
    connectionRepository: RemoteConnectionRepository,
    onSelectionBottomBarChanged: ((@Composable () -> Unit)?) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    // 当前各连接的在线状态映射
    val statusMap = remember { mutableStateMapOf<String, ConnectionStatus>() }
    var probeTick by remember { mutableIntStateOf(0) }
    var lastProbedTick by remember { mutableIntStateOf(-1) }
    var isProbingAll by remember { mutableStateOf(false) }

    // 已挂载的远端文件夹列表
    val mountedFolders by RemoteMountManager.mountsFlow.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) {
        RemoteMountManager.refreshMounts(context)
    }
    var relocatingMount by remember { mutableStateOf<RemoteMountRecord?>(null) }

    // 当前已进入的远端连接及目录路径
    var activeConnection by remember { mutableStateOf<RemoteConnection?>(null) }
    var remotePath by remember { mutableStateOf("/") }
    var remoteEntries by remember { mutableStateOf<List<RemoteEntry>>(emptyList()) }
    var remoteError by remember { mutableStateOf<String?>(null) }
    var isLoadingRemote by remember { mutableStateOf(false) }
    var remoteRefreshTick by remember { mutableIntStateOf(0) }

    // 远端目录树多选状态
    var selectedRemotePaths by remember { mutableStateOf<Set<String>>(emptySet()) }
    val isRemoteSelectionMode = activeConnection != null && selectedRemotePaths.isNotEmpty()
    val selectedRemoteEntries = remember(remoteEntries, selectedRemotePaths) {
        remoteEntries.filter { it.fullPath in selectedRemotePaths }
    }
    val allRemoteSelected = remoteEntries.isNotEmpty() && selectedRemotePaths.size == remoteEntries.size

    // 前台监听系统剪贴板，判断是否允许粘贴上传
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

    // 弹窗状态
    var showAddDialog by remember { mutableStateOf(false) }
    var editingConnection by remember { mutableStateOf<RemoteConnection?>(null) }
    var renamingConnection by remember { mutableStateOf<RemoteConnection?>(null) }
    var deletingConnection by remember { mutableStateOf<RemoteConnection?>(null) }
    var showNewRemoteFolderDialog by remember { mutableStateOf(false) }
    var renamingRemoteEntry by remember { mutableStateOf<RemoteEntry?>(null) }
    var showDeleteRemoteDialog by remember { mutableStateOf(false) }
    var showMoveRemoteDialog by remember { mutableStateOf(false) }
    var downloadingRemoteEntry by remember { mutableStateOf<RemoteEntry?>(null) }
    var mountTargetEntry by remember { mutableStateOf<RemoteEntry?>(null) }
    var mountPickerInitialPath by remember { mutableStateOf<String?>(null) }
    var mountResultAlert by remember { mutableStateOf<Pair<String, String>?>(null) }

    // 切换连接或目录时清空多选
    LaunchedEffect(activeConnection, remotePath) {
        selectedRemotePaths = emptySet()
    }

    // 同步连接列表变更
    LaunchedEffect(connections) {
        val currentIds = connections.map { it.id }.toSet()
        statusMap.keys.toList().forEach { id ->
            if (id !in currentIds) statusMap.remove(id)
        }
        activeConnection?.let { active ->
            val updated = connections.firstOrNull { it.id == active.id }
            if (updated == null) {
                activeConnection = null
                remotePath = "/"
                selectedRemotePaths = emptySet()
            } else if (updated != active) {
                activeConnection = updated
                remoteRefreshTick += 1
            }
        }
    }

    // 并发探测未手动关闭的连接（手动关闭状态已持久化，切页或下拉刷新都不会自动重连）
    LaunchedEffect(connections, probeTick) {
        if (connections.isEmpty()) {
            isProbingAll = false
            return@LaunchedEffect
        }
        val forceProbeAll = probeTick != lastProbedTick
        lastProbedTick = probeTick
        val startAt = System.currentTimeMillis()
        try {
            connections.filter { it.manuallyClosed }.forEach {
                statusMap[it.id] = ConnectionStatus.DISCONNECTED
            }
            val targets = connections.filter { conn ->
                !conn.manuallyClosed && (forceProbeAll || statusMap[conn.id] == null)
            }
            if (targets.isEmpty()) {
                if (isProbingAll) {
                    delay(300L)
                }
                return@LaunchedEffect
            }
            targets.forEach { conn ->
                statusMap[conn.id] = ConnectionStatus.CONNECTING
            }
            val results = targets.map { conn ->
                async {
                    val ok = RemoteFileClient.testConnection(conn).isSuccess
                    conn.id to if (ok) ConnectionStatus.CONNECTED else ConnectionStatus.DISCONNECTED
                }
            }.awaitAll()
            results.forEach { (id, status) ->
                val latest = connections.firstOrNull { it.id == id }
                if (latest != null && !latest.manuallyClosed) {
                    statusMap[id] = status
                }
            }
            if (isProbingAll) {
                val elapsed = System.currentTimeMillis() - startAt
                if (elapsed < 420L) delay(420L - elapsed)
            }
        } finally {
            isProbingAll = false
        }
    }

    // 浏览远端目录树时加载目录列表
    LaunchedEffect(activeConnection, remotePath, remoteRefreshTick) {
        val conn = activeConnection ?: return@LaunchedEffect
        val startAt = System.currentTimeMillis()
        isLoadingRemote = true
        remoteError = null
        try {
            RemoteFileClient.listDirectory(conn, remotePath)
                .onSuccess { list ->
                    remoteEntries = list
                    statusMap[conn.id] = ConnectionStatus.CONNECTED
                }
                .onFailure { err ->
                    remoteEntries = emptyList()
                    remoteError = err.message ?: "无法读取远端目录"
                    statusMap[conn.id] = ConnectionStatus.DISCONNECTED
                }
            val elapsed = System.currentTimeMillis() - startAt
            if (elapsed < 360L && remoteRefreshTick > 0) {
                delay(360L - elapsed)
            }
        } finally {
            isLoadingRemote = false
        }
    }

    // 自动判断远端多选菜单各按钮的可用状态
    val canCopy = selectedRemoteEntries.isNotEmpty() && selectedRemoteEntries.all { !it.isDirectory }
    val canPaste = hasClipboardFile
    val canMove = selectedRemoteEntries.isNotEmpty()
    val canRename = selectedRemoteEntries.size == 1
    val canMount = selectedRemoteEntries.size == 1 && selectedRemoteEntries.first().isDirectory
    val canDelete = selectedRemoteEntries.isNotEmpty()

    // 多选状态下向 MainActivity 注册覆盖在底部 Tab 栏之上的下方功能栏（与配置页样式、高度完全一致）
    LaunchedEffect(
        isRemoteSelectionMode,
        canCopy,
        canPaste,
        canMove,
        canRename,
        canMount,
        canDelete,
        selectedRemoteEntries,
        activeConnection
    ) {
        val conn = activeConnection
        if (!isRemoteSelectionMode || conn == null) {
            onSelectionBottomBarChanged(null)
        } else {
            onSelectionBottomBarChanged {
                RemoteSelectionBottomActionBar(
                    canCopy = canCopy,
                    canPaste = canPaste,
                    canMove = canMove,
                    canRename = canRename,
                    canMount = canMount,
                    canDelete = canDelete,
                    onCopy = {
                        val filesToCopy = selectedRemoteEntries.filter { !it.isDirectory }
                        if (filesToCopy.isEmpty()) return@RemoteSelectionBottomActionBar
                        scope.launch {
                            Toast.makeText(context, "正在复制到剪贴板...", Toast.LENGTH_SHORT).show()
                            val cacheDir = File(context.cacheDir, "remote_clipboard").apply { mkdirs() }
                            val copyItems = mutableListOf<ClipboardCopyItem>()
                            for (entry in filesToCopy) {
                                RemoteFileClient.downloadFile(conn, entry, cacheDir).onSuccess { f ->
                                    copyItems += ClipboardCopyItem.RealFileOrDirItem(f)
                                }
                            }
                            if (copyItems.isNotEmpty()) {
                                ClipboardFileHelper.copyToSystemClipboard(context, copyItems)
                                    .onSuccess { count ->
                                        hasClipboardFile = ClipboardFileHelper.hasPasteableFileOrFolder(context)
                                        selectedRemotePaths = emptySet()
                                        Toast.makeText(context, "已复制 $count 个文件到系统剪贴板", Toast.LENGTH_SHORT).show()
                                    }
                                    .onFailure { err ->
                                        Toast.makeText(context, err.message ?: "复制失败", Toast.LENGTH_SHORT).show()
                                    }
                            } else {
                                Toast.makeText(context, "拉取远端文件失败", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    onPaste = {
                        scope.launch {
                            val localFiles = ClipboardFileHelper.extractLocalFilesFromClipboard(context)
                            if (localFiles.isEmpty()) {
                                Toast.makeText(context, "剪贴板中没有可上传的本地文件", Toast.LENGTH_SHORT).show()
                                return@launch
                            }
                            Toast.makeText(context, "正在上传 ${localFiles.size} 个文件...", Toast.LENGTH_SHORT).show()
                            var uploaded = 0
                            for (file in localFiles) {
                                if (RemoteFileClient.uploadFile(conn, file, remotePath).isSuccess) {
                                    uploaded++
                                }
                            }
                            selectedRemotePaths = emptySet()
                            remoteRefreshTick += 1
                            Toast.makeText(context, "已粘贴上传 $uploaded 个文件", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onMove = { showMoveRemoteDialog = true },
                    onRename = { renamingRemoteEntry = selectedRemoteEntries.firstOrNull() },
                    onMount = {
                        val folder = selectedRemoteEntries.firstOrNull { it.isDirectory } ?: return@RemoteSelectionBottomActionBar
                        scope.launch {
                            val quickAccessDir = QuickAccessHelper.ensurePhysicalDirectory().getOrNull()
                            mountPickerInitialPath = quickAccessDir?.absolutePath ?: QuickAccessHelper.QUICK_ACCESS_PATH
                            mountTargetEntry = folder
                        }
                    },
                    onDelete = { showDeleteRemoteDialog = true }
                )
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose { onSelectionBottomBarChanged(null) }
    }

    // 返回键：多选态先退出多选，再逐级返回远端目录，根目录返回连接列表
    BackHandler(enabled = activeConnection != null) {
        when {
            isRemoteSelectionMode -> selectedRemotePaths = emptySet()
            remotePath != "/" -> {
                val trimmed = remotePath.trimEnd('/')
                val idx = trimmed.lastIndexOf('/')
                remotePath = if (idx <= 0) "/" else trimmed.substring(0, idx)
            }

            else -> {
                activeConnection = null
                remotePath = "/"
                remoteEntries = emptyList()
                remoteError = null
            }
        }
    }

    // 按状态排序：已连接在前，检测中次之，未连接在后；同状态按名称排序
    val sortedConnections = remember(connections, statusMap.toMap()) {
        connections.sortedWith(
            compareBy<RemoteConnection> {
                (statusMap[it.id] ?: ConnectionStatus.DISCONNECTED).sortRank
            }.thenBy { it.name.lowercase() }
        )
    }

    Column(modifier = modifier.fillMaxSize()) {
        val currentConn = activeConnection
        if (currentConn == null) {
            // ==================== 1. 网络连接列表视图 ====================
            TopAppBar(
                title = { Text("连接") },
                windowInsets = WindowInsets(0),
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                ),
                actions = {
                    IconButton(onClick = { showAddDialog = true }) {
                        Icon(imageVector = Icons.Default.Add, contentDescription = "添加连接")
                    }
                }
            )

            ReversePullToRefreshBox(
                isRefreshing = isProbingAll,
                onRefresh = {
                    RemoteMountManager.refreshMounts(context)
                    isProbingAll = true
                    probeTick += 1
                },
                modifier = Modifier.fillMaxSize()
            ) {
                // 挂载部分（上方）与连接部分（下方）共享同一个 LazyColumn 滚动视图
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // ==================== 上方：挂载部分 ====================
                    item(key = "header_mounts") {
                        Text(
                            text = "挂载",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(start = 6.dp, top = 2.dp, bottom = 2.dp)
                        )
                    }

                    if (mountedFolders.isEmpty()) {
                        item(key = "empty_mounts") {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.surface,
                                tonalElevation = 0.dp
                            ) {
                                Text(
                                    text = "暂无已挂载文件夹，进入远端目录树长按文件夹即可挂载",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)
                                )
                            }
                        }
                    } else {
                        items(mountedFolders, key = { "mount:${it.id}" }) { mount ->
                            MountItemRow(
                                mount = mount,
                                onClick = {
                                    val targetConn = connections.firstOrNull { it.id == mount.connectionId }
                                    if (targetConn == null) {
                                        Toast.makeText(context, "对应的远端连接已删除", Toast.LENGTH_SHORT).show()
                                    } else {
                                        if (targetConn.manuallyClosed) {
                                            scope.launch { connectionRepository.setManuallyClosed(targetConn.id, false) }
                                        }
                                        activeConnection = targetConn.copy(manuallyClosed = false)
                                        remotePath = mount.remotePath
                                        remoteEntries = emptyList()
                                        remoteError = null
                                    }
                                },
                                onChangeLocation = { relocatingMount = mount },
                                onUnmount = {
                                    scope.launch {
                                        RemoteMountManager.unmountRemoteFolder(context, mount)
                                            .onSuccess {
                                                Toast.makeText(context, "已卸载 ${mount.displayName}", Toast.LENGTH_SHORT).show()
                                            }
                                            .onFailure { err ->
                                                Toast.makeText(context, err.message ?: "卸载失败", Toast.LENGTH_LONG).show()
                                            }
                                    }
                                }
                            )
                        }
                    }

                    // ==================== 下方：连接部分 ====================
                    item(key = "header_connections") {
                        Text(
                            text = "连接",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(start = 6.dp, top = 8.dp, bottom = 2.dp)
                        )
                    }

                    if (sortedConnections.isEmpty()) {
                        item(key = "empty_connections") {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.surface,
                                tonalElevation = 0.dp
                            ) {
                                Text(
                                    text = "暂无网络连接，点击右上角“+”手动添加局域网中的 SMB 或 FTP 连接",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)
                                )
                            }
                        }
                    } else {
                        items(sortedConnections, key = { "conn:${it.id}" }) { conn ->
                            val status = statusMap[conn.id] ?: ConnectionStatus.DISCONNECTED
                            ConnectionItemRow(
                                connection = conn,
                                status = status,
                                onClick = {
                                    if (conn.manuallyClosed) {
                                        scope.launch { connectionRepository.setManuallyClosed(conn.id, false) }
                                    }
                                    activeConnection = conn.copy(manuallyClosed = false)
                                    remotePath = "/"
                                    remoteEntries = emptyList()
                                    remoteError = null
                                },
                                onCloseConnection = {
                                    statusMap[conn.id] = ConnectionStatus.DISCONNECTED
                                    scope.launch {
                                        connectionRepository.setManuallyClosed(conn.id, true)
                                    }
                                    Toast.makeText(context, "已关闭连接 ${conn.name}", Toast.LENGTH_SHORT).show()
                                },
                                onEditConfig = { editingConnection = conn },
                                onRename = { renamingConnection = conn },
                                onRetryProbe = {
                                    scope.launch {
                                        if (conn.manuallyClosed) {
                                            connectionRepository.setManuallyClosed(conn.id, false)
                                        }
                                        statusMap[conn.id] = ConnectionStatus.CONNECTING
                                        val ok = RemoteFileClient.testConnection(conn).isSuccess
                                        statusMap[conn.id] = if (ok) {
                                            ConnectionStatus.CONNECTED
                                        } else {
                                            ConnectionStatus.DISCONNECTED
                                        }
                                        Toast.makeText(
                                            context,
                                            if (ok) "${conn.name} 连接成功" else "${conn.name} 无法连接",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                },
                                onDelete = { deletingConnection = conn }
                            )
                        }
                    }
                }
            }
        } else {
            // ==================== 2. 远端目录树浏览视图（复用目录树组件与长按覆盖菜单栏） ====================
            Box(modifier = Modifier.fillMaxWidth()) {
                TopAppBar(
                    title = {
                        Text(
                            text = currentConn.name,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    windowInsets = WindowInsets(0),
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background
                    ),
                    navigationIcon = {
                        IconButton(
                            onClick = {
                                activeConnection = null
                                remotePath = "/"
                                remoteEntries = emptyList()
                                remoteError = null
                            }
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "返回连接列表"
                            )
                        }
                    },
                    actions = {
                        IconButton(onClick = { showNewRemoteFolderDialog = true }) {
                            Icon(
                                imageVector = Icons.Outlined.CreateNewFolder,
                                contentDescription = "新建远端文件夹"
                            )
                        }
                    }
                )

                // 长按多选时直接覆盖在顶部栏之上的上方功能栏（左侧叉号 + 右侧全选）
                if (isRemoteSelectionMode) {
                    TopAppBar(
                        windowInsets = WindowInsets(0),
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer
                        ),
                        navigationIcon = {
                            IconButton(onClick = { selectedRemotePaths = emptySet() }) {
                                Icon(imageVector = Icons.Default.Close, contentDescription = "退出多选")
                            }
                        },
                        title = {
                            Text(
                                text = "已选 ${selectedRemotePaths.size} 项",
                                style = MaterialTheme.typography.titleMedium
                            )
                        },
                        actions = {
                            TextButton(
                                onClick = {
                                    selectedRemotePaths = if (allRemoteSelected) {
                                        emptySet()
                                    } else {
                                        remoteEntries.map { it.fullPath }.toSet()
                                    }
                                }
                            ) {
                                Text(if (allRemoteSelected) "取消全选" else "全选")
                            }
                        }
                    )
                }
            }

            val fullDisplayPath = "${currentConn.displayAddress()}$remotePath"
            DirectoryPathBar(
                fullPath = fullDisplayPath,
                canNavigateUp = remotePath != "/",
                onNavigateUp = {
                    val trimmed = remotePath.trimEnd('/')
                    val idx = trimmed.lastIndexOf('/')
                    remotePath = if (idx <= 0) "/" else trimmed.substring(0, idx)
                }
            )

            ReversePullToRefreshBox(
                isRefreshing = isLoadingRemote,
                onRefresh = {
                    hasClipboardFile = ClipboardFileHelper.hasPasteableFileOrFolder(context)
                    remoteRefreshTick += 1
                },
                modifier = Modifier.fillMaxSize()
            ) {
                if (remoteError != null) {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp)
                    ) {
                        item {
                            Box(
                                modifier = Modifier
                                    .fillParentMaxSize()
                                    .padding(horizontal = 28.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(
                                        text = "连接或读取失败",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Text(
                                        text = remoteError.orEmpty(),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Spacer(modifier = Modifier.height(14.dp))
                                    TextButton(onClick = { remoteRefreshTick += 1 }) {
                                        Text("下拉或点击重试")
                                    }
                                }
                            }
                        }
                    }
                } else if (remoteEntries.isEmpty() && !isLoadingRemote) {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp)
                    ) {
                        item {
                            Box(
                                modifier = Modifier
                                    .fillParentMaxSize()
                                    .padding(horizontal = 32.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "当前远端目录为空，下拉可刷新",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(remoteEntries, key = { it.fullPath }) { entry ->
                            val isSelected = entry.fullPath in selectedRemotePaths
                            FileTreeItemCard(
                                name = entry.name,
                                subtitle = if (!entry.isDirectory) formatReadableFileSize(entry.size) else null,
                                icon = if (entry.isDirectory) {
                                    Icons.Rounded.Folder
                                } else {
                                    Icons.AutoMirrored.Outlined.InsertDriveFile
                                },
                                iconTint = if (entry.isDirectory) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                showChevron = entry.isDirectory && !isRemoteSelectionMode,
                                isSelected = isSelected,
                                onClick = {
                                    if (isRemoteSelectionMode) {
                                        selectedRemotePaths = if (isSelected) {
                                            selectedRemotePaths - entry.fullPath
                                        } else {
                                            selectedRemotePaths + entry.fullPath
                                        }
                                    } else if (entry.isDirectory) {
                                        remotePath = entry.fullPath
                                    } else {
                                        downloadingRemoteEntry = entry
                                    }
                                },
                                onLongClick = {
                                    selectedRemotePaths = if (isSelected) {
                                        selectedRemotePaths - entry.fullPath
                                    } else {
                                        selectedRemotePaths + entry.fullPath
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    // ==================== 弹窗：挂载目标目录选择（默认打开快速访问文件夹） ====================
    mountTargetEntry?.let { entry ->
        val conn = activeConnection
        if (conn != null) {
            BuiltInDirectoryPickerDialog(
                mode = DirectoryPickerMode.MOUNT_TARGET,
                allowAllPartitions = settings.runMode == RunMode.ROOT && settings.allowAllPartitions,
                initialPath = mountPickerInitialPath ?: QuickAccessHelper.QUICK_ACCESS_PATH,
                onDismiss = { mountTargetEntry = null },
                onConfirmPaths = { chosen ->
                    val targetLocalDir = chosen.firstOrNull()
                    mountTargetEntry = null
                    selectedRemotePaths = emptySet()
                    if (targetLocalDir.isNullOrBlank()) return@BuiltInDirectoryPickerDialog
                    scope.launch {
                        RemoteMountManager.mountRemoteFolder(
                            context = context,
                            mode = settings.remoteMountMode,
                            connection = conn,
                            entry = entry,
                            localTargetParentDir = targetLocalDir
                        ).onSuccess { msg ->
                            mountResultAlert = "挂载成功（${settings.remoteMountMode.label}）" to msg
                        }.onFailure { err ->
                            mountResultAlert = "挂载失败" to (err.message ?: "无法完成挂载，请检查设置")
                        }
                    }
                }
            )
        }
    }

    // ==================== 弹窗：修改已有挂载的本地位置 ====================
    relocatingMount?.let { mount ->
        val initialParent = File(mount.localTargetDir).parent ?: QuickAccessHelper.QUICK_ACCESS_PATH
        BuiltInDirectoryPickerDialog(
            mode = DirectoryPickerMode.MOUNT_TARGET,
            allowAllPartitions = settings.runMode == RunMode.ROOT && settings.allowAllPartitions,
            initialPath = initialParent,
            onDismiss = { relocatingMount = null },
            onConfirmPaths = { chosen ->
                val newParent = chosen.firstOrNull()
                relocatingMount = null
                if (newParent.isNullOrBlank()) return@BuiltInDirectoryPickerDialog
                val targetConn = connections.firstOrNull { it.id == mount.connectionId }
                scope.launch {
                    RemoteMountManager.updateMountLocation(
                        context = context,
                        record = mount,
                        connection = targetConn,
                        newLocalParentDir = newParent
                    ).onSuccess { msg ->
                        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                    }.onFailure { err ->
                        mountResultAlert = "修改挂载位置失败" to (err.message ?: "无法修改挂载位置")
                    }
                }
            }
        )
    }

    mountResultAlert?.let { (title, message) ->
        AlertDialog(
            onDismissRequest = { mountResultAlert = null },
            title = { Text(title) },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = { mountResultAlert = null }) {
                    Text("确定")
                }
            }
        )
    }

    // ==================== 弹窗：单点远端文件快速下载 ====================
    downloadingRemoteEntry?.let { entry ->
        val conn = activeConnection
        if (conn != null) {
            AlertDialog(
                onDismissRequest = { downloadingRemoteEntry = null },
                title = { Text("下载文件") },
                text = { Text("将“${entry.name}”（${formatReadableFileSize(entry.size)}）下载到本机快速访问目录 Transport？") },
                confirmButton = {
                    TextButton(
                        onClick = {
                            downloadingRemoteEntry = null
                            scope.launch {
                                val destDir = QuickAccessHelper.ensurePhysicalDirectory().getOrElse {
                                    Toast.makeText(context, "无法创建下载目录: ${it.message}", Toast.LENGTH_LONG).show()
                                    return@launch
                                }
                                Toast.makeText(context, "正在下载 ${entry.name}...", Toast.LENGTH_SHORT).show()
                                RemoteFileClient.downloadFile(conn, entry, destDir)
                                    .onSuccess { saved ->
                                        Toast.makeText(context, "已下载到 ${saved.absolutePath}", Toast.LENGTH_LONG).show()
                                    }
                                    .onFailure { err ->
                                        Toast.makeText(context, "下载失败: ${err.message}", Toast.LENGTH_LONG).show()
                                    }
                            }
                        }
                    ) {
                        Text("下载")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { downloadingRemoteEntry = null }) {
                        Text("取消")
                    }
                }
            )
        }
    }

    // ==================== 弹窗：添加/编辑连接 ====================
    if (showAddDialog || editingConnection != null) {
        ConnectionConfigDialog(
            initial = editingConnection,
            onDismiss = {
                showAddDialog = false
                editingConnection = null
            },
            onConfirm = { conn ->
                val isEdit = editingConnection != null
                showAddDialog = false
                editingConnection = null
                scope.launch {
                    if (isEdit) {
                        connectionRepository.updateConnection(conn)
                        Toast.makeText(context, "连接配置已更新", Toast.LENGTH_SHORT).show()
                    } else {
                        connectionRepository.addConnection(conn)
                        Toast.makeText(context, "已添加连接 ${conn.name}", Toast.LENGTH_SHORT).show()
                    }
                    probeTick += 1
                }
            }
        )
    }

    // ==================== 弹窗：修改连接名称 ====================
    renamingConnection?.let { target ->
        var nameInput by remember(target.id) { mutableStateOf(target.name) }
        AlertDialog(
            onDismissRequest = { renamingConnection = null },
            title = { Text("修改连接名称") },
            text = {
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it },
                    label = { Text("连接名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val trimmed = nameInput.trim()
                        if (trimmed.isEmpty()) {
                            Toast.makeText(context, "名称不能为空", Toast.LENGTH_SHORT).show()
                            return@TextButton
                        }
                        renamingConnection = null
                        scope.launch {
                            connectionRepository.renameConnection(target.id, trimmed)
                            Toast.makeText(context, "已修改名称", Toast.LENGTH_SHORT).show()
                        }
                    }
                ) {
                    Text("确定")
                }
            },
            dismissButton = {
                TextButton(onClick = { renamingConnection = null }) {
                    Text("取消")
                }
            }
        )
    }

    // ==================== 弹窗：确认删除连接 ====================
    deletingConnection?.let { target ->
        AlertDialog(
            onDismissRequest = { deletingConnection = null },
            title = { Text("删除连接") },
            text = { Text("确定要删除连接“${target.name}”（${target.displayAddress()}）吗？") },
            confirmButton = {
                TextButton(
                    onClick = {
                        deletingConnection = null
                        scope.launch {
                            connectionRepository.deleteConnection(target.id)
                            Toast.makeText(context, "已删除连接", Toast.LENGTH_SHORT).show()
                        }
                    }
                ) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingConnection = null }) {
                    Text("取消")
                }
            }
        )
    }

    // ==================== 弹窗：新建远端文件夹 ====================
    if (showNewRemoteFolderDialog && activeConnection != null) {
        var folderName by remember { mutableStateOf("") }
        val conn = activeConnection!!
        AlertDialog(
            onDismissRequest = { showNewRemoteFolderDialog = false },
            title = { Text("新建远端文件夹") },
            text = {
                OutlinedTextField(
                    value = folderName,
                    onValueChange = { folderName = it },
                    label = { Text("文件夹名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val clean = folderName.trim()
                        if (clean.isEmpty()) {
                            Toast.makeText(context, "请输入文件夹名称", Toast.LENGTH_SHORT).show()
                            return@TextButton
                        }
                        showNewRemoteFolderDialog = false
                        scope.launch {
                            RemoteFileClient.makeDirectory(conn, remotePath, clean)
                                .onSuccess {
                                    remoteRefreshTick += 1
                                    Toast.makeText(context, "已创建文件夹", Toast.LENGTH_SHORT).show()
                                }
                                .onFailure { err ->
                                    Toast.makeText(context, err.message ?: "创建失败", Toast.LENGTH_LONG).show()
                                }
                        }
                    }
                ) {
                    Text("创建")
                }
            },
            dismissButton = {
                TextButton(onClick = { showNewRemoteFolderDialog = false }) {
                    Text("取消")
                }
            }
        )
    }

    // ==================== 弹窗：移动远端条目 ====================
    if (showMoveRemoteDialog && activeConnection != null) {
        val conn = activeConnection!!
        var targetDirText by remember(remotePath) { mutableStateOf(remotePath) }
        AlertDialog(
            onDismissRequest = { showMoveRemoteDialog = false },
            title = { Text("移动到远端目录") },
            text = {
                OutlinedTextField(
                    value = targetDirText,
                    onValueChange = { targetDirText = it },
                    label = { Text("目标远端目录路径（如 / 或 /Docs）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val dst = targetDirText.trim().ifBlank { "/" }
                        val itemsToMove = selectedRemoteEntries.toList()
                        showMoveRemoteDialog = false
                        selectedRemotePaths = emptySet()
                        scope.launch {
                            var moved = 0
                            for (entry in itemsToMove) {
                                if (RemoteFileClient.moveEntry(conn, entry, dst).isSuccess) {
                                    moved++
                                }
                            }
                            remoteRefreshTick += 1
                            Toast.makeText(context, "已移动 $moved 项到 $dst", Toast.LENGTH_SHORT).show()
                        }
                    }
                ) {
                    Text("移动")
                }
            },
            dismissButton = {
                TextButton(onClick = { showMoveRemoteDialog = false }) {
                    Text("取消")
                }
            }
        )
    }

    // ==================== 弹窗：重命名远端条目 ====================
    renamingRemoteEntry?.let { entry ->
        val conn = activeConnection
        if (conn != null) {
            var newName by remember(entry.fullPath) { mutableStateOf(entry.name) }
            AlertDialog(
                onDismissRequest = { renamingRemoteEntry = null },
                title = { Text("重命名") },
                text = {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        label = { Text("新名称") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            val clean = newName.trim()
                            if (clean.isEmpty()) {
                                Toast.makeText(context, "名称不能为空", Toast.LENGTH_SHORT).show()
                                return@TextButton
                            }
                            renamingRemoteEntry = null
                            selectedRemotePaths = emptySet()
                            scope.launch {
                                RemoteFileClient.renameEntry(conn, entry, clean)
                                    .onSuccess {
                                        remoteRefreshTick += 1
                                        Toast.makeText(context, "重命名成功", Toast.LENGTH_SHORT).show()
                                    }
                                    .onFailure { err ->
                                        Toast.makeText(context, err.message ?: "重命名失败", Toast.LENGTH_LONG).show()
                                    }
                            }
                        }
                    ) {
                        Text("确定")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { renamingRemoteEntry = null }) {
                        Text("取消")
                    }
                }
            )
        }
    }

    // ==================== 弹窗：批量删除远端条目 ====================
    if (showDeleteRemoteDialog && activeConnection != null) {
        val conn = activeConnection!!
        val itemsToDelete = selectedRemoteEntries.toList()
        AlertDialog(
            onDismissRequest = { showDeleteRemoteDialog = false },
            title = { Text("确认删除") },
            text = { Text("确定要从远端删除选中的 ${itemsToDelete.size} 项吗？此操作不可撤销。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteRemoteDialog = false
                        selectedRemotePaths = emptySet()
                        scope.launch {
                            var deleted = 0
                            for (entry in itemsToDelete) {
                                if (RemoteFileClient.deleteEntry(conn, entry).isSuccess) {
                                    deleted++
                                }
                            }
                            remoteRefreshTick += 1
                            Toast.makeText(context, "已删除 $deleted 项", Toast.LENGTH_SHORT).show()
                        }
                    }
                ) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteRemoteDialog = false }) {
                    Text("取消")
                }
            }
        )
    }
}

/**
 * 远端目录树长按多选下方操作栏：样式与高度与配置页保持一致，“移除”替换为“挂载”
 */
@Composable
private fun RemoteSelectionBottomActionBar(
    canCopy: Boolean,
    canPaste: Boolean,
    canMove: Boolean,
    canRename: Boolean,
    canMount: Boolean,
    canDelete: Boolean,
    onCopy: () -> Unit,
    onPaste: () -> Unit,
    onMove: () -> Unit,
    onRename: () -> Unit,
    onMount: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 0.dp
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
            RemoteBottomActionItem(
                icon = Icons.Outlined.ContentCopy,
                label = "复制",
                enabled = canCopy,
                onClick = onCopy,
                modifier = Modifier.weight(1f)
            )
            RemoteBottomActionItem(
                icon = Icons.Outlined.ContentPaste,
                label = "粘贴",
                enabled = canPaste,
                onClick = onPaste,
                modifier = Modifier.weight(1f)
            )
            RemoteBottomActionItem(
                icon = Icons.AutoMirrored.Filled.DriveFileMove,
                label = "移动",
                enabled = canMove,
                onClick = onMove,
                modifier = Modifier.weight(1f)
            )
            RemoteBottomActionItem(
                icon = Icons.Outlined.DriveFileRenameOutline,
                label = "重命名",
                enabled = canRename,
                onClick = onRename,
                modifier = Modifier.weight(1f)
            )
            RemoteBottomActionItem(
                icon = Icons.Outlined.DriveFolderUpload,
                label = "挂载",
                enabled = canMount,
                onClick = onMount,
                modifier = Modifier.weight(1f)
            )
            RemoteBottomActionItem(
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
private fun RemoteBottomActionItem(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isDestructive: Boolean = false
) {
    val contentColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
        isDestructive -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurface
    }
    Column(
        modifier = modifier
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 8.dp)
            .alpha(if (enabled) 1f else 0.55f),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = contentColor,
            modifier = Modifier.size(22.dp)
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            maxLines = 1
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MountItemRow(
    mount: RemoteMountRecord,
    onClick: () -> Unit,
    onChangeLocation: () -> Unit,
    onUnmount: () -> Unit
) {
    var showContextMenu by remember { mutableStateOf(false) }

    Box {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = { showContextMenu = true }
                ),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 0.dp
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.FolderShared,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(28.dp)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = mount.displayName,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                        ) {
                            Text(
                                text = mount.mode.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = mount.localTargetDir,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = "进入已挂载文件夹",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        DropdownMenu(
            expanded = showContextMenu,
            onDismissRequest = { showContextMenu = false }
        ) {
            DropdownMenuItem(
                text = { Text("修改挂载位置") },
                leadingIcon = { Icon(Icons.Outlined.DriveFolderUpload, contentDescription = null) },
                onClick = {
                    showContextMenu = false
                    onChangeLocation()
                }
            )
            DropdownMenuItem(
                text = { Text("卸载") },
                leadingIcon = {
                    Icon(
                        Icons.Outlined.LinkOff,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error
                    )
                },
                onClick = {
                    showContextMenu = false
                    onUnmount()
                }
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ConnectionItemRow(
    connection: RemoteConnection,
    status: ConnectionStatus,
    onClick: () -> Unit,
    onCloseConnection: () -> Unit,
    onEditConfig: () -> Unit,
    onRename: () -> Unit,
    onRetryProbe: () -> Unit,
    onDelete: () -> Unit
) {
    var showContextMenu by remember { mutableStateOf(false) }

    Box {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = { showContextMenu = true }
                ),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 0.dp
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.Lan,
                    contentDescription = null,
                    tint = if (status == ConnectionStatus.CONNECTED) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(28.dp)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = connection.name,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        StatusBadge(status = status)
                    }
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = "${connection.protocol.label} · ${connection.displayAddress()}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = "进入目录树",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // 长按呼出对应连接的右键菜单：连接/关闭连接、调整配置、修改名字、重新检测、删除
        DropdownMenu(
            expanded = showContextMenu,
            onDismissRequest = { showContextMenu = false }
        ) {
            if (status == ConnectionStatus.DISCONNECTED) {
                DropdownMenuItem(
                    text = { Text("连接") },
                    leadingIcon = { Icon(Icons.Outlined.Link, contentDescription = null) },
                    onClick = {
                        showContextMenu = false
                        onRetryProbe()
                    }
                )
            } else {
                DropdownMenuItem(
                    text = { Text("关闭连接") },
                    leadingIcon = { Icon(Icons.Outlined.LinkOff, contentDescription = null) },
                    onClick = {
                        showContextMenu = false
                        onCloseConnection()
                    }
                )
            }
            DropdownMenuItem(
                text = { Text("调整配置") },
                leadingIcon = { Icon(Icons.Outlined.Edit, contentDescription = null) },
                onClick = {
                    showContextMenu = false
                    onEditConfig()
                }
            )
            DropdownMenuItem(
                text = { Text("修改名字") },
                leadingIcon = { Icon(Icons.Outlined.DriveFileRenameOutline, contentDescription = null) },
                onClick = {
                    showContextMenu = false
                    onRename()
                }
            )
            DropdownMenuItem(
                text = { Text("重新检测") },
                leadingIcon = { Icon(Icons.Outlined.Refresh, contentDescription = null) },
                onClick = {
                    showContextMenu = false
                    onRetryProbe()
                }
            )
            DropdownMenuItem(
                text = { Text("删除") },
                leadingIcon = {
                    Icon(
                        Icons.Outlined.DeleteOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error
                    )
                },
                onClick = {
                    showContextMenu = false
                    onDelete()
                }
            )
        }
    }
}

@Composable
private fun StatusBadge(status: ConnectionStatus) {
    val dotColor = when (status) {
        ConnectionStatus.CONNECTED -> Color(0xFF4CAF50)
        ConnectionStatus.CONNECTING -> MaterialTheme.colorScheme.primary
        ConnectionStatus.DISCONNECTED -> MaterialTheme.colorScheme.outline
    }
    val bgColor = when (status) {
        ConnectionStatus.CONNECTED -> Color(0xFF4CAF50).copy(alpha = 0.14f)
        ConnectionStatus.CONNECTING -> MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
        ConnectionStatus.DISCONNECTED -> MaterialTheme.colorScheme.surfaceVariant
    }
    val textColor = when (status) {
        ConnectionStatus.CONNECTED -> Color(0xFF2E7D32)
        ConnectionStatus.CONNECTING -> MaterialTheme.colorScheme.primary
        ConnectionStatus.DISCONNECTED -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = bgColor
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (status == ConnectionStatus.CONNECTING) {
                CircularProgressIndicator(
                    modifier = Modifier.size(10.dp),
                    strokeWidth = 1.5.dp,
                    color = dotColor
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                )
            }
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = status.label,
                style = MaterialTheme.typography.labelSmall,
                color = textColor
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConnectionConfigDialog(
    initial: RemoteConnection?,
    onDismiss: () -> Unit,
    onConfirm: (RemoteConnection) -> Unit
) {
    val context = LocalContext.current
    val isEdit = initial != null

    var protocol by remember(initial) { mutableStateOf(initial?.protocol ?: RemoteProtocol.SMB) }
    var name by remember(initial) { mutableStateOf(initial?.name ?: "") }
    var host by remember(initial) { mutableStateOf(initial?.host ?: "") }
    var portText by remember(initial) {
        mutableStateOf((initial?.port ?: RemoteProtocol.SMB.defaultPort).toString())
    }
    var shareName by remember(initial) { mutableStateOf(initial?.shareName ?: "Transport") }
    var anonymous by remember(initial) { mutableStateOf(initial?.anonymous ?: true) }
    var username by remember(initial) { mutableStateOf(initial?.username ?: "") }
    var password by remember(initial) { mutableStateOf(initial?.password ?: "") }
    var encoding by remember(initial) { mutableStateOf(initial?.encoding ?: FilenameEncoding.UTF_8) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isEdit) "调整连接配置" else "添加网络连接") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    RemoteProtocol.entries.forEachIndexed { index, proto ->
                        SegmentedButton(
                            selected = protocol == proto,
                            onClick = {
                                val oldDefault = protocol.defaultPort.toString()
                                protocol = proto
                                if (portText.isBlank() || portText == oldDefault) {
                                    portText = proto.defaultPort.toString()
                                }
                            },
                            shape = SegmentedButtonDefaults.itemShape(
                                index = index,
                                count = RemoteProtocol.entries.size
                            )
                        ) {
                            Text(proto.label)
                        }
                    }
                }

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("连接名称（可选）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it },
                    label = { Text("主机 IP 或域名（如 192.168.43.1）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = portText,
                    onValueChange = { portText = it.filter(Char::isDigit) },
                    label = { Text("端口（1–65535）") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (protocol == RemoteProtocol.SMB) {
                    OutlinedTextField(
                        value = shareName,
                        onValueChange = { shareName = it },
                        label = { Text("SMB 共享名称") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "匿名访问",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "关闭后使用账号密码登录",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = anonymous,
                        onCheckedChange = { anonymous = it }
                    )
                }

                if (!anonymous) {
                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it },
                        label = { Text("用户名") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("密码") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (protocol == RemoteProtocol.FTP) {
                    Text(
                        text = "文件名编码",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        FilenameEncoding.entries.forEachIndexed { idx, enc ->
                            SegmentedButton(
                                selected = encoding == enc,
                                onClick = { encoding = enc },
                                shape = SegmentedButtonDefaults.itemShape(
                                    index = idx,
                                    count = FilenameEncoding.entries.size
                                )
                            ) {
                                Text(enc.label)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val cleanHost = host.trim()
                    if (cleanHost.isEmpty()) {
                        Toast.makeText(context, "请输入主机地址", Toast.LENGTH_SHORT).show()
                        return@TextButton
                    }
                    val port = portText.toIntOrNull()
                    if (port == null || port !in 1..65535) {
                        Toast.makeText(context, "端口需在 1–65535 之间", Toast.LENGTH_SHORT).show()
                        return@TextButton
                    }
                    if (protocol == RemoteProtocol.SMB && shareName.trim().isEmpty()) {
                        Toast.makeText(context, "请输入 SMB 共享名称", Toast.LENGTH_SHORT).show()
                        return@TextButton
                    }
                    onConfirm(
                        RemoteConnection(
                            id = initial?.id ?: "",
                            name = name.trim().ifBlank { cleanHost },
                            protocol = protocol,
                            host = cleanHost,
                            port = port,
                            shareName = shareName.trim().trim('/', '\\'),
                            anonymous = anonymous,
                            username = username.trim(),
                            password = password,
                            encoding = encoding
                        ).normalized()
                    )
                }
            ) {
                Text(if (isEdit) "保存" else "添加")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        }
    )
}
