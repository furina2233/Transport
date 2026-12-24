package com.lff.transport.core.client

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.share.DiskShare
import com.lff.transport.data.model.FilenameEncoding
import com.lff.transport.data.model.RemoteConnection
import com.lff.transport.data.model.RemoteEntry
import com.lff.transport.data.model.RemoteProtocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.Charset
import java.util.EnumSet
import java.util.concurrent.TimeUnit

/**
 * 远程网络文件客户端（统一封装 SMB2/3 与 FTP 协议的连接探测、目录浏览、下载与基础文件管理）
 */
object RemoteFileClient {

    private const val CONNECT_TIMEOUT_MS = 2_500
    private const val READ_TIMEOUT_MS = 5_000

    suspend fun testConnection(conn: RemoteConnection): Result<Unit> = withContext(Dispatchers.IO) {
        when (conn.protocol) {
            RemoteProtocol.SMB -> testSmb(conn)
            RemoteProtocol.FTP -> testFtp(conn)
        }
    }

    suspend fun listDirectory(conn: RemoteConnection, remotePath: String): Result<List<RemoteEntry>> =
        withContext(Dispatchers.IO) {
            when (conn.protocol) {
                RemoteProtocol.SMB -> listSmbDirectory(conn, remotePath)
                RemoteProtocol.FTP -> listFtpDirectory(conn, remotePath)
            }
        }

    suspend fun makeDirectory(conn: RemoteConnection, parentPath: String, name: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            val clean = name.trim().replace('/', '_').replace('\\', '_')
            if (clean.isEmpty() || clean == "." || clean == "..") {
                return@withContext Result.failure(IllegalArgumentException("文件夹名称不合法"))
            }
            val fullPath = joinRemotePath(parentPath, clean)
            when (conn.protocol) {
                RemoteProtocol.SMB -> withSmbShare(conn) { share ->
                    val smbPath = toSmbPath(fullPath)
                    if (share.folderExists(smbPath)) error("目标文件夹已存在")
                    share.mkdir(smbPath)
                }

                RemoteProtocol.FTP -> withFtpSession(conn) { session ->
                    val resp = session.command("MKD $fullPath")
                    if (!resp.startsWith("257") && !resp.startsWith("250")) {
                        error("创建文件夹失败: $resp")
                    }
                }
            }
        }

    suspend fun renameEntry(conn: RemoteConnection, entry: RemoteEntry, newName: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            val clean = newName.trim().replace('/', '_').replace('\\', '_')
            if (clean.isEmpty() || clean == "." || clean == "..") {
                return@withContext Result.failure(IllegalArgumentException("名称不合法"))
            }
            val parent = entry.fullPath.substringBeforeLast('/', "").ifEmpty { "/" }
            val dstPath = joinRemotePath(parent, clean)
            when (conn.protocol) {
                RemoteProtocol.SMB -> withSmbShare(conn) { share ->
                    val srcSmb = toSmbPath(entry.fullPath)
                    val dstSmb = toSmbPath(dstPath)
                    if (entry.isDirectory) {
                        share.openDirectory(
                            srcSmb,
                            EnumSet.of(AccessMask.DELETE, AccessMask.GENERIC_READ),
                            null,
                            SMB2ShareAccess.ALL,
                            SMB2CreateDisposition.FILE_OPEN,
                            null
                        ).use { dir ->
                            dir.rename(dstSmb, false)
                        }
                    } else {
                        share.openFile(
                            srcSmb,
                            EnumSet.of(AccessMask.DELETE, AccessMask.GENERIC_READ),
                            null,
                            SMB2ShareAccess.ALL,
                            SMB2CreateDisposition.FILE_OPEN,
                            null
                        ).use { file ->
                            file.rename(dstSmb, false)
                        }
                    }
                }

                RemoteProtocol.FTP -> withFtpSession(conn) { session ->
                    val r1 = session.command("RNFR ${entry.fullPath}")
                    if (!r1.startsWith("350")) error("重命名失败: $r1")
                    val r2 = session.command("RNTO $dstPath")
                    if (!r2.startsWith("250")) error("重命名失败: $r2")
                }
            }
        }

