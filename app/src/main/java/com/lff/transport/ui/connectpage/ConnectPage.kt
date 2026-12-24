package com.lff.transport.ui.connectpage

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.rounded.Folder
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lff.transport.core.client.RemoteFileClient
import com.lff.transport.core.vfs.QuickAccessHelper
import com.lff.transport.data.model.FilenameEncoding
import com.lff.transport.data.model.RemoteConnection
import com.lff.transport.data.model.RemoteEntry
import com.lff.transport.data.model.RemoteProtocol
import com.lff.transport.data.repository.RemoteConnectionRepository
import com.lff.transport.ui.components.DirectoryPathBar
import com.lff.transport.ui.components.FileTreeItemCard
import com.lff.transport.ui.components.ReversePullToRefreshBox
import com.lff.transport.ui.components.formatReadableFileSize
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class ConnectionStatus(val label: String, val sortRank: Int) {
    CONNECTED("已连接", 0),
    CONNECTING("检测中", 1),
    DISCONNECTED("未连接", 2)
}

/**
 * 连接页：管理手动添加的局域网 SMB/FTP 连接（已连接在前，未连接在后），
 * 支持长按弹出右键菜单调整配置、重命名与删除，点击后复用目录树组件浏览远端文件。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectPage(
    connections: List<RemoteConnection>,
    connectionRepository: RemoteConnectionRepository,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // 当前各连接的在线状态映射
    val statusMap = remember { mutableStateMapOf<String, ConnectionStatus>() }
    var probeTick by remember { mutableIntStateOf(0) }
    var isProbingAll by remember { mutableStateOf(false) }

    // 当前已进入的远端连接及目录路径
    var activeConnection by remember { mutableStateOf<RemoteConnection?>(null) }
    var remotePath by remember { mutableStateOf("/") }
    var remoteEntries by remember { mutableStateOf<List<RemoteEntry>>(emptyList()) }
    var remoteError by remember { mutableStateOf<String?>(null) }
    var isLoadingRemote by remember { mutableStateOf(false) }
    var remoteRefreshTick by remember { mutableIntStateOf(0) }

    // 弹窗状态
    var showAddDialog by remember { mutableStateOf(false) }
    var editingConnection by remember { mutableStateOf<RemoteConnection?>(null) }
    var renamingConnection by remember { mutableStateOf<RemoteConnection?>(null) }
    var deletingConnection by remember { mutableStateOf<RemoteConnection?>(null) }
    var showNewRemoteFolderDialog by remember { mutableStateOf(false) }
    var renamingRemoteEntry by remember { mutableStateOf<RemoteEntry?>(null) }
    var deletingRemoteEntry by remember { mutableStateOf<RemoteEntry?>(null) }

    // 同步连接列表变更（若当前打开的连接被删或编辑，及时更新）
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
            } else if (updated != active) {
                activeConnection = updated
                remoteRefreshTick += 1
            }
        }
    }

    // 并发探测全部已保存连接的可用状态
    LaunchedEffect(connections, probeTick) {
        if (connections.isEmpty()) {
            isProbingAll = false
            return@LaunchedEffect
        }
        val startAt = System.currentTimeMillis()
        try {
            connections.forEach { conn ->
                if (statusMap[conn.id] == null || probeTick > 0) {
                    statusMap[conn.id] = ConnectionStatus.CONNECTING
                }
            }
            val results = connections.map { conn ->
                async {
                    val ok = RemoteFileClient.testConnection(conn).isSuccess
                    conn.id to if (ok) ConnectionStatus.CONNECTED else ConnectionStatus.DISCONNECTED
                }
            }.awaitAll()
            results.forEach { (id, status) ->
                statusMap[id] = status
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

    // 返回键：在远端目录树中逐级返回，根目录返回连接列表
    BackHandler(enabled = activeConnection != null) {
        if (remotePath != "/") {
            val trimmed = remotePath.trimEnd('/')
            val idx = trimmed.lastIndexOf('/')
            remotePath = if (idx <= 0) "/" else trimmed.substring(0, idx)
        } else {
            activeConnection = null
            remotePath = "/"
            remoteEntries = emptyList()
            remoteError = null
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
                    isProbingAll = true
                    probeTick += 1
                },
                modifier = Modifier.fillMaxSize()
            ) {
                if (sortedConnections.isEmpty()) {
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
                                    text = "暂无网络连接，点击右上角“+”手动添加局域网中的 SMB 或 FTP 连接",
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
                        items(sortedConnections, key = { it.id }) { conn ->
                            val status = statusMap[conn.id] ?: ConnectionStatus.DISCONNECTED
                            ConnectionItemRow(
                                connection = conn,
                                status = status,
                                onClick = {
                                    activeConnection = conn
                                    remotePath = "/"
                                    remoteEntries = emptyList()
                                    remoteError = null
                                },
                                onEditConfig = { editingConnection = conn },
                                onRename = { renamingConnection = conn },
                                onRetryProbe = {
                                    scope.launch {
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
            // ==================== 2. 远端目录树浏览视图（复用目录树组件） ====================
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
                onRefresh = { remoteRefreshTick += 1 },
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
                            var showEntryMenu by remember { mutableStateOf(false) }
                            Box {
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
                                    showChevron = entry.isDirectory,
                                    onClick = {
                                        if (entry.isDirectory) {
                                            remotePath = entry.fullPath
                                        } else {
                                            showEntryMenu = true
                                        }
                                    },
                                    onLongClick = { showEntryMenu = true }
                                )

                                DropdownMenu(
                                    expanded = showEntryMenu,
                                    onDismissRequest = { showEntryMenu = false }
                                ) {
                                    if (!entry.isDirectory) {
                                        DropdownMenuItem(
                                            text = { Text("下载到本机 Transport") },
                                            leadingIcon = {
                                                Icon(Icons.Outlined.Download, contentDescription = null)
                                            },
                                            onClick = {
                                                showEntryMenu = false
                                                scope.launch {
                                                    val destDir = QuickAccessHelper.ensurePhysicalDirectory()
                                                        .getOrElse {
                                                            Toast.makeText(
                                                                context,
                                                                "无法创建下载目录: ${it.message}",
                                                                Toast.LENGTH_LONG
                                                            ).show()
                                                            return@launch
                                                        }
                                                    Toast.makeText(context, "正在下载 ${entry.name}...", Toast.LENGTH_SHORT).show()
                                                    RemoteFileClient.downloadFile(currentConn, entry, destDir)
                                                        .onSuccess { saved ->
                                                            Toast.makeText(
                                                                context,
                                                                "已下载到 ${saved.absolutePath}",
                                                                Toast.LENGTH_LONG
                                                            ).show()
                                                        }
                                                        .onFailure { err ->
                                                            Toast.makeText(
                                                                context,
                                                                "下载失败: ${err.message}",
                                                                Toast.LENGTH_LONG
                                                            ).show()
                                                        }
                                                }
                                            }
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text("重命名") },
                                        leadingIcon = {
                                            Icon(Icons.Outlined.DriveFileRenameOutline, contentDescription = null)
                                        },
                                        onClick = {
                                            showEntryMenu = false
                                            renamingRemoteEntry = entry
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
                                            showEntryMenu = false
                                            deletingRemoteEntry = entry
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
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

    // ==================== 弹窗：删除远端条目 ====================
    deletingRemoteEntry?.let { entry ->
        val conn = activeConnection
        if (conn != null) {
            AlertDialog(
                onDismissRequest = { deletingRemoteEntry = null },
                title = { Text("确认删除") },
                text = { Text("确定要从远端删除“${entry.name}”吗？此操作不可撤销。") },
                confirmButton = {
                    TextButton(
                        onClick = {
                            deletingRemoteEntry = null
                            scope.launch {
                                RemoteFileClient.deleteEntry(conn, entry)
                                    .onSuccess {
                                        remoteRefreshTick += 1
                                        Toast.makeText(context, "已删除", Toast.LENGTH_SHORT).show()
                                    }
                                    .onFailure { err ->
                                        Toast.makeText(context, err.message ?: "删除失败", Toast.LENGTH_LONG).show()
                                    }
                            }
                        }
                    ) {
                        Text("删除", color = MaterialTheme.colorScheme.error)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { deletingRemoteEntry = null }) {
                        Text("取消")
                    }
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

        // 长按呼出对应连接的右键菜单：调整配置、修改名字、重新检测、删除
        DropdownMenu(
            expanded = showContextMenu,
            onDismissRequest = { showContextMenu = false }
        ) {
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
                        )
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
