package com.lff.transport.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.lff.transport.data.model.VirtualNode
import com.lff.transport.data.model.VirtualNodeType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import java.util.UUID

private val Context.virtualTreeDataStore: DataStore<Preferences> by preferencesDataStore(name = "transport_virtual_tree")

/**
 * 配置页虚拟目录树持久化仓库
 */
class VirtualTreeRepository(private val context: Context) {

    private val json = Json { ignoreUnknownKeys = true }
    private val nodesKey = stringPreferencesKey("virtual_nodes_json")

    val nodesFlow: Flow<List<VirtualNode>> = context.virtualTreeDataStore.data.map { prefs ->
        val raw = prefs[nodesKey] ?: return@map emptyList()
        runCatching { json.decodeFromString<List<VirtualNode>>(raw) }.getOrDefault(emptyList())
    }

    suspend fun getNodesSnapshot(): List<VirtualNode> = nodesFlow.first()

    /**
     * 在指定父目录下新建普通虚拟文件夹
     */
    suspend fun addVirtualFolder(parentId: String?, name: String): Result<VirtualNode> {
        val cleanName = name.trim()
        if (cleanName.isEmpty() || cleanName.contains('/') || cleanName.contains('\\')) {
            return Result.failure(IllegalArgumentException("文件夹名称不能为空且不能包含斜杠"))
        }
        var created: VirtualNode? = null
        var duplicate = false
        context.virtualTreeDataStore.edit { prefs ->
            val current = decodeNodes(prefs[nodesKey])
            if (current.any { it.parentId == parentId && it.name.equals(cleanName, ignoreCase = true) }) {
                duplicate = true
                return@edit
            }
            val node = VirtualNode(
                id = UUID.randomUUID().toString(),
                parentId = parentId,
                name = cleanName,
                type = VirtualNodeType.VIRTUAL_DIR
            )
            created = node
            prefs[nodesKey] = json.encodeToString(current + node)
        }
        return when {
            duplicate -> Result.failure(IllegalStateException("当前目录下已存在同名文件夹"))
            created != null -> Result.success(created)
            else -> Result.failure(IllegalStateException("创建文件夹失败"))
        }
    }

    /**
     * 在指定父目录下添加映射文件夹（支持 SAF URI 或 ROOT 真实路径）
     */
    suspend fun addMappedFolder(
        parentId: String?,
        name: String,
        treeUri: String?,
        realPath: String
    ): Result<VirtualNode> {
        val baseName = name.trim().ifEmpty { "共享目录" }
        var created: VirtualNode? = null
        context.virtualTreeDataStore.edit { prefs ->
            val current = decodeNodes(prefs[nodesKey])
            var finalName = baseName
            var suffix = 1
            while (current.any { it.parentId == parentId && it.name.equals(finalName, ignoreCase = true) }) {
                finalName = "${baseName}_$suffix"
                suffix++
            }
            val node = VirtualNode(
                id = UUID.randomUUID().toString(),
                parentId = parentId,
                name = finalName,
                type = VirtualNodeType.MAPPED_DIR,
                treeUri = treeUri,
                realPath = realPath
            )
            created = node
            prefs[nodesKey] = json.encodeToString(current + node)
        }
        return created?.let { Result.success(it) }
            ?: Result.failure(IllegalStateException("添加映射文件夹失败"))
    }

    /**
     * 在指定父目录下添加快速访问文件夹（路径固定为 /storage/emulated/0/Transport）
     * 若当前位置已存在该快速访问节点，直接返回已有节点不重复创建
     */
    suspend fun ensureQuickAccessFolder(
        parentId: String?,
        realPath: String = "/storage/emulated/0/Transport"
    ): Pair<VirtualNode, Boolean> {
        var resultNode: VirtualNode? = null
        var newlyCreated = false
        context.virtualTreeDataStore.edit { prefs ->
            val current = decodeNodes(prefs[nodesKey])
            val existing = current.firstOrNull {
                it.parentId == parentId &&
                    (it.type == VirtualNodeType.QUICK_ACCESS_DIR || it.realPath == realPath)
            }
            if (existing != null) {
                resultNode = existing
                newlyCreated = false
                return@edit
            }
            var finalName = "Transport"
            var suffix = 1
            while (current.any { it.parentId == parentId && it.name.equals(finalName, ignoreCase = true) }) {
                finalName = "Transport_$suffix"
                suffix++
            }
            val node = VirtualNode(
                id = UUID.randomUUID().toString(),
                parentId = parentId,
                name = finalName,
                type = VirtualNodeType.QUICK_ACCESS_DIR,
                treeUri = null,
                realPath = realPath
            )
            resultNode = node
            newlyCreated = true
            prefs[nodesKey] = json.encodeToString(current + node)
        }
        return resultNode!! to newlyCreated
    }

