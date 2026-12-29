package com.lff.transport.core.server

import com.lff.transport.core.log.AppLogger
import com.lff.transport.core.vfs.VfsEntry
import com.lff.transport.core.vfs.VirtualFileSystem
import com.lff.transport.data.model.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.Charset
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicInteger

/**
 * 面向局域网与 Windows 文件资源管理器优化的轻量级协程 FTP 服务端
 */
class FtpShareServer(
    private val bindIp: String,
    private val port: Int,
    private val settingsProvider: () -> AppSettings,
    private val vfs: VirtualFileSystem,
    private val onClientCountChanged: (Int) -> Unit,
    private val onActivity: () -> Unit
) {
    companion object {
        private const val TAG = "FtpServer"
    }

    private val settings: AppSettings
        get() = settingsProvider()

    private var serverSocket: ServerSocket? = null
    private var scope: CoroutineScope? = null
    private var acceptJob: Job? = null
    private val clientCount = AtomicInteger(0)
    private val activeClientSockets = java.util.concurrent.ConcurrentHashMap.newKeySet<Socket>()
    private val activePassiveSockets = java.util.concurrent.ConcurrentHashMap.newKeySet<ServerSocket>()
    private val activeDataSockets = java.util.concurrent.ConcurrentHashMap.newKeySet<Socket>()

    fun start() {
        val socket = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(bindIp, port))
        }
        serverSocket = socket
        val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = serverScope
        AppLogger.info(TAG, "FTP 服务已启动，监听 $bindIp:$port（编码=${settings.filenameEncoding.label}, 只读=${settings.readOnly}）")

        acceptJob = serverScope.launch {
            while (isActive && !socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                activeClientSockets.add(client)
                onActivity()
                val count = clientCount.incrementAndGet()
                onClientCountChanged(count)
                launch {
                    try {
                        handleClient(client)
                    } catch (e: Exception) {
                        AppLogger.warn(TAG, "客户端连接结束 (${client.inetAddress?.hostAddress}): ${e.message}")
                    } finally {
                        activeClientSockets.remove(client)
                        runCatching { client.close() }
                        val left = clientCount.decrementAndGet().coerceAtLeast(0)
                        onClientCountChanged(left)
                    }
                }
            }
        }
    }

    fun stop() {
        runCatching { serverSocket?.close() }
        serverSocket = null
        activePassiveSockets.forEach { runCatching { it.close() } }
        activePassiveSockets.clear()
        activeDataSockets.forEach { runCatching { it.close() } }
        activeDataSockets.clear()
        activeClientSockets.forEach { runCatching { it.close() } }
        activeClientSockets.clear()
        acceptJob?.cancel()
        scope?.cancel()
        scope = null
        clientCount.set(0)
        onClientCountChanged(0)
        AppLogger.info(TAG, "FTP 服务已停止")
    }

    private fun handleClient(socket: Socket) {
        val remoteIp = socket.inetAddress?.hostAddress ?: "unknown"
        val localIp = (socket.localAddress as? java.net.Inet4Address)?.hostAddress ?: bindIp
        AppLogger.info(TAG, "客户端已连接: $remoteIp -> 本机 $localIp")

        val charset = runCatching { Charset.forName(settings.filenameEncoding.charsetName) }
            .getOrDefault(Charsets.UTF_8)
        val reader = BufferedReader(InputStreamReader(socket.getInputStream(), charset))
        val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), charset))

        var authenticated = false
        var pendingUser = ""
        var cwd = "/"
        var restOffset = 0L
        var renameFromPath: String? = null
        var passiveServer: ServerSocket? = null
        var activeTarget: InetSocketAddress? = null

        fun send(line: String) {
            writer.write(line)
            writer.write("\r\n")
            writer.flush()
        }

        fun closeDataSockets() {
            passiveServer?.let {
                activePassiveSockets.remove(it)
                runCatching { it.close() }
            }
            passiveServer = null
            activeTarget = null
        }

        fun openDataSocket(): Socket? {
            passiveServer?.let { srv ->
                return runCatching {
                    srv.soTimeout = 15_000
                    srv.accept()
                }.getOrNull().also {
                    it?.let(activeDataSockets::add)
                    activePassiveSockets.remove(srv)
                    runCatching { srv.close() }
                    passiveServer = null
                }
            }
            activeTarget?.let { target ->
                activeTarget = null
                val dataSocket = Socket()
                activeDataSockets.add(dataSocket)
                return runCatching {
                    dataSocket.apply {
                        soTimeout = 30_000
                        bind(InetSocketAddress(localIp, 0))
                        connect(target, 15_000)
                    }
                }.getOrNull().also {
                    if (it == null) {
                        activeDataSockets.remove(dataSocket)
                        runCatching { dataSocket.close() }
                    }
                }
            }
            return null
        }

        fun useDataSocket(dataSocket: Socket, action: (Socket) -> Unit) {
            try {
                dataSocket.use(action)
            } finally {
                activeDataSockets.remove(dataSocket)
            }
        }

        try {
            send("220 Transport FTP Server Ready")

            while (!socket.isClosed) {
                val rawLine = reader.readLine() ?: break
                if (rawLine.isBlank()) continue
                onActivity()

                val spaceIdx = rawLine.indexOf(' ')
                val cmd = (if (spaceIdx == -1) rawLine else rawLine.substring(0, spaceIdx)).uppercase(Locale.US)
                val arg = if (spaceIdx == -1) "" else rawLine.substring(spaceIdx + 1)
                if (cmd == "PASS") {
                    AppLogger.info(TAG, "[$remoteIp] >> PASS ******")
                } else {
                    AppLogger.info(TAG, "[$remoteIp] >> $rawLine")
                }

                when (cmd) {
                    "USER" -> {
                        pendingUser = arg.trim()
                        if (settings.allowAnonymous &&
                            (pendingUser.equals("anonymous", ignoreCase = true) || pendingUser.equals("ftp", ignoreCase = true))
                        ) {
                            send("331 Anonymous login ok, send password")
                        } else {
                            send("331 Password required for $pendingUser")
                        }
                    }

                    "PASS" -> {
                        val pass = arg
                        val isAnon = settings.allowAnonymous &&
                            (pendingUser.equals("anonymous", ignoreCase = true) || pendingUser.equals("ftp", ignoreCase = true))
                        val isValidUser = !settings.allowAnonymous &&
                            pendingUser == settings.username &&
                            pass == settings.password
                        if (isAnon || isValidUser || (settings.allowAnonymous && pendingUser == settings.username && pass == settings.password)) {
                            authenticated = true
                            AppLogger.info(TAG, "客户端登录成功: $remoteIp ($pendingUser)")
                            send("230 User logged in")
                        } else {
                            AppLogger.warn(TAG, "客户端认证失败: $remoteIp ($pendingUser)")
                            send("530 Login incorrect")
                        }
                    }

                    "SYST" -> send("215 UNIX Type: L8")

                    "FEAT" -> {
                        writer.write("211-Features:\r\n")
                        if (settings.filenameEncoding.charsetName.equals("UTF-8", ignoreCase = true)) {
                            writer.write(" UTF8\r\n")
                        }
                        writer.write(" SIZE\r\n")
                        writer.write(" MDTM\r\n")
                        writer.write(" REST STREAM\r\n")
                        writer.write(" PASV\r\n")
                        writer.write(" EPSV\r\n")
                        writer.write(" MLST type*;size*;modify*;\r\n")
                        writer.write(" MLSD\r\n")
                        send("211 End")
                    }

                    "OPTS" -> {
                        if (arg.uppercase(Locale.US).startsWith("UTF8")) {
                            send("200 UTF8 mode enabled")
                        } else {
                            send("200 OK")
                        }
                    }

                    "NOOP" -> send("200 OK")

                    "QUIT" -> {
                        send("221 Goodbye")
                        break
                    }

                    else -> {
                        if (!authenticated) {
                            send("530 Please login with USER and PASS")
                            continue
                        }
                        when (cmd) {
                            "TYPE" -> send("200 Type set to $arg")

                            "PWD", "XPWD" -> send("257 \"${cwd.replace("\"", "\"\"")}\" is current directory")

                            "CWD", "XCWD" -> {
                                val nextPath = vfs.normalizePath(cwd, arg)
                                val entry = vfs.getEntry(nextPath)
                                if (entry != null && entry.isDirectory) {
                                    cwd = nextPath
                                    send("250 Directory changed to $cwd")
                                } else {
                                    send("550 Directory not found")
                                }
                            }

                            "CDUP", "XCUP" -> {
                                cwd = vfs.normalizePath(cwd, "..")
                                send("250 Directory changed to $cwd")
                            }

                            "PASV" -> {
                                closeDataSockets()
                                val srv = ServerSocket().apply {
                                    reuseAddress = true
                                    bind(InetSocketAddress(localIp, 0))
                                }
                                passiveServer = srv
                                activePassiveSockets.add(srv)
                                val p = srv.localPort
                                val ipParts = localIp.split(".")
                                if (ipParts.size == 4) {
                                    send("227 Entering Passive Mode (${ipParts[0]},${ipParts[1]},${ipParts[2]},${ipParts[3]},${p / 256},${p % 256})")
                                } else {
                                    closeDataSockets()
                                    send("425 Cannot enter passive mode")
                                }
                            }

                            "EPSV" -> {
                                closeDataSockets()
                                val srv = ServerSocket().apply {
                                    reuseAddress = true
                                    bind(InetSocketAddress(localIp, 0))
                                }
                                passiveServer = srv
                                activePassiveSockets.add(srv)
                                send("229 Entering Extended Passive Mode (|||${srv.localPort}|)")
                            }

                            "PORT" -> {
                                closeDataSockets()
                                val parts = arg.split(",")
                                if (parts.size == 6) {
                                    val host = "${parts[0]}.${parts[1]}.${parts[2]}.${parts[3]}"
                                    val p = (parts[4].toIntOrNull() ?: -1) * 256 + (parts[5].toIntOrNull() ?: -1)
                                    if (p in 1..65535 && host == remoteIp) {
                                        activeTarget = InetSocketAddress(host, p)
                                        send("200 PORT command successful")
                                    } else {
                                        send("504 PORT target rejected")
                                    }
                                } else {
                                    send("501 Syntax error in PORT")
                                }
                            }

                            "LIST", "NLST", "MLSD" -> {
                                val cleanedArg = arg.trim().let { rawArg ->
                                    val withoutFlags = if (rawArg.startsWith("-")) {
                                        rawArg.substringAfter(' ', "").trim()
                                    } else {
                                        rawArg
                                    }
                                    // 兼容 Windows 客户端可能发送 LIST * / LIST *.* 通配符
                                    if (withoutFlags == "*" || withoutFlags == "*.*" || withoutFlags == ".") {
                                        ""
                                    } else {
                                        withoutFlags
                                    }
                                }
                                val targetPath = if (cleanedArg.isBlank()) cwd else vfs.normalizePath(cwd, cleanedArg)
                                val entries = vfs.listEntries(targetPath)
                                if (entries == null) {
                                    send("550 Failed to list directory")
                                    continue
                                }
                                send("150 Opening data connection for directory list")
                                val dataSock = openDataSocket()
                                if (dataSock == null) {
                                    send("425 Can't open data connection")
                                    continue
                                }
                                useDataSocket(dataSock) { ds ->
                                    val out = BufferedWriter(OutputStreamWriter(ds.getOutputStream(), charset))
                                    for (entry in entries) {
                                        val line = when (cmd) {
                                            "NLST" -> entry.name
                                            "MLSD" -> formatMlsdLine(entry)
                                            else -> formatUnixListLine(entry)
                                        }
                                        out.write(line)
                                        out.write("\r\n")
                                    }
                                    out.flush()
                                }
                                send("226 Transfer complete")
                            }

                            "MLST" -> {
                                val targetPath = if (arg.isBlank()) cwd else vfs.normalizePath(cwd, arg)
                                val entry = vfs.getEntry(targetPath)
                                if (entry == null) {
                                    send("550 Not found")
                                } else {
                                    writer.write("250-Listing $targetPath\r\n")
                                    writer.write(" ${formatMlsdLine(entry)}\r\n")
                                    send("250 End")
                                }
                            }

                            "SIZE" -> {
                                val targetPath = vfs.normalizePath(cwd, arg)
                                val entry = vfs.getEntry(targetPath)
                                if (entry != null && !entry.isDirectory) {
                                    send("213 ${entry.size}")
                                } else {
                                    send("550 File not found")
                                }
                            }

                            "MDTM" -> {
                                val targetPath = vfs.normalizePath(cwd, arg)
                                val entry = vfs.getEntry(targetPath)
                                if (entry != null) {
                                    val fmt = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).apply {
                                        timeZone = TimeZone.getTimeZone("UTC")
                                    }
                                    send("213 ${fmt.format(Date(entry.lastModified))}")
                                } else {
                                    send("550 File not found")
                                }
                            }

                            "REST" -> {
                                restOffset = arg.trim().toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                                send("350 Restarting at $restOffset")
                            }

                            "RETR" -> {
                                val targetPath = vfs.normalizePath(cwd, arg)
                                val offset = restOffset
                                restOffset = 0L
                                val input = vfs.openInputStream(targetPath, offset)
                                if (input == null) {
                                    send("550 File not found or unreadable")
                                    continue
                                }
                                send("150 Opening data connection for $arg")
                                val dataSock = openDataSocket()
                                if (dataSock == null) {
                                    runCatching { input.close() }
                                    send("425 Can't open data connection")
                                    continue
                                }
                                input.use { src ->
                                    useDataSocket(dataSock) { ds ->
                                        val buf = ByteArray(64 * 1024)
                                        val out = BufferedOutputStream(ds.getOutputStream(), 64 * 1024)
                                        val bufferedIn = BufferedInputStream(src, 64 * 1024)
                                        while (true) {
                                            val n = bufferedIn.read(buf)
                                            if (n <= 0) break
                                            out.write(buf, 0, n)
                                            onActivity()
                                        }
                                        out.flush()
                                    }
                                }
                                send("226 Transfer complete")
                            }

                            "STOR", "APPE" -> {
                                val targetPath = vfs.normalizePath(cwd, arg)
                                if (!vfs.isPathWritable(targetPath)) {
                                    send("550 Read-only mode is enabled")
                                    continue
                                }
                                val output = vfs.openOutputStream(targetPath, append = cmd == "APPE")
                                if (output == null) {
                                    send("550 Cannot write to target path")
                                    continue
                                }
                                send("150 Opening data connection for upload")
                                val dataSock = openDataSocket()
                                if (dataSock == null) {
                                    runCatching { output.close() }
                                    send("425 Can't open data connection")
                                    continue
                                }
                                output.use { dst ->
                                    useDataSocket(dataSock) { ds ->
                                        val buf = ByteArray(64 * 1024)
                                        val inp = BufferedInputStream(ds.getInputStream(), 64 * 1024)
                                        while (true) {
                                            val n = inp.read(buf)
                                            if (n <= 0) break
                                            dst.write(buf, 0, n)
                                            onActivity()
                                        }
                                        dst.flush()
                                    }
                                }
                                send("226 Transfer complete")
                            }

                            "MKD", "XMKD" -> {
                                val targetPath = vfs.normalizePath(cwd, arg)
                                if (!vfs.isPathWritable(targetPath)) {
                                    send("550 Read-only mode is enabled")
                                } else {
                                    if (vfs.makeDirectory(targetPath)) {
                                        send("257 \"$targetPath\" created")
                                    } else {
                                        send("550 Failed to create directory")
                                    }
                                }
                            }

                            "DELE", "RMD", "XRMD" -> {
                                val targetPath = vfs.normalizePath(cwd, arg)
                                if (!vfs.isPathWritable(targetPath)) {
                                    send("550 Read-only mode is enabled")
                                } else {
                                    if (vfs.delete(targetPath)) {
                                        send("250 Deleted $targetPath")
                                    } else {
                                        send("550 Failed to delete")
                                    }
                                }
                            }

                            "RNFR" -> {
                                val targetPath = vfs.normalizePath(cwd, arg)
                                if (!vfs.isPathWritable(targetPath)) {
                                    send("550 Read-only mode is enabled")
                                } else {
                                    renameFromPath = targetPath
                                    send("350 Ready for RNTO")
                                }
                            }

                            "RNTO" -> {
                                val from = renameFromPath
                                renameFromPath = null
                                val to = vfs.normalizePath(cwd, arg)
                                if (from == null || !vfs.isPathWritable(from) || !vfs.isPathWritable(to)) {
                                    send("550 Read-only mode is enabled")
                                } else {
                                    if (vfs.rename(from, to)) {
                                        send("250 Rename successful")
                                    } else {
                                        send("550 Rename failed")
                                    }
                                }
                            }

                            else -> send("502 Command $cmd not implemented")
                        }
                    }
                }
            }
        } finally {
            closeDataSockets()
        }
    }

    private fun formatUnixListLine(entry: VfsEntry): String {
        val perms = if (entry.isDirectory) "drwxr-xr-x" else "-rw-r--r--"
        val fmt = SimpleDateFormat("MMM dd HH:mm", Locale.US)
        val dateStr = fmt.format(Date(entry.lastModified))
        return "$perms 1 owner group ${entry.size} $dateStr ${entry.name}"
    }

    private fun formatMlsdLine(entry: VfsEntry): String {
        val type = if (entry.isDirectory) "dir" else "file"
        val perm = if (entry.isDirectory) {
            if (entry.isWritable) "cdeflmp" else "el"
        } else {
            if (entry.isWritable) "adfrw" else "r"
        }
        val fmt = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val modify = fmt.format(Date(entry.lastModified))
        return "type=$type;size=${entry.size};modify=$modify;perm=$perm; ${entry.name}"
    }
}