    suspend fun deleteEntry(conn: RemoteConnection, entry: RemoteEntry): Result<Unit> =
        withContext(Dispatchers.IO) {
            when (conn.protocol) {
                RemoteProtocol.SMB -> withSmbShare(conn) { share ->
                    val smbPath = toSmbPath(entry.fullPath)
                    if (entry.isDirectory) {
                        share.rmdir(smbPath, true)
                    } else {
                        share.rm(smbPath)
                    }
                }

                RemoteProtocol.FTP -> withFtpSession(conn) { session ->
                    val cmd = if (entry.isDirectory) "RMD ${entry.fullPath}" else "DELE ${entry.fullPath}"
                    val resp = session.command(cmd)
                    if (!resp.startsWith("250") && !resp.startsWith("200")) {
                        error("删除失败: $resp")
                    }
                }
            }
        }

    suspend fun downloadFile(conn: RemoteConnection, entry: RemoteEntry, destDir: File): Result<File> =
        withContext(Dispatchers.IO) {
            if (entry.isDirectory) {
                return@withContext Result.failure(IllegalArgumentException("暂仅支持下载单个文件"))
            }
            destDir.mkdirs()
            val targetFile = resolveUniqueFile(destDir, entry.name)
            when (conn.protocol) {
                RemoteProtocol.SMB -> withSmbShare(conn) { share ->
                    share.openFile(
                        toSmbPath(entry.fullPath),
                        EnumSet.of(AccessMask.GENERIC_READ),
                        null,
                        SMB2ShareAccess.ALL,
                        SMB2CreateDisposition.FILE_OPEN,
                        null
                    ).use { remoteFile ->
                        remoteFile.inputStream.use { input ->
                            FileOutputStream(targetFile).use { output ->
                                input.copyTo(output, bufferSize = 64 * 1024)
                                output.flush()
                            }
                        }
                    }
                    targetFile
                }

                RemoteProtocol.FTP -> withFtpSession(conn) { session ->
                    session.command("TYPE I")
                    val dataSocket = session.openPassiveSocket()
                    try {
                        val resp = session.command("RETR ${entry.fullPath}")
                        if (!resp.startsWith("150") && !resp.startsWith("125")) {
                            error("下载失败: $resp")
                        }
                        dataSocket.getInputStream().use { input ->
                            FileOutputStream(targetFile).use { output ->
                                input.copyTo(output, bufferSize = 64 * 1024)
                                output.flush()
                            }
                        }
                        session.readReply()
                    } finally {
                        runCatching { dataSocket.close() }
                    }
                    targetFile
                }
            }
        }

    suspend fun uploadFile(conn: RemoteConnection, localFile: File, targetRemoteDir: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            if (!localFile.exists() || !localFile.isFile) {
                return@withContext Result.failure(IllegalArgumentException("本地源文件不存在"))
            }
            val remotePath = joinRemotePath(targetRemoteDir, localFile.name)
            when (conn.protocol) {
                RemoteProtocol.SMB -> withSmbShare(conn) { share ->
                    share.openFile(
                        toSmbPath(remotePath),
                        EnumSet.of(AccessMask.GENERIC_WRITE),
                        null,
                        SMB2ShareAccess.ALL,
                        SMB2CreateDisposition.FILE_OVERWRITE_IF,
                        null
                    ).use { remoteFile ->
                        localFile.inputStream().use { input ->
                            remoteFile.outputStream.use { output ->
                                input.copyTo(output, bufferSize = 64 * 1024)
                                output.flush()
                            }
                        }
                    }
                }

                RemoteProtocol.FTP -> withFtpSession(conn) { session ->
                    session.command("TYPE I")
                    val dataSocket = session.openPassiveSocket()
                    try {
                        val resp = session.command("STOR $remotePath")
                        if (!resp.startsWith("150") && !resp.startsWith("125")) {
                            error("上传失败: $resp")
                        }
                        localFile.inputStream().use { input ->
                            dataSocket.getOutputStream().use { output ->
                                input.copyTo(output, bufferSize = 64 * 1024)
                                output.flush()
                            }
                        }
                        runCatching { dataSocket.close() }
                        session.readReply()
                    } finally {
                        runCatching { dataSocket.close() }
                    }
                    Unit
                }
            }
        }

