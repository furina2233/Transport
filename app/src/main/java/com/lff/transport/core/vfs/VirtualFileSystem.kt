package com.lff.transport.core.vfs

import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.documentfile.provider.DocumentFile
import com.lff.transport.core.log.AppLogger
import com.lff.transport.core.root.RootShellHelper
import com.lff.transport.core.shizuku.ShizukuHelper
import com.lff.transport.data.model.AppSettings
import com.lff.transport.data.model.VirtualNode
import com.lff.transport.data.model.VirtualNodeType
import com.topjohnwu.superuser.Shell
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile

/**
 * 虚拟文件系统条目元数据
 */
data class VfsEntry(
    val name: String,
    val virtualPath: String,
    val isDirectory: Boolean,
    val size: Long,
    val lastModified: Long,
    val isWritable: Boolean
)

/**
 * 将配置页定义的虚拟目录树与手机真实目录（原生 File / SAF DocumentFile / ROOT 全分区）统一适配的文件系统
 */
class VirtualFileSystem(
    private val context: Context,
    private val nodesProvider: () -> List<VirtualNode>,
    private val settingsProvider: () -> AppSettings,
    private val allowRootRead: Boolean,
    private val allowShizukuAccess: Boolean = false
) {
    companion object {
        private const val TAG = "VirtualFS"
    }

    private val currentNodes: List<VirtualNode>
        get() = nodesProvider()

    private val readOnly: Boolean
        get() = settingsProvider().readOnly

    private sealed class ResolvedTarget {
        data class VirtualDir(val node: VirtualNode?, val virtualPath: String) : ResolvedTarget()
        data class MappedTarget(
            val mountNode: VirtualNode,
            val mountPath: String,
            val relativeSegments: List<String>,
            val virtualPath: String
        ) : ResolvedTarget()
    }

    /**
     * 规范化虚拟路径（处理 .、.. 与多余斜杠）
     */
    fun normalizePath(basePath: String, target: String): String {
        val raw = if (target.startsWith("/")) target else "${basePath.trimEnd('/')}/$target"
        val stack = ArrayDeque<String>()
        raw.split('/').forEach { seg ->
            when {
                seg.isEmpty() || seg == "." -> Unit
                seg == ".." -> if (stack.isNotEmpty()) stack.removeLast()
                else -> stack.addLast(seg)
            }
        }
        return if (stack.isEmpty()) "/" else "/" + stack.joinToString("/")
    }

    /**
     * 判断指定虚拟路径是否允许写入
     */
    fun isPathWritable(virtualPath: String): Boolean {
        val norm = normalizePath("/", virtualPath)
        val target = resolveTarget(norm) as? ResolvedTarget.MappedTarget ?: return false
        return isMountWritable(target.mountNode)
    }

    private fun isMountWritable(node: VirtualNode): Boolean = !readOnly && node.isRealMapping
    fun getEntry(virtualPath: String): VfsEntry? {
        val norm = normalizePath("/", virtualPath)
        return when (val target = resolveTarget(norm)) {
            is ResolvedTarget.VirtualDir -> VfsEntry(
                name = target.node?.name ?: "/",
                virtualPath = norm,
                isDirectory = true,
                size = 0L,
                lastModified = System.currentTimeMillis(),
                isWritable = false
            )

            is ResolvedTarget.MappedTarget -> resolveMappedEntry(target)
            null -> null
        }
    }

    fun listEntries(virtualPath: String): List<VfsEntry>? {
        val norm = normalizePath("/", virtualPath)
        return when (val target = resolveTarget(norm)) {
            is ResolvedTarget.VirtualDir -> {
                val parentId = target.node?.id
                currentNodes.filter { it.parentId == parentId }
                    .sortedWith(compareBy<VirtualNode> { it.type != VirtualNodeType.VIRTUAL_DIR }.thenBy { it.name.lowercase() })
                    .map { child ->
                        val childPath = if (norm == "/") "/${child.name}" else "$norm/${child.name}"
                        VfsEntry(
                            name = child.name,
                            virtualPath = childPath,
                            isDirectory = true,
                            size = 0L,
                            lastModified = System.currentTimeMillis(),
                            isWritable = isMountWritable(child)
                        )
                    }
            }

            is ResolvedTarget.MappedTarget -> listMappedEntries(target)
            null -> null
        }
    }

    fun openInputStream(virtualPath: String, offset: Long = 0L): InputStream? {
        val norm = normalizePath("/", virtualPath)
        val target = resolveTarget(norm) as? ResolvedTarget.MappedTarget ?: return null
        val realFile = resolveRealFile(target)
        if (realFile != null && realFile.exists() && realFile.isFile && realFile.canRead()) {
            return if (offset > 0L) {
                val raf = RandomAccessFile(realFile, "r")
                raf.seek(offset)
                object : InputStream() {
                    override fun read(): Int = raf.read()
                    override fun read(b: ByteArray, off: Int, len: Int): Int = raf.read(b, off, len)
                    override fun close() = raf.close()
                }
            } else {
                FileInputStream(realFile)
            }
        }

        val docFile = resolveDocumentFile(target)
        if (docFile != null && docFile.exists() && docFile.isFile) {
            val stream = context.contentResolver.openInputStream(docFile.uri) ?: return null
            if (offset > 0L) {
                var remaining = offset
                while (remaining > 0L) {
                    val skipped = stream.skip(remaining)
                    if (skipped <= 0L) break
                    remaining -= skipped
                }
            }
            return stream
        }

        if (allowShizukuAccess && realFile != null) {
            ShizukuHelper.openInputStreamSync(realFile.absolutePath, offset)?.let { return it }
        }

        if (allowRootRead && realFile != null) {
            // ROOT 全分区读取兜底
            val escaped = RootShellHelper.escapeSingleQuotes(realFile.absolutePath)
            val cmd = if (offset > 0L) {
                "tail -c +${offset + 1} '$escaped' 2>/dev/null"
            } else {
                "cat '$escaped' 2>/dev/null"
            }
            val process = runCatching {
                ProcessBuilder("su", "-c", cmd).start()
            }.getOrNull() ?: return null
            return process.inputStream
        }
        return null
    }

    fun openOutputStream(virtualPath: String, append: Boolean = false): OutputStream? {
        val norm = normalizePath("/", virtualPath)
        val target = resolveTarget(norm) as? ResolvedTarget.MappedTarget ?: return null
        if (!isMountWritable(target.mountNode)) return null
        if (target.relativeSegments.isEmpty()) return null

        val realFile = resolveRealFile(target)
        if (realFile != null) {
            val directStream = runCatching {
                realFile.parentFile?.mkdirs()
                FileOutputStream(realFile, append)
            }.onFailure { err ->
                AppLogger.warn(TAG, "直接写入失败 (${realFile.absolutePath}): ${err.message}")
            }.getOrNull()
            if (directStream != null) return directStream
        }

        if (allowShizukuAccess && realFile != null) {
            ShizukuHelper.openOutputStreamSync(realFile.absolutePath, append)?.let { return it }
        }

        val parentTarget = target.copy(
            relativeSegments = target.relativeSegments.dropLast(1),
            virtualPath = norm.substringBeforeLast('/').ifEmpty { "/" }
        )
        val parentDoc = resolveDocumentFile(parentTarget) ?: return null
        val fileName = target.relativeSegments.last()
        val existing = parentDoc.findFile(fileName)
        val fileDoc = existing ?: parentDoc.createFile("application/octet-stream", fileName) ?: return null
        val mode = if (append) "wa" else "w"
        return context.contentResolver.openOutputStream(fileDoc.uri, mode)
    }

    fun makeDirectory(virtualPath: String): Boolean {
        val norm = normalizePath("/", virtualPath)
        val target = resolveTarget(norm) as? ResolvedTarget.MappedTarget ?: return false
        if (!isMountWritable(target.mountNode)) return false
        if (target.relativeSegments.isEmpty()) return false

        val realFile = resolveRealFile(target)
        if (realFile != null) {
            val ok = runCatching { realFile.exists() || realFile.mkdirs() }.getOrDefault(false)
            if (ok) return true
        }

        if (allowShizukuAccess && realFile != null) {
            if (ShizukuHelper.mkdirsSync(realFile.absolutePath)) return true
        }

        val parentTarget = target.copy(
            relativeSegments = target.relativeSegments.dropLast(1),
            virtualPath = norm.substringBeforeLast('/').ifEmpty { "/" }
        )
        val parentDoc = resolveDocumentFile(parentTarget) ?: return false
        return parentDoc.createDirectory(target.relativeSegments.last()) != null
    }

    fun delete(virtualPath: String): Boolean {
        val norm = normalizePath("/", virtualPath)
        val target = resolveTarget(norm) as? ResolvedTarget.MappedTarget ?: return false
        if (!isMountWritable(target.mountNode)) return false
        if (target.relativeSegments.isEmpty()) return false

        val realFile = resolveRealFile(target)
        if (realFile != null && realFile.exists()) {
            val deleted = runCatching { realFile.deleteRecursively() }.getOrDefault(false)
            if (deleted) return true
        }
        if (allowShizukuAccess && realFile != null) {
            if (ShizukuHelper.deleteSync(realFile.absolutePath)) return true
        }
        val docFile = resolveDocumentFile(target) ?: return false
        return docFile.delete()
    }

    fun rename(fromVirtualPath: String, toVirtualPath: String): Boolean {
        val fromTarget = resolveTarget(normalizePath("/", fromVirtualPath)) as? ResolvedTarget.MappedTarget ?: return false
        val toTarget = resolveTarget(normalizePath("/", toVirtualPath)) as? ResolvedTarget.MappedTarget ?: return false
        if (!isMountWritable(fromTarget.mountNode) || !isMountWritable(toTarget.mountNode)) return false
        if (fromTarget.relativeSegments.isEmpty() || toTarget.relativeSegments.isEmpty()) return false

        val fromReal = resolveRealFile(fromTarget)
        val toReal = resolveRealFile(toTarget)
        if (fromReal != null && toReal != null && fromReal.exists()) {
            val renamed = runCatching { fromReal.renameTo(toReal) }.getOrDefault(false)
            if (renamed) return true
        }
        if (allowShizukuAccess && fromReal != null && toReal != null) {
            if (ShizukuHelper.renameSync(fromReal.absolutePath, toReal.absolutePath)) return true
        }
        if (fromTarget.mountNode.id == toTarget.mountNode.id &&
            fromTarget.relativeSegments.dropLast(1) == toTarget.relativeSegments.dropLast(1)
        ) {
            val fromDoc = resolveDocumentFile(fromTarget) ?: return false
            return fromDoc.renameTo(toTarget.relativeSegments.last())
        }
        return false
    }

    private fun resolveTarget(normPath: String): ResolvedTarget? {
        if (normPath == "/") return ResolvedTarget.VirtualDir(null, "/")
        val segments = normPath.trimStart('/').split('/')
        var currentParentId: String? = null
        val consumed = mutableListOf<String>()

        val snapshot = currentNodes
        val byId = snapshot.associateBy { it.id }
        for (i in segments.indices) {
            val seg = segments[i]
            val child = snapshot.firstOrNull { it.parentId == currentParentId && it.name == seg } ?: return null
            consumed += seg
            if (child.isRealMapping) {
                val mountPath = "/" + consumed.joinToString("/")
                val remaining = if (i + 1 < segments.size) segments.subList(i + 1, segments.size) else emptyList()
                return ResolvedTarget.MappedTarget(
                    mountNode = child,
                    mountPath = mountPath,
                    relativeSegments = remaining,
                    virtualPath = normPath
                )
            }
            currentParentId = child.id
        }
        val dirNode = currentParentId?.let { byId[it] }
        return ResolvedTarget.VirtualDir(dirNode, normPath)
    }

    private fun resolveMappedEntry(target: ResolvedTarget.MappedTarget): VfsEntry? {
        val realFile = resolveRealFile(target)
        if (realFile != null && realFile.exists() && (realFile.canRead() || canUseDirectFileApi(realFile))) {
            val name = target.relativeSegments.lastOrNull() ?: target.mountNode.name
            return VfsEntry(
                name = name,
                virtualPath = target.virtualPath,
                isDirectory = realFile.isDirectory,
                size = if (realFile.isFile) realFile.length() else 0L,
                lastModified = realFile.lastModified().takeIf { it > 0L } ?: System.currentTimeMillis(),
                isWritable = isMountWritable(target.mountNode) && realFile.canWrite()
            )
        }

        val doc = resolveDocumentFile(target)
        if (doc != null && doc.exists()) {
            val name = target.relativeSegments.lastOrNull() ?: target.mountNode.name
            return VfsEntry(
                name = name,
                virtualPath = target.virtualPath,
                isDirectory = doc.isDirectory,
                size = if (doc.isFile) doc.length() else 0L,
                lastModified = doc.lastModified().takeIf { it > 0L } ?: System.currentTimeMillis(),
                isWritable = isMountWritable(target.mountNode) && doc.canWrite()
            )
        }

        if (allowShizukuAccess && realFile != null) {
            val meta = ShizukuHelper.statEntrySync(realFile.absolutePath)
            if (meta != null) {
                val name = target.relativeSegments.lastOrNull() ?: target.mountNode.name
                return VfsEntry(
                    name = name,
                    virtualPath = target.virtualPath,
                    isDirectory = meta.isDirectory,
                    size = if (meta.isDirectory) 0L else meta.size,
                    lastModified = meta.lastModified,
                    isWritable = isMountWritable(target.mountNode) && meta.canWrite
                )
            }
        }

        if (allowRootRead && realFile != null) {
            val escaped = RootShellHelper.escapeSingleQuotes(realFile.absolutePath)
            val res = Shell.cmd("stat -c '%F|%s|%Y' '$escaped' 2>/dev/null").exec()
            val line = res.out.firstOrNull() ?: return null
            val parts = line.split('|')
            if (parts.size == 3) {
                val isDir = parts[0].contains("directory")
                val size = parts[1].toLongOrNull() ?: 0L
                val mtime = (parts[2].toLongOrNull() ?: 0L) * 1000L
                val name = target.relativeSegments.lastOrNull() ?: target.mountNode.name
                return VfsEntry(
                    name = name,
                    virtualPath = target.virtualPath,
                    isDirectory = isDir,
                    size = if (isDir) 0L else size,
                    lastModified = if (mtime > 0L) mtime else System.currentTimeMillis(),
                    isWritable = false
                )
            }
        }
        return null
    }

    private fun listMappedEntries(target: ResolvedTarget.MappedTarget): List<VfsEntry>? {
        val realFile = resolveRealFile(target)
        if (realFile != null && realFile.exists() && realFile.isDirectory) {
            val children = realFile.listFiles()
            if (children != null) {
                return children
                    .sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() })
                    .map { child ->
                        VfsEntry(
                            name = child.name,
                            virtualPath = "${target.virtualPath.trimEnd('/')}/${child.name}",
                            isDirectory = child.isDirectory,
                            size = if (child.isFile) child.length() else 0L,
                            lastModified = child.lastModified().takeIf { it > 0L } ?: System.currentTimeMillis(),
                            isWritable = isMountWritable(target.mountNode) && child.canWrite()
                        )
                    }
            }
        }

        val doc = resolveDocumentFile(target)
        if (doc != null && doc.exists() && doc.isDirectory) {
            return doc.listFiles()
                .mapNotNull { child ->
                    val name = child.name ?: return@mapNotNull null
                    VfsEntry(
                        name = name,
                        virtualPath = "${target.virtualPath.trimEnd('/')}/$name",
                        isDirectory = child.isDirectory,
                        size = if (child.isFile) child.length() else 0L,
                        lastModified = child.lastModified().takeIf { it > 0L } ?: System.currentTimeMillis(),
                        isWritable = !readOnly && child.canWrite()
                    )
                }
                .sortedWith(compareBy<VfsEntry> { !it.isDirectory }.thenBy { it.name.lowercase() })
        }

        if (allowShizukuAccess && realFile != null) {
            val entries = ShizukuHelper.listEntriesSync(realFile.absolutePath)
            if (entries != null) {
                return entries
                    .sortedWith(compareBy<com.lff.transport.core.shizuku.ShizukuEntryMeta> { !it.isDirectory }.thenBy { it.name.lowercase() })
                    .map { child ->
                        VfsEntry(
                            name = child.name,
                            virtualPath = "${target.virtualPath.trimEnd('/')}/${child.name}",
                            isDirectory = child.isDirectory,
                            size = if (child.isDirectory) 0L else child.size,
                            lastModified = child.lastModified,
                            isWritable = isMountWritable(target.mountNode) && child.canWrite
                        )
                    }
            }
        }

        if (allowRootRead && realFile != null) {
            val escaped = RootShellHelper.escapeSingleQuotes(realFile.absolutePath)
            val res = Shell.cmd("ls -1Ap '$escaped' 2>/dev/null").exec()
            if (res.isSuccess) {
                return res.out.filter { it.isNotBlank() && it != "./" && it != "../" }.map { raw ->
                    val isDir = raw.endsWith("/")
                    val name = raw.removeSuffix("/")
                    VfsEntry(
                        name = name,
                        virtualPath = "${target.virtualPath.trimEnd('/')}/$name",
                        isDirectory = isDir,
                        size = 0L,
                        lastModified = System.currentTimeMillis(),
                        isWritable = false
                    )
                }.sortedWith(compareBy<VfsEntry> { !it.isDirectory }.thenBy { it.name.lowercase() })
            }
        }
        return null
    }

    private fun resolveRealFile(target: ResolvedTarget.MappedTarget): File? {
        val basePath = target.mountNode.realPath ?: return null
        if (basePath.startsWith("content://")) return null
        var file = File(basePath)
        for (seg in target.relativeSegments) {
            file = File(file, seg)
        }
        return file
    }

    private fun resolveDocumentFile(target: ResolvedTarget.MappedTarget): DocumentFile? {
        val uriStr = target.mountNode.treeUri ?: return null
        var current = DocumentFile.fromTreeUri(context, Uri.parse(uriStr)) ?: return null
        for (seg in target.relativeSegments) {
            current = current.findFile(seg) ?: return null
        }
        return current
    }

    private fun canUseDirectFileApi(dir: File?): Boolean {
        if (dir == null) return false
        return Environment.isExternalStorageManager() && dir.exists() && dir.canWrite()
    }
}
