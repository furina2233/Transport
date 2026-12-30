package com.lff.transport.ui.configpage

import android.os.Environment
import android.os.FileObserver
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.lff.transport.core.root.RootShellHelper
import com.lff.transport.data.model.VirtualNode
import com.lff.transport.data.model.VirtualNodeType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 内置目录选择器功能枚举
 */
enum class DirectoryPickerMode {
    /** 添加要映射的文件夹（多选勾选框，支持跨目录/递归勾选） */
    MAP_FOLDERS,
    /** 选择复制目标文件夹 */
    COPY_TARGET,
    /** 选择移动目标文件夹 */
    MOVE_TARGET,
    /** 选择远端文件夹的本地挂载目标位置 */
    MOUNT_TARGET,
    /** 选择可执行程序文件 */
    SMB_FILE
}

/**
 * 可复用的应用内置目录选择器弹窗：
 * - 支持传入自定义初始路径（未传时默认为 /storage/emulated/0）
 * - 路径栏左侧始终显示返回按钮，不可返回时自动禁用
 * - 仅在应用前台时通过 FileObserver / 前台轮询热更新目录列表
 */
@Composable
fun BuiltInDirectoryPickerDialog(
    mode: DirectoryPickerMode,
    allowAllPartitions: Boolean,
    initialPath: String? = null,
    onDismiss: () -> Unit,
    onConfirmPaths: (List<String>) -> Unit
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val defaultStorageRoot = remember { Environment.getExternalStorageDirectory().absolutePath }
    val rootBoundary = remember(allowAllPartitions) {
        if (allowAllPartitions) "/" else defaultStorageRoot
    }

    val startPath = remember(defaultStorageRoot, initialPath) {
        initialPath?.takeIf { it.isNotBlank() } ?: defaultStorageRoot
    }
    var currentPath by remember(startPath) { mutableStateOf(startPath) }
    var subDirs by remember { mutableStateOf<List<String>>(emptyList()) }
    var files by remember { mutableStateOf<List<String>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var reloadTick by remember { mutableIntStateOf(0) }
    var selectedPaths by remember { mutableStateOf<Set<String>>(emptySet()) }

    val canGoUp = currentPath != rootBoundary

    LaunchedEffect(currentPath, allowAllPartitions, mode, reloadTick) {
        if (reloadTick == 0) isLoading = true
        val (directories, readableFiles) = withContext(Dispatchers.IO) {
            val entries = File(currentPath).listFiles()
            val visibleFiles = if (mode == DirectoryPickerMode.SMB_FILE) {
                entries?.asSequence()
                    ?.filter { it.isFile && it.canRead() }
                    ?.map { it.name }
                    ?.sortedBy { it.lowercase() }
                    ?.toList()
                    ?: emptyList()
            } else {
                emptyList()
            }
            val direct = entries
                ?.asSequence()
                ?.filter { it.isDirectory }
                ?.map { it.name }
                ?.sortedBy { it.lowercase() }
                ?.toList()
            val visibleDirectories = if (direct != null) {
                direct
            } else if (allowAllPartitions) {
                RootShellHelper.listSubDirectories(currentPath, showHidden = true)
            } else {
                emptyList()
            }
            visibleDirectories to visibleFiles
        }
        subDirs = directories
        files = readableFiles
        isLoading = false
    }

    // 仅在应用处于前台时监听当前浏览目录变更并热更新列表
    LaunchedEffect(lifecycleOwner, currentPath, allowAllPartitions) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val targetDir = File(currentPath)
            if (targetDir.canRead()) {
                val mask = FileObserver.CREATE or FileObserver.DELETE or
                    FileObserver.MOVED_FROM or FileObserver.MOVED_TO
                val changeChannel = Channel<Unit>(Channel.CONFLATED)
                val observer = object : FileObserver(targetDir, mask) {
                    override fun onEvent(event: Int, path: String?) {
                        changeChannel.trySend(Unit)
                    }
                }
                observer.startWatching()
                try {
                    for (signal in changeChannel) {
                        delay(200L)
                        reloadTick += 1
                    }
                } finally {
                    observer.stopWatching()
                    changeChannel.close()
                }
            } else if (allowAllPartitions) {
                while (isActive) {
                    delay(2000L)
                    reloadTick += 1
                }
            }
        }
    }

    val titleText = when (mode) {
        DirectoryPickerMode.MAP_FOLDERS -> "选择要映射的文件夹"
        DirectoryPickerMode.COPY_TARGET -> "选择复制目标位置"
        DirectoryPickerMode.MOVE_TARGET -> "选择移动目标位置"
        DirectoryPickerMode.MOUNT_TARGET -> "选择挂载目标位置"
        DirectoryPickerMode.SMB_FILE -> "选择 smbd 文件"
    }
    val confirmLabel = when (mode) {
        DirectoryPickerMode.MAP_FOLDERS -> if (selectedPaths.isNotEmpty()) "确认 (${selectedPaths.size})" else "确认"
        DirectoryPickerMode.COPY_TARGET -> "复制到此处"
        DirectoryPickerMode.MOVE_TARGET -> "移动到此处"
        DirectoryPickerMode.MOUNT_TARGET -> "挂载到此处"
        DirectoryPickerMode.SMB_FILE -> ""
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(titleText) },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                // 路径栏：左侧始终显示返回按钮，不可返回时禁用
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        enabled = canGoUp,
                        onClick = {
                            val parent = currentPath.trimEnd('/').substringBeforeLast('/')
                            currentPath = when {
                                allowAllPartitions -> parent.ifBlank { "/" }
                                parent.length < rootBoundary.length -> rootBoundary
                                else -> parent
                            }
                            reloadTick = 0
                        },
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回上一级"
                        )
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = currentPath,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        modifier = Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState())
                    )
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))

                if (isLoading) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("正在读取目录...", style = MaterialTheme.typography.bodySmall)
                    }
                } else if (subDirs.isEmpty() && files.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = when (mode) {
                                DirectoryPickerMode.MAP_FOLDERS -> "当前目录下无子文件夹"
                                DirectoryPickerMode.SMB_FILE -> "当前目录下无可读文件或子目录"
                                else -> "无子目录，可直接选择当前位置"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 300.dp)
                    ) {
                        items(subDirs, key = { "dir:$it" }) { dirName ->
                            val childPath = if (currentPath == "/") {
                                "/$dirName"
                            } else {
                                "${currentPath.trimEnd('/')}/$dirName"
                            }
                            val checked = childPath in selectedPaths

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (mode == DirectoryPickerMode.MAP_FOLDERS) {
                                    Checkbox(
                                        checked = checked,
                                        onCheckedChange = { isChecked ->
                                            selectedPaths = if (isChecked) {
                                                selectedPaths + childPath
                                            } else {
                                                selectedPaths - childPath
                                            }
                                        },
                                        modifier = Modifier.size(38.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                }
                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clickable {
                                            currentPath = childPath
                                            reloadTick = 0
                                        }
                                        .padding(vertical = 8.dp, horizontal = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Folder,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Text(
                                        text = dirName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                        items(files, key = { "file:$it" }) { fileName ->
                            val filePath = File(currentPath, fileName).path
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onConfirmPaths(listOf(filePath)) }
                                    .padding(vertical = 8.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.InsertDriveFile,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = fileName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (mode != DirectoryPickerMode.SMB_FILE) {
                TextButton(
                    enabled = mode != DirectoryPickerMode.MAP_FOLDERS || selectedPaths.isNotEmpty(),
                    onClick = {
                        if (mode == DirectoryPickerMode.MAP_FOLDERS) {
                            onConfirmPaths(selectedPaths.sorted())
                        } else {
                            onConfirmPaths(listOf(currentPath))
                        }
                    }
                ) {
                    Text(confirmLabel)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        }
    )
}

/**
 * 虚拟目录目标选择器（用于普通虚拟文件夹与快速访问文件夹在配置页虚拟树中复制或移动）
 */
@Composable
fun VirtualDirPickerDialog(
    mode: DirectoryPickerMode,
    nodes: List<VirtualNode>,
    excludedNodeIds: Set<String>,
    onDismiss: () -> Unit,
    onConfirmTarget: (targetParentId: String?) -> Unit
) {
    val nodeById = remember(nodes) { nodes.associateBy { it.id } }
    var currentDirId by remember { mutableStateOf<String?>(null) }

    val currentPath = remember(currentDirId, nodeById) {
        val parts = mutableListOf<String>()
        var cur = currentDirId?.let { nodeById[it] }
        while (cur != null) {
            parts += cur.name
            cur = cur.parentId?.let { nodeById[it] }
        }
        if (parts.isEmpty()) "/" else "/" + parts.asReversed().joinToString("/")
    }

    val childVirtualDirs = remember(nodes, currentDirId, excludedNodeIds) {
        nodes.filter {
            it.parentId == currentDirId &&
                it.type == VirtualNodeType.VIRTUAL_DIR &&
                it.id !in excludedNodeIds
        }.sortedBy { it.name.lowercase() }
    }

    val titleText = if (mode == DirectoryPickerMode.COPY_TARGET) "复制到虚拟目录" else "移动到虚拟目录"
    val confirmText = if (mode == DirectoryPickerMode.COPY_TARGET) "复制到此处" else "移动到此处"

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(titleText) },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        enabled = currentDirId != null,
                        onClick = { currentDirId = nodeById[currentDirId]?.parentId },
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回上一级"
                        )
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = currentPath,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        modifier = Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState())
                    )
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))

                if (childVirtualDirs.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(160.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "无子虚拟目录，可直接选择当前位置",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 260.dp)
                    ) {
                        items(childVirtualDirs, key = { it.id }) { dir ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { currentDirId = dir.id }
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
                                Text(text = dir.name, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirmTarget(currentDirId) }) {
                Text(confirmText)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        }
    )
}