    suspend fun moveEntry(conn: RemoteConnection, entry: RemoteEntry, targetRemoteDir: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            val normDir = normalizeRemotePath(targetRemoteDir)
            val dstPath = joinRemotePath(normDir, entry.name)
            if (dstPath == entry.fullPath) return@withContext Result.success(Unit)
            when (conn.protocol) {
                RemoteProtocol.SMB -> withSmbShare(conn) { share ->
                    val srcSmb = toSmbPath(entry.fullPath)
                    val dstSmb = toSmbPath(dstPath)
                    if (entry.isDirectory) {
                        share.openDirectory(
                            srcSmb,
                            EnumSet.of(AccessMask.DELETE, AccessMask.GENERIC_READ),
                            null,
                            SMB2ShareAccess.ALL,
                            SMB2CreateDisposition.FILE_OPEN,
                            null
                        ).use { it.rename(dstSmb, false) }
                    } else {
                        share.openFile(
                            srcSmb,
                            EnumSet.of(AccessMask.DELETE, AccessMask.GENERIC_READ),
                            null,
                            SMB2ShareAccess.ALL,
                            SMB2CreateDisposition.FILE_OPEN,
                            null
                        ).use { it.rename(dstSmb, false) }
                    }
                }

                RemoteProtocol.FTP -> withFtpSession(conn) { session ->
                    val r1 = session.command("RNFR ${entry.fullPath}")
                    if (!r1.startsWith("350")) error("移动失败: $r1")
                    val r2 = session.command("RNTO $dstPath")
                    if (!r2.startsWith("250")) error("移动失败: $r2")
                }
            }
        }

    // ==================== SMB 实现 ====================

    private fun testSmb(conn: RemoteConnection): Result<Unit> = withSmbShare(conn) { share ->
        share.list("")
        Unit
    }

    private fun listSmbDirectory(conn: RemoteConnection, remotePath: String): Result<List<RemoteEntry>> =
        withSmbShare(conn) { share ->
            val smbPath = toSmbPath(remotePath)
            val normParent = normalizeRemotePath(remotePath)
            share.list(smbPath)
                .asSequence()
                .filter { info ->
                    val n = info.fileName
                    n.isNotBlank() && n != "." && n != ".."
                }
                .map { info ->
                    val isDir = (info.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value) != 0L
                    RemoteEntry(
                        name = info.fileName,
                        fullPath = joinRemotePath(normParent, info.fileName),
                        isDirectory = isDir,
                        size = if (isDir) 0L else info.endOfFile,
                        lastModified = info.lastWriteTime.toEpochMillis()
                    )
                }
                .sortedWith(compareBy<RemoteEntry> { !it.isDirectory }.thenBy { it.name.lowercase() })
                .toList()
        }

    private fun <T> withSmbShare(rawConn: RemoteConnection, block: (DiskShare) -> T): Result<T> = runCatching {
        val conn = rawConn.normalized()
        val shareName = conn.shareName.trim().trim('/', '\\')
        if (conn.host.isBlank()) error("主机地址不能为空")
        if (shareName.isEmpty()) error("SMB 共享名称不能为空")

        val config = SmbConfig.builder()
            .withTimeout(4, TimeUnit.SECONDS)
            .withSoTimeout(6, TimeUnit.SECONDS)
            .build()
        val client = SMBClient(config)
        try {
            client.connect(conn.host.trim(), conn.port).use { connection ->
                val auth = if (conn.anonymous) {
                    AuthenticationContext.guest()
                } else {
                    AuthenticationContext(conn.username, conn.password.toCharArray(), "")
                }
                val session = runCatching { connection.authenticate(auth) }.getOrElse { firstErr ->
                    if (conn.anonymous) {
                        connection.authenticate(AuthenticationContext.anonymous())
                    } else {
                        throw firstErr
                    }
                }
                session.use { s ->
                    val share = s.connectShare(shareName) as? DiskShare
                        ?: error("目标共享 $shareName 不是文件共享目录")
                    share.use { block(it) }
                }
            }
        } finally {
            runCatching { client.close() }
        }
    }.recoverCatching { err ->
        throw IllegalStateException(formatSmbErrorMessage(rawConn.normalized(), err), err)
    }

