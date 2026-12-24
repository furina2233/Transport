package com.lff.transport.core.client

import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.webkit.MimeTypeMap
import com.lff.transport.R
import com.lff.transport.data.model.RemoteEntry
import com.lff.transport.data.model.RemoteMountMode
import com.lff.transport.data.repository.RemoteConnectionRepository
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.FileNotFoundException

/**
 * SAF 文档提供者：将用户在“连接”页通过 SAF 方式挂载的远端文件夹暴露给系统文件选择器与支持 SAF 的应用
 */
class RemoteDocumentsProvider : DocumentsProvider() {

    companion object {
        private const val TYPE_DIR = "D"
        private const val TYPE_FILE = "F"

        private val DEFAULT_ROOT_PROJECTION = arrayOf(
            Root.COLUMN_ROOT_ID,
            Root.COLUMN_FLAGS,
            Root.COLUMN_ICON,
            Root.COLUMN_TITLE,
            Root.COLUMN_SUMMARY,
            Root.COLUMN_DOCUMENT_ID
        )
        private val DEFAULT_DOCUMENT_PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_FLAGS,
            Document.COLUMN_SIZE
        )
    }

    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val ctx = context ?: return MatrixCursor(projection ?: DEFAULT_ROOT_PROJECTION)
        val result = MatrixCursor(projection ?: DEFAULT_ROOT_PROJECTION)
        val mounts = RemoteMountManager.loadMountsSync(ctx)
            .filter { it.mode == RemoteMountMode.SAF }
        for (mount in mounts) {
            result.newRow().apply {
                add(Root.COLUMN_ROOT_ID, mount.id)
                add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_IS_CHILD)
                add(Root.COLUMN_ICON, R.mipmap.ic_launcher)
                add(Root.COLUMN_TITLE, mount.displayName)
                add(Root.COLUMN_SUMMARY, mount.remotePath)
                add(Root.COLUMN_DOCUMENT_ID, encodeDocId(mount.id, true, mount.remotePath))
            }
        }
        return result
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        val ctx = context ?: throw FileNotFoundException("Context unavailable")
        val result = MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION)
        val (mountId, isDir, path) = decodeDocId(documentId)
        val mount = RemoteMountManager.loadMountsSync(ctx).firstOrNull { it.id == mountId }
            ?: throw FileNotFoundException("Mount not found: $mountId")
        val name = if (path == mount.remotePath) {
            mount.displayName
        } else {
            path.trimEnd('/').substringAfterLast('/').ifBlank { mount.displayName }
        }
        result.newRow().apply {
            add(Document.COLUMN_DOCUMENT_ID, documentId)
            add(Document.COLUMN_DISPLAY_NAME, name)
            add(Document.COLUMN_MIME_TYPE, if (isDir) Document.MIME_TYPE_DIR else guessMimeType(name))
            add(Document.COLUMN_LAST_MODIFIED, System.currentTimeMillis())
            add(Document.COLUMN_FLAGS, 0)
            add(Document.COLUMN_SIZE, 0L)
        }
        return result
    }

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>?,
        sortOrder: String?
    ): Cursor {
        val ctx = context ?: throw FileNotFoundException("Context unavailable")
        val result = MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION)
        val (mountId, _, parentPath) = decodeDocId(parentDocumentId)
        val mount = RemoteMountManager.loadMountsSync(ctx).firstOrNull { it.id == mountId }
            ?: throw FileNotFoundException("Mount not found: $mountId")
        val conn = runBlocking {
            RemoteConnectionRepository(ctx.applicationContext).getSnapshot()
                .firstOrNull { it.id == mount.connectionId }
        } ?: throw FileNotFoundException("Connection not found")

        val children = runBlocking {
            RemoteFileClient.listDirectory(conn, parentPath).getOrDefault(emptyList())
        }
        for (entry in children) {
            result.newRow().apply {
                add(Document.COLUMN_DOCUMENT_ID, encodeDocId(mountId, entry.isDirectory, entry.fullPath))
                add(Document.COLUMN_DISPLAY_NAME, entry.name)
                add(
                    Document.COLUMN_MIME_TYPE,
                    if (entry.isDirectory) Document.MIME_TYPE_DIR else guessMimeType(entry.name)
                )
                add(Document.COLUMN_LAST_MODIFIED, entry.lastModified)
                add(Document.COLUMN_FLAGS, 0)
                add(Document.COLUMN_SIZE, entry.size)
            }
        }
        return result
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean {
        val (parentMountId, _, parentPath) = runCatching { decodeDocId(parentDocumentId) }.getOrNull() ?: return false
        val (childMountId, _, childPath) = runCatching { decodeDocId(documentId) }.getOrNull() ?: return false
        if (parentMountId != childMountId) return false
        val normParent = parentPath.trimEnd('/')
        val normChild = childPath.trimEnd('/')
        return normChild == normParent || normChild.startsWith("$normParent/")
    }

    override fun openDocument(
        documentId: String,
        mode: String,
        signal: CancellationSignal?
    ): ParcelFileDescriptor {
        val ctx = context ?: throw FileNotFoundException("Context unavailable")
        val (mountId, _, path) = decodeDocId(documentId)
        val mount = RemoteMountManager.loadMountsSync(ctx).firstOrNull { it.id == mountId }
            ?: throw FileNotFoundException("Mount not found")
        val conn = runBlocking {
            RemoteConnectionRepository(ctx.applicationContext).getSnapshot()
                .firstOrNull { it.id == mount.connectionId }
        } ?: throw FileNotFoundException("Connection not found")

        val fileName = path.trimEnd('/').substringAfterLast('/').ifBlank { "remote_file" }
        val cacheDir = File(ctx.cacheDir, "saf_remote_cache").apply { mkdirs() }
        val entry = RemoteEntry(name = fileName, fullPath = path, isDirectory = false)
        val localFile = runBlocking {
            RemoteFileClient.downloadFile(conn, entry, cacheDir).getOrNull()
        } ?: throw FileNotFoundException("Failed to fetch remote file: $path")
        return ParcelFileDescriptor.open(localFile, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    private fun encodeDocId(mountId: String, isDir: Boolean, remotePath: String): String {
        val type = if (isDir) TYPE_DIR else TYPE_FILE
        return "$mountId|$type|$remotePath"
    }

    private fun decodeDocId(docId: String): Triple<String, Boolean, String> {
        val first = docId.indexOf('|')
        if (first <= 0) throw FileNotFoundException("Invalid docId: $docId")
        val mountId = docId.substring(0, first)
        val rest = docId.substring(first + 1)
        val second = rest.indexOf('|')
        if (second <= 0) {
            // 兼容旧版两段式 docId
            return Triple(mountId, true, rest)
        }
        val type = rest.substring(0, second)
        val path = rest.substring(second + 1)
        return Triple(mountId, type == TYPE_DIR, path)
    }

    private fun guessMimeType(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return if (ext.isNotEmpty()) {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        } else {
            "application/octet-stream"
        }
    }
}