    /**
     * 重命名节点
     */
    suspend fun renameNode(nodeId: String, newName: String): Result<Unit> {
        val cleanName = newName.trim()
        if (cleanName.isEmpty() || cleanName.contains('/') || cleanName.contains('\\')) {
            return Result.failure(IllegalArgumentException("名称不能为空且不能包含斜杠"))
        }
        var duplicate = false
        context.virtualTreeDataStore.edit { prefs ->
            val current = decodeNodes(prefs[nodesKey])
            val target = current.firstOrNull { it.id == nodeId } ?: return@edit
            if (current.any {
                    it.id != nodeId &&
                        it.parentId == target.parentId &&
                        it.name.equals(cleanName, ignoreCase = true)
                }
            ) {
                duplicate = true
                return@edit
            }
            val updated = current.map {
                if (it.id == nodeId) it.copy(name = cleanName) else it
            }
            prefs[nodesKey] = json.encodeToString(updated)
        }
        return if (duplicate) {
            Result.failure(IllegalStateException("当前目录下已存在同名项"))
        } else {
            Result.success(Unit)
        }
    }

    /**
     * 递归删除节点及其所有子节点
     */
    suspend fun deleteNode(nodeId: String) {
        deleteNodes(setOf(nodeId))
    }

    /**
     * 批量递归删除多个节点及其子节点
     */
    suspend fun deleteNodes(nodeIds: Set<String>) {
        if (nodeIds.isEmpty()) return
        context.virtualTreeDataStore.edit { prefs ->
            val current = decodeNodes(prefs[nodesKey])
            val toDelete = mutableSetOf<String>()
            fun collect(id: String) {
                toDelete.add(id)
                current.filter { it.parentId == id }.forEach { collect(it.id) }
            }
            nodeIds.forEach { collect(it) }
            val remaining = current.filterNot { it.id in toDelete }
            prefs[nodesKey] = json.encodeToString(remaining)
        }
    }

    /**
     * 将选中的虚拟节点及其子树复制到目标虚拟目录
     */
    suspend fun copyNodes(nodeIds: Set<String>, targetParentId: String?): Result<Int> {
        if (nodeIds.isEmpty()) return Result.success(0)
        var copiedTopCount = 0
        context.virtualTreeDataStore.edit { prefs ->
            val current = decodeNodes(prefs[nodesKey]).toMutableList()
            val byId = current.associateBy { it.id }

            fun isDescendant(ancestorId: String, candidateId: String?): Boolean {
                var cur = candidateId
                while (cur != null) {
                    if (cur == ancestorId) return true
                    cur = byId[cur]?.parentId
                }
                return false
            }

            fun cloneSubtree(orig: VirtualNode, newParentId: String?, topLevel: Boolean) {
                val baseName = orig.name
                var finalName = baseName
                if (topLevel) {
                    var suffix = 1
                    while (current.any { it.parentId == newParentId && it.name.equals(finalName, ignoreCase = true) }) {
                        finalName = "${baseName}_$suffix"
                        suffix++
                    }
                }
                val newId = UUID.randomUUID().toString()
                current += orig.copy(id = newId, parentId = newParentId, name = finalName)
                byId.values.filter { it.parentId == orig.id }.forEach { child ->
                    cloneSubtree(child, newId, topLevel = false)
                }
            }

            for (id in nodeIds) {
                val node = byId[id] ?: continue
                if (isDescendant(node.id, targetParentId)) continue
                cloneSubtree(node, targetParentId, topLevel = true)
                copiedTopCount++
            }
            prefs[nodesKey] = json.encodeToString(current)
        }
        return Result.success(copiedTopCount)
    }

    /**
     * 将选中的虚拟节点移动到目标虚拟目录
     */
    suspend fun moveNodes(nodeIds: Set<String>, targetParentId: String?): Result<Int> {
        if (nodeIds.isEmpty()) return Result.success(0)
        var movedCount = 0
        context.virtualTreeDataStore.edit { prefs ->
            val current = decodeNodes(prefs[nodesKey]).toMutableList()
            val byId = current.associateBy { it.id }

            fun isDescendant(ancestorId: String, candidateId: String?): Boolean {
                var cur = candidateId
                while (cur != null) {
                    if (cur == ancestorId) return true
                    cur = byId[cur]?.parentId
                }
                return false
            }

            for (id in nodeIds) {
                val idx = current.indexOfFirst { it.id == id }
                if (idx < 0) continue
                val node = current[idx]
                if (node.parentId == targetParentId || isDescendant(node.id, targetParentId)) continue
                var finalName = node.name
                var suffix = 1
                while (current.any {
                        it.id != node.id &&
                            it.parentId == targetParentId &&
                            it.name.equals(finalName, ignoreCase = true)
                    }
                ) {
                    finalName = "${node.name}_$suffix"
                    suffix++
                }
                current[idx] = node.copy(parentId = targetParentId, name = finalName)
                movedCount++
            }
            prefs[nodesKey] = json.encodeToString(current)
        }
        return Result.success(movedCount)
    }

    private fun decodeNodes(raw: String?): List<VirtualNode> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<VirtualNode>>(raw) }.getOrDefault(emptyList())
    }
}