    private fun formatSmbErrorMessage(conn: RemoteConnection, err: Throwable): String {
        val raw = generateSequence(err) { it.cause }
            .mapNotNull { it.message }
            .joinToString(" | ")
        val isAuthOrDenied = raw.contains("STATUS_ACCESS_DENIED", ignoreCase = true) ||
            raw.contains("0xc0000022", ignoreCase = true) ||
            raw.contains("STATUS_LOGON_FAILURE", ignoreCase = true) ||
            raw.contains("0xc000006d", ignoreCase = true) ||
            raw.contains("Authentication failed", ignoreCase = true)
        if (isAuthOrDenied) {
            return if (conn.anonymous) {
                "匿名访问被对方拒绝：Windows 等设备默认开启了密码保护共享。请长按该连接 → 调整配置，关闭“匿名访问”并填写用户名和密码（微软账号请填账号密码而非 PIN 码），或在电脑端关闭密码保护共享。"
            } else {
                "账号认证失败或无权访问：请检查用户名和密码是否正确，并确认该账号拥有共享目录的访问权限。"
            }
        }
        if (raw.contains("STATUS_BAD_NETWORK_NAME", ignoreCase = true) ||
            raw.contains("0xc00000cc", ignoreCase = true)
        ) {
            return "未找到共享名称“${conn.shareName}”：请检查对方共享文件夹名称是否一致。"
        }
        return err.message ?: "SMB 连接失败"
    }

    private fun toSmbPath(remotePath: String): String =
        normalizeRemotePath(remotePath).trim('/').replace('/', '\\')

    // ==================== FTP 实现 ====================

    private fun testFtp(conn: RemoteConnection): Result<Unit> = withFtpSession(conn) { session ->
        val resp = session.command("PWD")
        if (!resp.startsWith("257") && !resp.startsWith("250") && !resp.startsWith("200")) {
            error("FTP 状态异常: $resp")
        }
    }

    private fun listFtpDirectory(conn: RemoteConnection, remotePath: String): Result<List<RemoteEntry>> =
        withFtpSession(conn) { session ->
            val normPath = normalizeRemotePath(remotePath)
            val cwdResp = session.command("CWD $normPath")
            if (!cwdResp.startsWith("250")) {
                error("无法进入目录 $normPath: $cwdResp")
            }
            session.command("TYPE I")
            val dataSocket = session.openPassiveSocket()
            val lines = mutableListOf<String>()
            try {
                val listResp = session.command("LIST")
                if (!listResp.startsWith("150") && !listResp.startsWith("125")) {
                    error("读取目录列表失败: $listResp")
                }
                BufferedReader(InputStreamReader(dataSocket.getInputStream(), session.charset)).use { br ->
                    while (true) {
                        val line = br.readLine() ?: break
                        if (line.isNotBlank()) lines += line
                    }
                }
                session.readReply()
            } finally {
                runCatching { dataSocket.close() }
            }

            lines.mapNotNull { parseFtpListLine(it, normPath) }
                .sortedWith(compareBy<RemoteEntry> { !it.isDirectory }.thenBy { it.name.lowercase() })
        }

    private fun <T> withFtpSession(rawConn: RemoteConnection, block: (FtpSession) -> T): Result<T> = runCatching {
        val conn = rawConn.normalized()
        if (conn.host.isBlank()) error("主机地址不能为空")
        val charset = runCatching { Charset.forName(conn.encoding.charsetName) }.getOrDefault(Charsets.UTF_8)
        val socket = Socket()
        socket.soTimeout = READ_TIMEOUT_MS
        socket.connect(InetSocketAddress(conn.host.trim(), conn.port), CONNECT_TIMEOUT_MS)
        val session = FtpSession(socket, conn.host.trim(), charset)
        try {
            val greeting = session.readReply()
            if (!greeting.startsWith("220")) error("FTP 欢迎响应异常: $greeting")
            if (conn.encoding == FilenameEncoding.UTF_8) {
                runCatching { session.command("OPTS UTF8 ON") }
            }
            val user = if (conn.anonymous) "anonymous" else conn.username.ifBlank { "anonymous" }
            val pass = if (conn.anonymous) "anonymous@transport" else conn.password
            val userResp = session.command("USER $user")
            if (userResp.startsWith("331")) {
                val passResp = session.command("PASS $pass")
                if (!passResp.startsWith("230")) {
                    error("登录认证失败: $passResp")
                }
            } else if (!userResp.startsWith("230")) {
                error("登录认证失败: $userResp")
            }
            block(session)
        } finally {
            runCatching { session.command("QUIT") }
            runCatching { socket.close() }
        }
    }

    private class FtpSession(
        private val socket: Socket,
        private val targetHost: String,
        val charset: Charset
    ) {
        private val reader = BufferedReader(InputStreamReader(socket.getInputStream(), charset))
        private val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), charset))

        fun command(cmd: String): String {
            writer.write(cmd)
            writer.write("\r\n")
            writer.flush()
            return readReply()
        }

        fun readReply(): String {
            val first = reader.readLine() ?: error("连接已断开")
            if (first.length >= 4 && first[3] == '-') {
                val codePrefix = first.substring(0, 3) + " "
                var last = first
                while (true) {
                    val line = reader.readLine() ?: break
                    last = line
                    if (line.startsWith(codePrefix)) break
                }
                return last
            }
            return first
        }

        fun openPassiveSocket(): Socket {
            val resp = command("PASV")
            if (!resp.startsWith("227")) error("进入被动模式失败: $resp")
            val match = Regex("\\((\\d+),(\\d+),(\\d+),(\\d+),(\\d+),(\\d+)\\)").find(resp)
                ?: error("无法解析 PASV 端口: $resp")
            val p1 = match.groupValues[5].toInt()
            val p2 = match.groupValues[6].toInt()
            val dataPort = p1 * 256 + p2
            return Socket().apply {
                soTimeout = READ_TIMEOUT_MS
                connect(InetSocketAddress(targetHost, dataPort), CONNECT_TIMEOUT_MS)
            }
        }
    }

    /**
     * 解析标准 Unix 风格与 Windows 风格的 FTP LIST 行
     */
    private fun parseFtpListLine(line: String, parentPath: String): RemoteEntry? {
        val trimmed = line.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("total ")) return null

        // Unix: drwxr-xr-x 1 owner group 0 Dec 24 12:00 Folder Name
        val unixRegex = Regex("^([dl\\-])[rwxstST\\-]{9}\\s+\\d+\\s+\\S+\\s+\\S+\\s+(\\d+)\\s+\\S+\\s+\\S+\\s+\\S+\\s+(.+)$")
        unixRegex.matchEntire(trimmed)?.let { m ->
            val typeChar = m.groupValues[1]
            val size = m.groupValues[2].toLongOrNull() ?: 0L
            val name = m.groupValues[3].trim()
            if (name.isEmpty() || name == "." || name == "..") return null
            val isDir = typeChar == "d"
            return RemoteEntry(
                name = name,
                fullPath = joinRemotePath(parentPath, name),
                isDirectory = isDir,
                size = if (isDir) 0L else size
            )
        }

        // Windows IIS: 12-24-26 04:00PM <DIR> Folder Name
        val winRegex = Regex("^\\d{2}-\\d{2}-\\d{2,4}\\s+\\d{2}:\\d{2}[AP]M\\s+(<DIR>|\\d+)\\s+(.+)$")
        winRegex.matchEntire(trimmed)?.let { m ->
            val sizeOrDir = m.groupValues[1]
            val name = m.groupValues[2].trim()
            if (name.isEmpty() || name == "." || name == "..") return null
            val isDir = sizeOrDir == "<DIR>"
            return RemoteEntry(
                name = name,
                fullPath = joinRemotePath(parentPath, name),
                isDirectory = isDir,
                size = if (isDir) 0L else (sizeOrDir.toLongOrNull() ?: 0L)
            )
        }
        return null
    }

    private fun normalizeRemotePath(path: String): String {
        val clean = path.replace('\\', '/').trim()
        if (clean.isEmpty() || clean == "/") return "/"
        return "/" + clean.trim('/')
    }

    private fun joinRemotePath(parent: String, name: String): String {
        val normParent = normalizeRemotePath(parent)
        return if (normParent == "/") "/$name" else "$normParent/$name"
    }

    private fun resolveUniqueFile(dir: File, originalName: String): File {
        var candidate = File(dir, originalName)
        if (!candidate.exists()) return candidate
        val dot = originalName.lastIndexOf('.')
        val base = if (dot > 0) originalName.substring(0, dot) else originalName
        val ext = if (dot > 0) originalName.substring(dot) else ""
        var i = 1
        while (candidate.exists()) {
            candidate = File(dir, "${base}_$i$ext")
            i++
        }
        return candidate
    }
}
